package app.payloadhub.games

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.util.LruCache
import app.payloadhub.R
import app.payloadhub.Store
import app.payloadhub.core.*
import app.payloadhub.files.FilesModel
import app.payloadhub.payload.Unpacker
import app.payloadhub.transfer.Kind
import app.payloadhub.transfer.Transfer
import app.payloadhub.transfer.TransferEngine
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** What Sony answered. Neither [newest] nor [failed] means that there is no update for this game. */
@Serializable data class Check(val newest: Newest? = null, val failed: Boolean = false)
@Serializable data class Shelf(val titles: List<Title> = emptyList(), val checks: Map<String, Check> = emptyMap())

data class LibraryState(val titles: List<Title> = emptyList(), val checks: Map<String, Check> = emptyMap(), val loading: Boolean = false, val error: Boolean = false, val loaded: Boolean = false, val checking: Boolean = false) {
    fun missing(t: Title) = Titles.missing(t, checks[t.id]?.newest)
}

/** The games installed on the console. Looking only reads; removing goes through the helper on the console. */
class Library(private val ctx: Context, private val scope: CoroutineScope, private val link: Link, private val transfers: TransferEngine, private val files: FilesModel, private val unpacker: Unpacker) {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()
    /** What is being removed now: the game, and the extra content or null for its update. */
    val removing = MutableStateFlow<Pair<String, String?>?>(null)
    private var job: Job? = null
    private var asking: Job? = null
    private var consoleId: String? = null
    private val updates = GameUpdates()
    private val covers = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }

    private fun store(id: String) = Store(File(ctx.filesDir, "library-$id.json"), Shelf.serializer(), Shelf())
    private suspend fun keep() { val s = _state.value; val id = consoleId ?: return; withContext(Dispatchers.IO) { store(id).write(Shelf(s.titles, s.checks)) } }

    /** Forgets the other console at once, even when this one does not answer. */
    fun enter(online: Boolean) {
        val c = link.console ?: return
        if (consoleId != c.id) { job?.cancel(); job = null; consoleId = c.id; asking?.cancel(); covers.evictAll(); _state.value = LibraryState() }
        if (online) refresh()
    }

    fun refresh() {
        val c = link.console ?: return
        if (consoleId != c.id) { job?.cancel(); job = null; asking?.cancel(); consoleId = c.id; covers.evictAll(); _state.value = LibraryState() }
        if (job?.isActive == true) return
        job = scope.launch {
            if (!_state.value.loaded) withContext(Dispatchers.IO) { store(c.id).read() }.let { _state.value = LibraryState(it.titles, it.checks, loaded = it.titles.isNotEmpty()) }
            _state.value = _state.value.copy(loading = true, error = false)
            try {
                val titles = read(c.id)
                _state.value = _state.value.copy(titles = titles, loading = false, loaded = true)
                keep()
            } catch (_: IOException) { _state.value = _state.value.copy(loading = false, error = true) }
        }
    }

    private suspend fun read(console: String): List<Title> {
        val games = rows("app.db", "tbl_contentinfo", console).mapNotNull(Titles::title)
        val extras = rows("addcont.db", "addcont", console).mapNotNull(Titles::extra).groupBy({ it.first }, { it.second })
        val patches = link.media.finish { f ->
            DRIVES.flatMap { d -> try { f.list("$d/user/patch").filter { it.isDir }.map { it.name to "$d/user/patch/${it.name}/patch.pkg" } } catch (_: FtpError) { emptyList() } }.toMap()
        }
        return games.map { it.copy(patch = patches[it.id].orEmpty(), extras = extras[it.id].orEmpty().sortedBy { e -> e.name.lowercase() }) }.sortedBy { it.name.lowercase() }
    }

    /** The console may be writing to its list while it is copied, so a copy counts only when it is whole. */
    private suspend fun rows(file: String, table: String, console: String): List<Map<String, String?>> {
        val copy = File(ctx.cacheDir, "$console-$file")
        try {
            repeat(3) { n ->
                if (n > 0) delay(1_500)
                val whole = link.media.finish { f ->
                    val before = f.size("$DB/$file")
                    if (before == null) return@finish null
                    val s = f.read("$DB/$file"); val got = copy.outputStream().use { s.copyTo(it) }; s.close()
                    got == before && f.size("$DB/$file") == before
                } ?: return emptyList()
                if (whole) withContext(Dispatchers.IO) { open(copy, table) }?.let { return it }
            }
            throw IOException("$file changes all the time")
        } finally { SQLiteDatabase.deleteDatabase(copy) }
    }

    private fun open(f: File, table: String): List<Map<String, String?>>? = try {
        SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS) {}.use { db ->
            if (db.rawQuery("PRAGMA quick_check", null).use { it.moveToFirst(); it.getString(0) } != "ok") null
            else db.rawQuery("SELECT * FROM $table", null).use { q -> List(q.count) { i -> q.moveToPosition(i); (0 until q.columnCount).associate { q.getColumnName(it) to if (q.getType(it) == android.database.Cursor.FIELD_TYPE_BLOB) null else q.getString(it) } } }
        }
    } catch (_: SQLiteException) { null } catch (_: IllegalStateException) { null }

    // ---- covers

    fun cached(t: Title): Bitmap? = covers[t.id]

    suspend fun cover(t: Title): Bitmap? = covers[t.id] ?: withContext(Dispatchers.IO) {
        if (t.icon.isEmpty()) return@withContext null
        val f = File(File(ctx.cacheDir, "covers").apply { mkdirs() }, "${t.id}-${t.icon.hashCode()}.jpg")
        (if (f.exists()) BitmapFactory.decodeFile(f.path) else null)?.also { covers.put(t.id, it) } ?: try {
            val b = link.media.finish { c -> val s = c.read(t.icon); s.readBytes().also { s.close() } }
            BitmapFactory.decodeByteArray(b, 0, b.size)?.let { full ->
                Bitmap.createScaledBitmap(full, 512, 512 * full.height / full.width, true).also { small -> f.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 88, it) }; covers.put(t.id, small) }
            }
        } catch (_: IOException) { null }
    }

    // ---- updates

    /** Only when the owner asks: Sony gets the code of every game in the list. */
    fun check() {
        if (asking?.isActive == true) return
        val id = consoleId
        asking = scope.launch {
            _state.value = _state.value.copy(checking = true)
            try {
                val gate = Semaphore(4)
                val all = coroutineScope { _state.value.titles.map { t -> async(Dispatchers.IO) { gate.withPermit { t.id to try { Check(updates.newest(t)) } catch (_: IOException) { Check(failed = true) } } } }.awaitAll() }.toMap()
                if (consoleId != id) return@launch
                val old = _state.value.checks
                // an older answer is better than none
                _state.value = _state.value.copy(checks = all.mapValues { (k, v) -> if (v.failed && old[k]?.newest != null) old.getValue(k) else v })
                keep()
                val n = _state.value.run { titles.count { missing(it) != null } }
                files.messages.emit(if (all.isNotEmpty() && all.values.all { it.failed }) R.string.updates_failed to emptyList() else if (n == 0) R.string.updates_none to emptyList() else R.string.updates_found to listOf(n))
            } finally { _state.value = _state.value.copy(checking = false) }
        }
    }

    // ---- changes on the console

    fun remove(t: Title, extra: Extra?) {
        val c = link.console ?: return
        if (removing.value != null) return
        removing.value = t.id to extra?.dir
        scope.launch {
            try {
                if (!unpacker.helper(c) { uninstall(t.id, extra?.dir) }) return@launch
                // the console says yes first and cleans up afterwards
                files.messages.emit((if (gone(t, extra)) R.string.removed else R.string.remove_pending) to emptyList())
                job?.join(); refresh()
            } finally { removing.value = null }
        }
    }

    private suspend fun gone(t: Title, extra: Extra?): Boolean {
        val (dir, name) = if (extra == null) "patch" to t.id else "addcont/${t.id}" to extra.dir
        repeat(20) {
            val left = try { link.media.finish { f -> DRIVES.any { d -> try { f.list("$d/user/$dir").any { it.name == name } } catch (e: FtpError) { if (e.missing || d.isNotEmpty()) false else throw e } } } } catch (_: IOException) { true }
            if (!left) return true
            delay(1_000)
        }
        return false
    }

    /** The drives connected to the console now. One that is not there is an empty folder. */
    suspend fun drives(): List<String> = try {
        link.files.use { f -> f.list("/mnt").filter { it.isDir && USB.matches(it.name) }.map { "/mnt/${it.name}" }.filter { d -> try { f.list(d).isNotEmpty() } catch (_: FtpError) { false } } }
    } catch (_: IOException) { emptyList() }

    /** Copies the package of the update to a [drive] of the console, or to the phone. */
    fun saveUpdate(t: Title, drive: String?) {
        val c = link.console ?: return
        scope.launch {
            try {
                val size = link.files.use { it.size(t.patch) } ?: throw FtpError(550, "No such file")
                val name = Pkg.safeName("${t.name.replace(": ", " - ")} ${t.id} ${Titles.show(t.version)}.pkg")
                transfers.add(listOf(
                    if (drive == null) Transfer(transfers.newId(), c.id, Kind.DOWNLOAD, name, t.patch, Environment.DIRECTORY_DOWNLOADS + "/Payload Hub", size)
                    else Paths.join(drive, Paths.free(name, link.files.use { f -> f.list(drive).mapTo(mutableSetOf()) { it.name } })).let { Transfer(transfers.newId(), c.id, Kind.COPY, Paths.name(it), t.patch, it, size) }))
                files.messages.emit(R.string.added_to_queue to listOf(1))
            } catch (e: FtpError) { files.messages.emit(R.string.console_said to listOf(e.text)) }
            catch (_: IOException) { files.messages.emit(R.string.lost_connection to emptyList()) }
        }
    }

    private companion object {
        const val DB = "/system_data/priv/mms"
        val DRIVES = listOf("", "/mnt/ext0", "/mnt/ext1")
        val USB = Regex("usb\\d")
    }
}

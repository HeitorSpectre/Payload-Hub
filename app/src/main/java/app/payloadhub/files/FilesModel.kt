package app.payloadhub.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import app.payloadhub.core.Entry
import app.payloadhub.core.FtpClient
import app.payloadhub.core.FtpError
import app.payloadhub.core.Link
import app.payloadhub.core.Paths
import app.payloadhub.core.Status
import app.payloadhub.transfer.Kind
import app.payloadhub.transfer.Transfer
import app.payloadhub.transfer.TransferEngine
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Sort { NAME, DATE, SIZE }
enum class Answer { REPLACE, KEEP_BOTH, SKIP }

data class FilesState(
    val path: String = "/data",
    val entries: List<Entry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val selected: Set<String> = emptySet(),
    val sort: Sort = Sort.NAME,
    val descending: Boolean = false,
)

data class Clip(val consoleId: String, val dir: String, val entries: List<Entry>, val cut: Boolean)
data class Busy(val what: Int, val count: Int)
/** A question the screen must answer before the work goes on. */
class Conflict(val name: String, val more: Boolean, val answer: CompletableDeferred<Pair<Answer, Boolean>>)

class FilesModel(private val ctx: Context, private val scope: CoroutineScope, private val link: Link, private val transfers: TransferEngine, private val prefs: app.payloadhub.Preferences) {
    private val _state = MutableStateFlow(FilesState(path = prefs.now.startFolder))
    val state: StateFlow<FilesState> = _state.asStateFlow()
    val clip = MutableStateFlow<Clip?>(null)
    val busy = MutableStateFlow<Busy?>(null)
    val conflict = MutableStateFlow<Conflict?>(null)
    /** Results worth telling: a string resource and its arguments. */
    val messages = MutableSharedFlow<Pair<Int, List<Any>>>(extraBufferCapacity = 8)
    private var loading: Job? = null
    private var work: Job? = null
    private val cache = object : LinkedHashMap<String, List<Entry>>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Entry>>?) = size > 60
    }

    init {
        scope.launch { transfers.changed.collect { if (it == _state.value.path) refresh() else cache.remove(it) } }
        scope.launch {
            link.state.map { it.status to it.console }.distinctUntilChanged().collect { (s, id) ->
                if (id != owner) {
                    // what was being done belongs to the other console
                    if (owner != null) work?.cancel()
                    loading?.cancel(); owner = id; cache.clear()
                    _state.value = FilesState(prefs.now.startFolder, sort = _state.value.sort, descending = _state.value.descending)
                }
                if (s == Status.ONLINE) refresh()
            }
        }
    }

    private var owner: String? = null

    fun open(path: String) {
        _state.value = _state.value.copy(path = path, entries = cache[path]?.let(::sorted).orEmpty(), selected = emptySet(), error = null)
        refresh()
    }

    fun up(): Boolean { val p = _state.value.path; if (p == "/") return false; open(Paths.parent(p)); return true }

    fun refresh() {
        loading?.cancel()
        val path = _state.value.path
        _state.value = _state.value.copy(loading = true, error = null)
        loading = scope.launch {
            try {
                val l = link.files.use { it.list(path) }
                cache[path] = l
                val names = l.mapTo(HashSet()) { it.name }
                _state.value = _state.value.let { it.copy(entries = sorted(l), loading = false, selected = it.selected.filterTo(HashSet()) { n -> n in names }) }
            } catch (e: FtpError) {
                _state.value = _state.value.copy(loading = false, entries = emptyList(), error = if (e.missing) MISSING else e.text)
            } catch (_: IOException) {
                _state.value = _state.value.copy(loading = false, error = NETWORK)
            }
        }
    }

    fun sort(by: Sort) {
        val s = _state.value
        _state.value = s.copy(sort = by, descending = if (s.sort == by) !s.descending else by != Sort.NAME)
        _state.value = _state.value.copy(entries = sorted(_state.value.entries))
    }

    private fun sorted(l: List<Entry>): List<Entry> {
        val s = _state.value
        val by: Comparator<Entry> = when (s.sort) {
            Sort.NAME -> compareBy { it.name.lowercase() }
            Sort.DATE -> compareBy { it.modified }
            Sort.SIZE -> compareBy { it.size }
        }
        return l.sortedWith(compareByDescending<Entry> { it.isDir }.then(if (s.descending) by.reversed() else by))
    }

    fun toggle(name: String) { val s = _state.value; _state.value = s.copy(selected = if (name in s.selected) s.selected - name else s.selected + name) }
    fun select(names: Set<String>) { _state.value = _state.value.copy(selected = names) }
    private fun chosen() = _state.value.let { s -> s.entries.filter { it.name in s.selected } }

    fun toClipboard(cut: Boolean) { clip.value = Clip(link.console?.id ?: return, _state.value.path, chosen(), cut); select(emptySet()) }

    /** One long operation at a time, with a counter the owner can follow and a way to stop. */
    private fun work(what: Int, block: suspend () -> Unit) {
        if (work?.isActive == true) return
        busy.value = Busy(what, 0)
        work = scope.launch {
            try { block() } catch (e: CancellationException) { throw e } catch (e: FtpError) {
                messages.emit(app.payloadhub.R.string.console_said to listOf(e.text))
            } catch (_: IOException) {
                messages.emit(app.payloadhub.R.string.lost_connection to emptyList())
            } finally { busy.value = null; conflict.value = null; refresh() }
        }
    }

    fun stopWork() { work?.cancel() }
    private fun step() { busy.value = busy.value?.let { it.copy(count = it.count + 1) } }

    fun mkdir(name: String) { val d = _state.value.path; work(app.payloadhub.R.string.working) { link.files.use { it.mkdir(Paths.join(d, name)) } } }
    fun rename(from: String, to: String) { val d = _state.value.path; work(app.payloadhub.R.string.working) { link.files.use { it.rename(Paths.join(d, from), Paths.join(d, to)) } } }

    fun delete() {
        val d = _state.value.path
        val list = chosen()
        work(app.payloadhub.R.string.deleting) {
            link.files.use { c ->
                fun remove(path: String, e: Entry) {
                    if (e.isDir) { c.list(path).forEach { remove(Paths.join(path, it.name), it) }; c.rmdir(path) } else c.delete(path)
                    step()
                }
                list.forEach { remove(Paths.join(d, it.name), it) }
            }
            select(emptySet())
        }
    }

    private class Asker(val model: FilesModel, taken: List<Entry>) {
        val names = taken.mapTo(HashSet()) { it.name }
        private var all: Answer? = null
        /** The name to use, or null to skip. */
        suspend fun name(name: String, more: Boolean): String? {
            if (name !in names) return name.also { names += it }
            val a = all ?: CompletableDeferred<Pair<Answer, Boolean>>().let { d ->
                model.conflict.value = Conflict(name, more, d)
                val (x, every) = d.await()
                model.conflict.value = null
                if (every) all = x
                x
            }
            return when (a) { Answer.REPLACE -> name; Answer.SKIP -> null; Answer.KEEP_BOTH -> Paths.free(name, names).also { names += it } }
        }
    }

    private class Plan { val files = mutableListOf<Triple<String, String, Long>>(); val dirs = mutableListOf<String>() }

    private fun scan(c: FtpClient, from: String, to: String, e: Entry, plan: Plan, makeDirs: Boolean) {
        step()
        if (!e.isDir) { plan.files += Triple(from, to, e.size); return }
        if (makeDirs) try { c.mkdir(to) } catch (x: FtpError) { if (!x.exists) throw x }
        c.list(from).forEach { scan(c, Paths.join(from, it.name), Paths.join(to, it.name), it, plan, makeDirs) }
        plan.dirs += from // after its children: deepest first
    }

    fun paste() {
        val k = clip.value ?: return
        val to = _state.value.path
        if (k.consoleId != link.console?.id) return
        if (k.entries.any { it.isDir && Paths.inside(to, Paths.join(k.dir, it.name)) }) { messages.tryEmit(app.payloadhub.R.string.inside_itself to emptyList()); return }
        if (k.cut && k.dir == to) { clip.value = null; return }
        work(if (k.cut) app.payloadhub.R.string.moving else app.payloadhub.R.string.preparing) {
            val ask = Asker(this, link.files.use { it.list(to) })
            val plan = Plan()
            for ((i, e) in k.entries.withIndex()) {
                val src = Paths.join(k.dir, e.name)
                val taken = e.name in ask.names
                // pasting next to the original always means a second copy
                val name = (if (k.dir == to) Paths.free(e.name, ask.names).also { ask.names += it } else ask.name(e.name, i < k.entries.size - 1)) ?: continue
                val dst = Paths.join(to, name)
                val moved = k.cut && !(taken && e.isDir && name == e.name) && link.files.use { c ->
                    try { c.rename(src, dst); true } catch (x: FtpError) { if (x.crossDevice) false else throw x }
                }
                if (moved) step() else link.files.use { c -> scan(c, src, dst, e, plan, true) }
            }
            val console = link.console ?: return@work
            val batch = transfers.newId()
            val list = plan.files.map { (s, d, n) -> Transfer(transfers.newId(), console.id, Kind.COPY, Paths.name(d), s, d, n, deleteSource = k.cut, batch = batch) }
            val gone = if (k.cut) plan.dirs else emptyList()
            if (list.isNotEmpty()) transfers.add(list, gone) else if (gone.isNotEmpty()) link.files.use { c -> gone.forEach { c.rmdir(it) } }
            if (k.cut) clip.value = null
            if (list.isNotEmpty()) messages.emit(app.payloadhub.R.string.added_to_queue to listOf(list.size))
        }
    }

    fun download() {
        val d = _state.value.path
        val list = chosen()
        work(app.payloadhub.R.string.preparing) {
            val plan = Plan()
            link.files.use { c -> list.forEach { scan(c, Paths.join(d, it.name), it.name, it, plan, false) } }
            val console = link.console ?: return@work
            val base = Environment.DIRECTORY_DOWNLOADS + "/Payload Hub"
            transfers.add(plan.files.map { (s, rel, n) ->
                Transfer(transfers.newId(), console.id, Kind.DOWNLOAD, Paths.name(rel), s, if ('/' in rel) "$base/${rel.substringBeforeLast('/')}" else base, n)
            })
            select(emptySet())
            messages.emit(app.payloadhub.R.string.added_to_queue to listOf(plan.files.size))
        }
    }

    fun upload(uris: List<Uri>) {
        val to = _state.value.path
        work(app.payloadhub.R.string.preparing) {
            val ask = Asker(this, link.files.use { it.list(to) })
            val console = link.console ?: return@work
            val list = mutableListOf<Transfer>()
            var unreadable = 0
            for ((i, u) in uris.withIndex()) {
                keep(u)
                val info = withContext(Dispatchers.IO) { info(u) }
                if (info == null) { unreadable++; continue }
                val name = ask.name(info.first, i < uris.size - 1) ?: continue
                list += Transfer(transfers.newId(), console.id, Kind.UPLOAD, name, u.toString(), Paths.join(to, name), info.second)
                step()
            }
            transfers.add(list)
            if (unreadable > 0) messages.emit(app.payloadhub.R.string.unreadable_files to listOf(unreadable))
            else if (list.isNotEmpty()) messages.emit(app.payloadhub.R.string.added_to_queue to listOf(list.size))
        }
    }

    fun uploadFolder(tree: Uri) {
        val to = _state.value.path
        work(app.payloadhub.R.string.preparing) {
            keep(tree)
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val rootName = withContext(Dispatchers.IO) { info(DocumentsContract.buildDocumentUriUsingTree(tree, rootId))?.first } ?: Paths.name(rootId.substringAfter(':'))
            val name = Asker(this, link.files.use { it.list(to) }).name(rootName, false) ?: return@work
            val console = link.console ?: return@work
            val list = mutableListOf<Transfer>()
            link.files.use { c ->
                fun walk(id: String, dst: String) {
                    try { c.mkdir(dst) } catch (x: FtpError) { if (!x.exists) throw x }
                    val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE)
                    val dirs = mutableListOf<Pair<String, String>>()
                    ctx.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use { q ->
                        while (q.moveToNext()) {
                            val path = Paths.join(dst, q.getString(1))
                            if (q.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) dirs += q.getString(0) to path
                            else list += Transfer(transfers.newId(), console.id, Kind.UPLOAD, q.getString(1), DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0)).toString(), path, q.getLong(3))
                            step()
                        }
                    }
                    dirs.forEach { (i, p) -> walk(i, p) }
                }
                walk(rootId, Paths.join(to, name))
            }
            transfers.add(list)
            messages.emit(app.payloadhub.R.string.added_to_queue to listOf(list.size))
        }
    }

    /** Permission to read the file later, so the queue can go on after the app restarts. */
    fun keep(u: Uri) { runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }

    fun info(u: Uri): Pair<String, Long>? = runCatching {
        ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)!!.use {
            it.moveToFirst()
            val size = if (it.isNull(1)) ctx.contentResolver.openAssetFileDescriptor(u, "r")!!.use { d -> d.length } else it.getLong(1)
            if (size < 0) null else it.getString(0).replace('/', '_') to size
        }
    }.getOrNull()

    companion object { const val NETWORK = "network"; const val MISSING = "missing" }
}

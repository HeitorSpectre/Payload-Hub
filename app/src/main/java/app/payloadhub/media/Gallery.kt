package app.payloadhub.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.payloadhub.Store
import app.payloadhub.core.Entry
import app.payloadhub.core.FtpClient
import app.payloadhub.core.FtpError
import app.payloadhub.core.FtpPool
import app.payloadhub.core.Link
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class MediaItem(
    /** "app/title/folder/name" without extension: the same in every folder of the gallery. */
    val key: String,
    val ext: String,
    val video: Boolean,
    val size: Long,
    /** When it was captured, in the phone's time zone. */
    val time: Long,
    /** Extension and size of the ready-made SDR copy, when the console made one. */
    val sdr: String? = null,
    val sdrSize: Long = 0,
) {
    val title get() = key.split('/').getOrElse(1) { "" }
    val name get() = key.substringAfterLast('/')
    private val kind get() = if (video) "video" else "photo"
    val path get() = "${Gallery.ROOT}/$kind/$key.$ext"
    val sdrPath get() = sdr?.let { "${Gallery.ROOT}/sdr/$kind/$key.$it" }
    /** The file that the phone can show, or the original when there is none. */
    val best get() = sdrPath ?: path
    val bestSize get() = if (sdr != null) sdrSize else size
    val needsConversion get() = sdr == null && ext == "jxr"
    val thumbs get() = listOfNotNull(
        "${Gallery.ROOT}/thumbnails/sdr/$kind/$key.${sdr ?: ext}.jpg".takeIf { video || sdr != null },
        "${Gallery.ROOT}/thumbnails/$kind/$key.$ext.jxr",
        "${Gallery.ROOT}/thumbnails/$kind/$key.$ext.jpg".takeIf { ext != "jxr" },
    )
    /** Everything the console keeps about this capture. */
    val allFiles get() = listOfNotNull(path, sdrPath) + listOf("meta", "dat", "ext").map { "${Gallery.ROOT}/$kind/$key.$it" } + thumbs
}

@Serializable data class Folder(val modified: Long, val files: List<File0>)
@Serializable data class File0(val name: String, val size: Long)
@Serializable data class Index(val folders: Map<String, Folder> = emptyMap(), val items: List<MediaItem> = emptyList())
@Serializable data class Game(val name: String?, val icon: String?)

data class GalleryState(val items: List<MediaItem> = emptyList(), val loading: Boolean = false, val error: Boolean = false, val loaded: Boolean = false)

class Gallery(private val ctx: Context, private val scope: CoroutineScope, private val link: Link) {
    private val _state = MutableStateFlow(GalleryState())
    val state: StateFlow<GalleryState> = _state.asStateFlow()
    private val _games = MutableStateFlow<Map<String, Game>>(emptyMap())
    val games: StateFlow<Map<String, Game>> = _games.asStateFlow()
    private var job: Job? = null
    private var consoleId: String? = null
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun dir(name: String) = File(ctx.cacheDir, name).apply { mkdirs() }
    private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Forgets the other console at once, even when this one does not answer. */
    fun enter(online: Boolean) {
        val c = link.console ?: return
        if (consoleId != c.id) { job?.cancel(); job = null; consoleId = c.id; _state.value = GalleryState(); _games.value = emptyMap() }
        if (online) refresh()
    }

    fun refresh() {
        val c = link.console ?: return
        if (consoleId != c.id) { job?.cancel(); job = null; consoleId = c.id; _state.value = GalleryState(); _games.value = emptyMap() }
        if (job?.isActive == true) return
        job = scope.launch {
            val store = Store(File(ctx.filesDir, "gallery-${c.id}.json"), Index.serializer(), Index())
            val old = withContext(Dispatchers.IO) { store.read() }
            _state.value = GalleryState(old.items, loading = true, loaded = old.items.isNotEmpty())
            games(old.items)
            try {
                val folders = coroutineScope { listOf("photo", "video", "sdr/photo").map { async { walk(it, old.folders) } }.awaitAll() }.fold(emptyMap<String, Folder>()) { a, b -> a + b }
                val items = withContext(Dispatchers.Default) { build(folders) }
                _state.value = GalleryState(items, loaded = true)
                withContext(Dispatchers.IO) { store.write(Index(folders, items)); trim() }
                games(items)
            } catch (_: IOException) {
                _state.value = _state.value.copy(loading = false, error = true)
            }
        }
    }

    /** root/app/title/xyz/files. Folders whose date did not change are not read again. */
    private suspend fun walk(root: String, old: Map<String, Folder>): Map<String, Folder> = coroutineScope {
        val titles = list("$ROOT/$root").filter { it.isDir }.flatMap { a -> list("$ROOT/$root/${a.name}").filter { it.isDir }.map { "$root/${a.name}/${it.name}" } }
        titles.flatMap { t ->
            list("$ROOT/$t").filter { it.isDir }.map { d ->
                async {
                    val k = "$t/${d.name}"
                    k to (old[k]?.takeIf { it.modified == d.modified && d.modified > 0 } ?: Folder(d.modified, list("$ROOT/$k").filter { !it.isDir }.map { File0(it.name, it.size) }))
                }
            }
        }.awaitAll().toMap()
    }

    private suspend fun list(path: String): List<Entry> = try { link.media.finish { it.list(path) } } catch (e: FtpError) { if (e.missing) emptyList() else throw e }

    private suspend fun games(items: List<MediaItem>) = coroutineScope {
        val locale = Locale.getDefault().toLanguageTag()
        items.map { it.title }.distinct().filter { it !in _games.value }.forEach { id ->
            launch {
                val store = Store(File(dir("games"), "$id.json"), Game.serializer(), Game(null, null))
                var g = withContext(Dispatchers.IO) { store.read() }
                if (g.name == null && !id.startsWith("NPXS")) {
                    val name = bytes("/user/appmeta/$id/param.json")?.let { TitleName.fromJson(it.decodeToString(), locale) }
                        ?: bytes("/system_data/priv/appmeta/$id/param.sfo")?.let(TitleName::fromSfo)
                    val icon = bytes("/user/appmeta/$id/icon0.png")?.let { b -> withContext(Dispatchers.IO) { File(dir("games"), "$id.png").apply { writeBytes(b) }.path } }
                    g = Game(name, icon)
                    if (name != null) withContext(Dispatchers.IO) { store.write(g) }
                }
                _games.value += id to g
            }
        }
    }

    private suspend fun bytes(path: String): ByteArray? = try { link.media.finish { read(it, path) } } catch (_: IOException) { null }

    private fun read(c: FtpClient, path: String): ByteArray { val s = c.read(path); return s.readBytes().also { s.close() } }

    suspend fun icon(path: String): Bitmap? = memory[path] ?: withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path)?.also { memory.put(path, it) } }

    fun cached(item: MediaItem): Bitmap? = memory[item.path]

    suspend fun thumb(item: MediaItem): Bitmap? = memory[item.path] ?: withContext(Dispatchers.IO) {
        val file = File(dir("thumbs"), hash(consoleId + item.path))
        (if (file.exists()) BitmapFactory.decodeFile(file.path) else null)?.also { file.setLastModified(System.currentTimeMillis()); memory.put(item.path, it) } ?: run {
            for (p in item.thumbs) {
                val b = try { fetch(link.media, p) } catch (e: FtpError) { if (e.missing) continue else return@run null } catch (_: IOException) { return@run null }
                val full = (if (p.endsWith(".jxr")) Jxr.bitmap(b, 3) else BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = 2 })) ?: continue
                val small = Bitmap.createScaledBitmap(full, 480, 480 * full.height / full.width, true)
                memory.put(item.path, small)
                file.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                return@run small
            }
            null
        }
    }

    /** Once a small picture starts coming it is worth finishing: stopping would cost a new connection. */
    private suspend fun fetch(pool: FtpPool, path: String) = pool.finish { c -> read(c, path) }

    /** The picture at full size, kept on the phone for the next time. */
    suspend fun full(item: MediaItem): Bitmap? = withContext(Dispatchers.IO) {
        val f = local(item) {} ?: return@withContext null
        if (item.needsConversion) Jxr.bitmap(f.readBytes()) else try { BitmapFactory.decodeFile(f.path) } catch (_: OutOfMemoryError) { null }
    }

    /** Copies the best version of a capture to the cache, reporting the bytes received. */
    suspend fun local(item: MediaItem, progress: (Long) -> Unit): File? = withContext(Dispatchers.IO) {
        val f = File(dir("full"), hash(consoleId + item.best))
        if (f.length() == item.bestSize && item.bestSize > 0) return@withContext f.also { it.setLastModified(System.currentTimeMillis()) }
        val part = File(f.path + ".part")
        try {
            link.media.use { c ->
                val s = c.read(item.best)
                part.outputStream().use { o ->
                    val b = ByteArray(128 * 1024); var n = 0L
                    while (true) { val r = s.read(b); if (r < 0) break; o.write(b, 0, r); n += r; progress(n) }
                }
                s.close()
            }
            if (part.renameTo(f)) f else null
        } catch (_: IOException) { null } finally { part.delete() }
    }

    /** Removes the captures and returns how many could not be removed. */
    suspend fun delete(items: List<MediaItem>, progress: (Int) -> Unit): Int = withContext(NonCancellable) {
        var failed = 0
        val gone = mutableSetOf<String>()
        items.forEachIndexed { i, m ->
            try {
                link.media.use { c -> m.allFiles.forEach { p -> try { c.delete(p) } catch (e: FtpError) { if (!e.missing) throw e } } }
                gone += m.path
            } catch (_: IOException) { failed++ }
            progress(i + 1)
        }
        _state.value = _state.value.copy(items = _state.value.items.filter { it.path !in gone })
        failed
    }

    suspend fun cacheSize(): Long = withContext(Dispatchers.IO) { listOf("thumbs", "full").sumOf { d -> dir(d).listFiles().orEmpty().sumOf { it.length() } } }

    fun clearCache(done: () -> Unit) { memory.evictAll(); scope.launch { withContext(Dispatchers.IO) { listOf("thumbs", "full").forEach { d -> dir(d).listFiles()?.forEach { it.delete() } } }; done() } }

    private fun trim() {
        for ((name, limit) in listOf("thumbs" to 150_000_000L, "full" to 500_000_000L)) {
            var total = 0L
            dir(name).listFiles().orEmpty().sortedByDescending { it.lastModified() }.forEach { total += it.length(); if (total > limit) it.delete() }
        }
    }

    companion object {
        const val ROOT = "/user/av_contents"
        private val PHOTO = setOf("jxr", "jpg", "jpeg", "png")
        private val VIDEO = setOf("webm", "mp4")
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

        fun time(name: String): Long = runCatching { LocalDateTime.parse(name.take(15), STAMP).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(0)

        fun build(folders: Map<String, Folder>): List<MediaItem> {
            val sdr = folders.filterKeys { it.startsWith("sdr/photo/") }.flatMap { (d, f) -> f.files.map { d.removePrefix("sdr/photo/") + "/" + it.name.substringBeforeLast('.') to it } }.toMap()
            return folders.filterKeys { !it.startsWith("sdr/") }.flatMap { (d, f) ->
                val video = d.startsWith("video/")
                f.files.mapNotNull { x ->
                    val ext = x.name.substringAfterLast('.', "")
                    if (ext.lowercase() !in (if (video) VIDEO else PHOTO)) return@mapNotNull null
                    val key = d.substringAfter('/') + "/" + x.name.substringBeforeLast('.')
                    val s = if (video) null else sdr[key]
                    MediaItem(key, ext, video, x.size, time(x.name), s?.name?.substringAfterLast('.'), s?.size ?: 0)
                }
            }.sortedByDescending { it.time }
        }
    }
}

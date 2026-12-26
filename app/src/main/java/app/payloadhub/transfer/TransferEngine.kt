package app.payloadhub.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import app.payloadhub.Store
import app.payloadhub.core.Consoles
import app.payloadhub.core.FtpClient
import app.payloadhub.core.FtpError
import app.payloadhub.core.InstallRefused
import app.payloadhub.core.Installer
import app.payloadhub.core.Paths
import app.payloadhub.core.PkgInstaller
import app.payloadhub.core.Wifi
import app.payloadhub.media.Jxr
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Reasons a transfer can stop, shown in the owner's language by the screen. */
object Fail {
    const val NETWORK = "network"; const val MISSING = "missing"; const val CHANGED = "changed"
    const val CONSOLE_FULL = "console-full"; const val PHONE_FULL = "phone-full"; const val NO_CONSOLE = "no-console"
    const val PHONE_FILE = "phone-file"; const val IMAGE = "image"
    const val NO_INSTALLER = "no-installer"; const val UNKNOWN_INSTALL = "unknown-install"; const val GAME = "game"
}

@Serializable
data class Saved(val items: List<Transfer> = emptyList(), val folders: Map<Long, List<String>> = emptyMap(), val parallel: Int = 2)

class AndroidFiles(private val ctx: Context) : LocalFiles {
    private fun fd(uri: String, mode: String): ParcelFileDescriptor {
        val u = Uri.parse(uri)
        return if (u.scheme == "file") ParcelFileDescriptor.open(File(u.path!!), ParcelFileDescriptor.parseMode(mode) or if (mode == "rw") ParcelFileDescriptor.MODE_CREATE else 0)
        else ctx.contentResolver.openFileDescriptor(u, mode) ?: throw FileNotFoundException(uri)
    }

    override fun size(uri: String): Long? = fd(uri, "r").use { it.statSize }.takeIf { it >= 0 }

    override fun open(uri: String, offset: Long): InputStream {
        val s = ParcelFileDescriptor.AutoCloseInputStream(fd(uri, "r"))
        try {
            s.channel.position(offset)
        } catch (_: IOException) { // some apps hand over a pipe instead of a file
            var left = offset
            val b = ByteArray(65536)
            while (left > 0) { val n = s.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) break; left -= n }
        }
        return s
    }

    /** Android only makes the file itself on the first write, so one that is not there yet counts as empty. */
    override fun written(uri: String): Long = try { fd(uri, "r").use { it.statSize } } catch (_: FileNotFoundException) { 0 }

    override fun append(uri: String, offset: Long): OutputStream {
        val s = ParcelFileDescriptor.AutoCloseOutputStream(fd(uri, "rw"))
        s.channel.truncate(offset)
        s.channel.position(offset)
        return s
    }
}

class TransferEngine(private val ctx: Context, private val scope: CoroutineScope, private val wifi: Wifi, private val consoles: Consoles, private val prefs: app.payloadhub.Preferences) {
    private class Worker(val job: Job, val done: AtomicLong, val samples: ArrayDeque<Pair<Long, Long>> = ArrayDeque()) {
        @Volatile var runner: TransferRunner? = null
        @Volatile var movedAt = SystemClock.elapsedRealtime()
    }

    private val store = Store(File(ctx.filesDir, "transfers.json"), Saved.serializer(), Saved())
    private val local = AndroidFiles(ctx)
    private val workers = mutableMapOf<Long, Worker>()
    private var folders: Map<Long, List<String>>
    private val _items: MutableStateFlow<List<Transfer>>
    val items: StateFlow<List<Transfer>>
    private val _speeds = MutableStateFlow<Map<Long, Long>>(emptyMap())
    /** Bytes per second of each running transfer. */
    val speeds: StateFlow<Map<Long, Long>> = _speeds.asStateFlow()
    private val _parallel: MutableStateFlow<Int>
    val parallel: StateFlow<Int>
    /** Transfers that ended, well or badly. */
    val ended = MutableSharedFlow<Transfer>(extraBufferCapacity = 4096)
    /** Console folders whose content just changed. */
    val changed = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var lastId: Long
    private var dirty = false

    init {
        val saved = store.read()
        _items = MutableStateFlow(saved.items.map { if (it.state == State.RUNNING) it.copy(state = State.QUEUED) else it })
        items = _items.asStateFlow()
        folders = saved.folders
        _parallel = MutableStateFlow(saved.parallel.coerceIn(1, 3))
        parallel = _parallel.asStateFlow()
        lastId = maxOf(System.currentTimeMillis(), saved.items.maxOfOrNull { it.id } ?: 0)
        scope.launch { while (true) { delay(500); tick() } }
    }

    /** Called when the app comes to the screen, the only moment Android lets the service start. */
    fun wake() = pump()

    fun newId() = ++lastId

    fun add(list: List<Transfer>, foldersToRemove: List<String> = emptyList()) {
        if (list.isEmpty()) return
        if (foldersToRemove.isNotEmpty()) folders = folders + (list[0].batch to foldersToRemove)
        _items.value += list
        save()
        pump()
    }

    fun setParallel(n: Int) { _parallel.value = n.coerceIn(1, 3); save(); while (workers.size > _parallel.value) requeueLowest() ; pump() }

    fun pause(id: Long) { update(id) { if (it.active) it.copy(state = State.PAUSED) else it }; stop(id); follow(id); pump() }
    /** Updates and extras go where their game goes. */
    private fun follow(id: Long) {
        val t = _items.value.find { it.id == id } ?: return
        _items.value = if (t.state == State.DONE) Queue.release(_items.value, t) else Queue.hold(_items.value, t)
        save()
    }
    fun resume(id: Long) { update(id) { if (it.state == State.PAUSED || it.state == State.FAILED) again(it) else it }; pump() }
    fun pauseAll() { _items.value.filter { it.active }.forEach { t -> update(t.id) { it.copy(state = State.PAUSED) }; stop(t.id) } }
    fun resumeAll() { _items.value = _items.value.map { if (it.state == State.PAUSED || it.state == State.FAILED) again(it) else it }; save(); pump() }
    /** After a lost connection the installer may still be working, so it is asked how it is going instead of asked to install again. */
    private fun again(t: Transfer) = t.copy(state = State.QUEUED, error = null, asked = t.asked && (t.state == State.PAUSED || t.error == Fail.NETWORK))
    fun clearFinished() { _items.value = _items.value.filter { it.state != State.DONE }; save() }

    fun setPriority(id: Long, p: Priority) {
        update(id) { it.copy(priority = p) }
        val t = _items.value.find { it.id == id } ?: return
        // a more important transfer takes the place of the least important one that is running
        if (t.state == State.QUEUED && workers.size >= _parallel.value && _items.value.any { it.id in workers && it.priority > p }) requeueLowest()
        pump()
    }

    fun cancel(id: Long) {
        val t = _items.value.find { it.id == id } ?: return
        stop(id)
        _items.value = _items.value.filter { it.id != id }
        folders = folders - t.batch
        save()
        pump()
        if (t.state != State.DONE) scope.launch(Dispatchers.IO) {
            t.localUri?.let(::discard)
            val c = consoles.find(t.consoleId)
            if (t.install && c != null) {
                val refused = t.state == State.FAILED && t.error != Fail.NETWORK && t.error != Fail.UNKNOWN_INSTALL
                val stopped = !t.asked || refused || runCatching { installer(c).cancel(t.installer ?: Installer.NEXHEN, t.dst) }.getOrDefault(false)
                // a package that came from the phone leaves with its transfer, unless the console may still be reading it
                if (stopped && t.sent && t.kind == Kind.UPLOAD) runCatching { FtpClient(c.host, c.ftpPort, wifi.sockets).connect().use { it.delete(t.dst) }; changed.tryEmit(Paths.parent(t.dst)) }
            }
            if (t.kind != Kind.DOWNLOAD && !t.sent && t.done > 0 && c != null) {
                delay(500) // the server closes the file when it notices the lost connection
                runCatching { FtpClient(c.host, c.ftpPort, wifi.sockets).connect().use { it.delete(t.dst + TransferRunner.PART) } }
            }
        }
    }

    private fun requeueLowest() {
        val t = _items.value.filter { it.id in workers }.maxWithOrNull(compareBy({ it.priority }, { it.id })) ?: return
        update(t.id) { it.copy(state = State.QUEUED) }
        stop(t.id)
    }

    private fun stop(id: Long) {
        workers.remove(id)?.let { w ->
            update(id) { it.copy(done = w.done.get()) }
            w.job.cancel()
            // closing sockets can block, so never on the main thread
            scope.launch(Dispatchers.IO) { w.runner?.close() }
        }
        _speeds.value -= id
    }

    private fun update(id: Long, change: (Transfer) -> Transfer) {
        _items.value = _items.value.map { if (it.id == id) change(it) else it }
        save()
    }

    private fun save() {
        if (dirty) return
        dirty = true
        scope.launch {
            delay(300)
            dirty = false
            val s = Saved(_items.value, folders, _parallel.value)
            withContext(Dispatchers.IO) { store.write(s) }
        }
    }

    private fun pump() {
        while (workers.size < _parallel.value) {
            val t = Queue.next(_items.value) ?: break
            update(t.id) { it.copy(state = State.RUNNING, error = null) }
            val done = AtomicLong(t.done)
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { work(t.id) }
            workers[t.id] = Worker(job, done)
            job.start()
        }
        if (_items.value.any { it.active }) TransferService.start(ctx)
    }

    private var saveAt = 0L

    private fun tick() {
        if (workers.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        _items.value = _items.value.map { t -> workers[t.id]?.let { t.copy(done = it.done.get()) } ?: t }
        _speeds.value = workers.mapValues { (_, w) ->
            w.samples.addLast(now to w.done.get())
            while (w.samples.size > 10) w.samples.removeFirst()
            val (t0, b0) = w.samples.first()
            if (now > t0) ((w.done.get() - b0).coerceAtLeast(0) * 1000 / (now - t0)) else 0
        }
        workers.values.forEach { w ->
            // a write to a connection that died has no timeout of its own
            if (now - w.movedAt > 30_000) { w.movedAt = now; w.runner?.let { r -> scope.launch(Dispatchers.IO) { r.close() } } }
        }
        if (now - saveAt > 3_000) { saveAt = now; save() }
    }

    private suspend fun work(id: Long) {
        val w = workers[id] ?: return
        var fails = 0
        while (true) {
            val t = _items.value.find { it.id == id } ?: return
            val before = w.done.get()
            val error: String? = try {
                withContext(Dispatchers.IO) {
                    val c = consoles.find(t.consoleId) ?: return@withContext Fail.NO_CONSOLE
                    val ready = prepare(t.copy(done = w.done.get()))
                    if (ready.localUri != t.localUri || ready.size != t.size) withContext(Dispatchers.Main) { update(id) { it.copy(localUri = ready.localUri, size = ready.size) } }
                    val runner = TransferRunner({ FtpClient(c.host, c.ftpPort, wifi.sockets).connect() }, local)
                    w.runner = runner
                    w.movedAt = SystemClock.elapsedRealtime()
                    currentCoroutineContext().ensureActive()
                    if (!ready.sent) {
                        runner.run(ready) { w.done.set(it); w.movedAt = SystemClock.elapsedRealtime() }
                        publish(ready)
                    }
                    if (ready.install) install(ready, installer(c), c, w) else null
                }
            } catch (e: FtpError) {
                when { e.missing -> Fail.MISSING; e.noSpace -> Fail.CONSOLE_FULL; else -> e.text.ifBlank { Fail.NETWORK } }
            } catch (e: InstallRefused) {
                e.text
            } catch (_: SourceChanged) {
                Fail.CHANGED
            } catch (_: PhoneFull) {
                Fail.PHONE_FULL
            } catch (_: BadImage) {
                Fail.IMAGE
            } catch (_: FileNotFoundException) {
                Fail.PHONE_FILE
            } catch (_: SecurityException) {
                Fail.PHONE_FILE
            } catch (e: IOException) {
                if (e.message.orEmpty().contains("ENOSPC")) Fail.PHONE_FULL else Fail.NETWORK
            }
            currentCoroutineContext().ensureActive()
            if (error == Fail.NETWORK) {
                fails = if (w.done.get() > before) 1 else fails + 1
                if (fails <= 6) {
                    // wait for the Wi-Fi to come back, or a little longer each time
                    if (wifi.network.value == null) withTimeoutOrNull(60_000) { wifi.network.first { it != null } }
                    w.movedAt = SystemClock.elapsedRealtime()
                    delay(1_000L * fails)
                    continue
                }
            }
            finish(id, w, error)
            return
        }
    }

    private fun installer(c: app.payloadhub.core.Console) = PkgInstaller(c.host, sockets = wifi.sockets) { wifi.open(it) }

    /** Asks the console to install a package that is already there and follows it to the end. */
    private suspend fun install(t: Transfer, i: PkgInstaller, c: app.payloadhub.core.Console, w: Worker): String? {
        suspend fun note(change: (Transfer) -> Transfer) = withContext(Dispatchers.Main) { update(t.id, change) }
        w.done.set(t.size)
        note { it.copy(sent = true, done = it.size, installing = true) }
        val by: Installer
        var id = t.installId
        if (t.asked) by = t.installer ?: Installer.NEXHEN
        else {
            val here = i.find()
            // another one may have taken its place since the owner chose
            by = t.installer?.takeIf { it in here } ?: here.firstOrNull { it.takes(t.dst) } ?: return Fail.NO_INSTALLER
            // etaHEN may install it even when the answer gets lost, and it cannot be asked about it later
            if (by == Installer.ETAHEN) note { it.copy(asked = true, installer = by) }
            id = i.install(by, t.dst, t.size)
            note { it.copy(asked = true, installer = by, installId = id, percent = if (by.progress) 0 else null) }
        }
        if (by == Installer.ETAHEN) return null
        if (by.staged) {
            val job = currentCoroutineContext()
            if (id.isEmpty() || !i.follow(id) { job.ensureActive(); w.movedAt = SystemClock.elapsedRealtime() }) return null
        } else while (true) {
            currentCoroutineContext().ensureActive()
            w.movedAt = SystemClock.elapsedRealtime()
            val q = i.status(by, t.dst) ?: return Fail.UNKNOWN_INSTALL
            if (q.failed) { runCatching { i.cancel(by, t.dst) }; throw InstallRefused(q.message.ifBlank { "?" }) }
            if (q.handed) return null
            if (q.done) break
            note { if (it.percent == q.percent) it else it.copy(percent = q.percent) }
            delay(1_500)
        }
        note { it.copy(percent = 100.takeIf { by.progress }, confirmed = true) }
        if (t.deleteAfter && by.frees) runCatching { FtpClient(c.host, c.ftpPort, wifi.sockets).connect().use { it.delete(t.dst) } }
        return null
    }

    private fun finish(id: Long, w: Worker, error: String?) {
        workers.remove(id)
        _speeds.value -= id
        update(id) { it.copy(installing = false, state = if (error == null) State.DONE else State.FAILED, error = error, done = if (error == null) it.size else w.done.get()) }
        val t = _items.value.find { it.id == id }
        follow(id)
        if (t != null) ended.tryEmit(t)
        if (t != null && error == null) {
            if (t.kind != Kind.DOWNLOAD) changed.tryEmit(Paths.parent(t.dst))
            if (t.deleteSource) changed.tryEmit(Paths.parent(t.src))
            val gone = folders[t.batch]
            if (gone != null && _items.value.none { it.batch == t.batch && it.state != State.DONE }) {
                folders = folders - t.batch
                save()
                val c = consoles.find(t.consoleId)
                if (c != null) scope.launch(Dispatchers.IO) {
                    // rmdir refuses folders that still hold something, so nothing is lost here
                    runCatching { FtpClient(c.host, c.ftpPort, wifi.sockets).connect().use { ftp -> gone.forEach { d -> runCatching { ftp.rmdir(d) } } } }
                    gone.lastOrNull()?.let { changed.tryEmit(Paths.parent(it)) }
                }
            }
        }
        if (error == null && prefs.now.autoClear) { _items.value = _items.value.filter { it.id != id }; save() }
        pump()
    }

    private class PhoneFull : IOException()
    private class BadImage : IOException()

    private fun prepare(t: Transfer): Transfer {
        if (t.kind == Kind.UPLOAD && !t.sent) return t.copy(size = local.size(t.src) ?: t.size)
        if (t.kind != Kind.DOWNLOAD) return t
        if (StatFs(Environment.getExternalStorageDirectory().path).availableBytes < t.size - t.done + 50_000_000) throw PhoneFull()
        if (t.localUri != null && stillThere(t.localUri)) return t
        if (t.convert) return t.copy(localUri = Uri.fromFile(File(ctx.cacheDir, "convert-${t.id}").apply { delete() }).toString())
        return t.copy(localUri = create(t.dst, t.name).toString())
    }

    /** False when the unfinished file was removed on the phone; the download then starts over in a new one. */
    private fun stillThere(uri: String): Boolean {
        val u = Uri.parse(uri)
        return u.scheme == "file" || ctx.contentResolver.query(u, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.moveToFirst() } == true
    }

    private fun create(folder: String, name: String): Uri {
        val collection = when (folder.substringBefore('/')) {
            Environment.DIRECTORY_PICTURES -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            Environment.DIRECTORY_MOVIES -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return ctx.contentResolver.insert(collection, v) ?: throw IOException("Could not create $name")
    }

    /** Makes a finished download visible to the other apps on the phone. */
    private fun publish(t: Transfer) {
        if (t.kind != Kind.DOWNLOAD) return
        var uri = Uri.parse(t.localUri)
        if (t.convert) {
            val f = File(uri.path!!)
            val image = Jxr.bitmap(f.readBytes()) ?: throw BadImage()
            uri = create(t.dst, t.name)
            try {
                ctx.contentResolver.openOutputStream(uri)!!.use { image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
            } catch (e: IOException) { discard(uri.toString()); throw e }
            f.delete()
        }
        ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    private fun discard(uri: String) {
        val u = Uri.parse(uri)
        if (u.scheme == "file") File(u.path!!).delete() else runCatching { ctx.contentResolver.delete(u, null, null) }
    }
}

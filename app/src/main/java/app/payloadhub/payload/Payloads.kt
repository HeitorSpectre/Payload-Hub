package app.payloadhub.payload

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.payloadhub.Store
import app.payloadhub.core.Entry
import app.payloadhub.core.FtpError
import app.payloadhub.core.Link
import app.payloadhub.core.Paths
import app.payloadhub.core.PayloadSender
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class Payload(
    val id: String, val name: String, val size: Long,
    /** Where it lives on the console; null for files kept on the phone. */
    val remote: String? = null,
    val favorite: Boolean = false, val lastSent: Long = 0, val sentCount: Int = 0,
)

enum class Phase { PREPARING, SENDING, LISTENING, FINISHED, REFUSED, FAILED }
data class Session(val payload: Payload, val phase: Phase = Phase.PREPARING, val sent: Long = 0, val log: String = "")

class Payloads(private val ctx: Context, private val scope: CoroutineScope, private val link: Link) {
    private val dir = File(ctx.filesDir, "payloads").apply { mkdirs() }
    private val store = Store(File(ctx.filesDir, "payloads.json"), ListSerializer(Payload.serializer()), emptyList())
    private val _items = MutableStateFlow(store.read())
    val items: StateFlow<List<Payload>> = _items.asStateFlow()
    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session.asStateFlow()
    private val _remote = MutableStateFlow<List<Payload>?>(null)
    /** Payloads found on the console; null while never searched. */
    val remote: StateFlow<List<Payload>?> = _remote.asStateFlow()
    val searching = MutableStateFlow(false)
    private var sender: PayloadSender? = null
    private var job: Job? = null

    private fun set(list: List<Payload>) { _items.value = list; scope.launch(Dispatchers.IO) { store.write(list) } }
    private fun file(p: Payload) = File(dir, p.id)

    /** Keeps a copy, so the payload is still here if the original file is moved or deleted. */
    suspend fun import(uris: List<Uri>): Int {
        var failed = 0
        for (u in uris) {
            val p = withContext(Dispatchers.IO) {
                runCatching {
                    val name = ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: u.lastPathSegment ?: "payload.elf"
                    val id = UUID.randomUUID().toString()
                    val f = File(dir, id)
                    try {
                        val n = ctx.contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                        if (n == 0L) throw IOException("Empty")
                        Payload(id, name, n)
                    } catch (e: Exception) { f.delete(); throw e }
                }.getOrNull()
            }
            if (p == null) { failed++; continue }
            // the same name again is a new version: it takes the old one's place
            val old = _items.value.find { it.remote == null && it.name == p.name }
            old?.let { file(it).delete() }
            set(listOf(p.copy(favorite = old?.favorite ?: false, lastSent = old?.lastSent ?: 0, sentCount = old?.sentCount ?: 0)) + _items.value.filter { it != old })
        }
        return failed
    }

    fun favorite(p: Payload) = set(if (_items.value.any { it.id == p.id }) _items.value.map { if (it.id == p.id) it.copy(favorite = !it.favorite) else it } else _items.value + p.copy(favorite = true))

    fun remove(p: Payload) { if (p.remote == null) file(p).delete(); set(_items.value.filter { it.id != p.id }) }

    fun fromConsole(path: String, size: Long) = _items.value.find { it.remote == path }?.copy(size = size) ?: Payload(UUID.randomUUID().toString(), Paths.name(path), size, remote = path)

    fun forget() { _remote.value = null }

    fun search() {
        if (searching.value) return
        searching.value = true
        scope.launch {
            val found = mutableListOf<Payload>()
            try {
                link.files.use { c ->
                    fun ls(d: String): List<Entry> = try { c.list(d) } catch (_: FtpError) { emptyList() }
                    fun show() { _remote.value = found.distinctBy { it.remote }.sortedBy { it.name.lowercase() } }
                    fun walk(d: String, depth: Int) {
                        for (e in ls(d)) {
                            val p = Paths.join(d, e.name)
                            if (e.isDir) { if (depth > 0) walk(p, depth - 1) }
                            else if (e.size > 0 && e.name.substringAfterLast('.').lowercase() in setOf("elf", "bin") && found.size < 300) { found += fromConsole(p, e.size); show() }
                        }
                    }
                    walk("/data", 0)
                    for (d in listOf("/data/pldmgr/payloads", "/data/payloads", "/data/ps5_autoloader", "/data/etaHEN", "/data/nexHEN")) walk(d, 2)
                    for (n in 0..7) if (ls("/mnt/usb$n").isNotEmpty()) { walk("/mnt/usb$n", 0); walk("/mnt/usb$n/payloads", 2); walk("/mnt/usb$n/ps5_autoloader", 1) }
                }
                _remote.value = found.distinctBy { it.remote }.sortedBy { it.name.lowercase() }
            } catch (_: IOException) {
                if (_remote.value == null) _remote.value = emptyList()
            } finally {
                searching.value = false
            }
        }
    }

    /** The first bytes decide whether the loader will take it. */
    suspend fun isElf(p: Payload): Boolean? = if (p.remote != null) null else withContext(Dispatchers.IO) {
        runCatching { file(p).inputStream().use { val b = ByteArray(4); it.read(b); PayloadSender.isElf(b) } }.getOrNull()
    }

    fun send(p: Payload) {
        val c = link.console ?: return
        stop()
        _session.value = Session(p)
        job = scope.launch {
            var delivered = false
            fun edit(f: (Session) -> Session) = _session.update { s -> if (s?.payload?.id == p.id) f(s) else s }
            try {
                // read from the console first: this way every loader works, not only those that accept paths
                val data = if (p.remote == null) null else link.files.use { ftp -> val s = ftp.read(p.remote); s.readBytes().also { s.close() } }
                val size = data?.size?.toLong() ?: p.size
                val s = PayloadSender(c.host, c.elfPort, link.sockets).also { sender = it }
                edit { it.copy(phase = Phase.SENDING, payload = p.copy(size = size)) }
                withContext(Dispatchers.IO) {
                    (data?.inputStream() ?: file(p).inputStream()).use { input ->
                        s.send(input, size, { n -> edit { it.copy(sent = n) } }, { delivered = true; edit { it.copy(phase = Phase.LISTENING) } }) { t -> edit { it.copy(log = (it.log + t).takeLast(60_000)) } }
                    }
                }
                val refused = PayloadSender.refused(_session.value?.log.orEmpty())
                edit { it.copy(phase = if (refused) Phase.REFUSED else Phase.FINISHED) }
                link.elfAnswered(true)
            } catch (_: IOException) {
                edit { it.copy(phase = if (delivered) Phase.FINISHED else Phase.FAILED) }
                if (!delivered) link.elfAnswered(false)
            }
            if (delivered) set(_items.value.let { l ->
                val done = (l.find { it.id == p.id } ?: p).let { it.copy(size = if (p.remote != null) p.size else it.size, lastSent = System.currentTimeMillis(), sentCount = it.sentCount + 1) }
                listOf(done) + l.filter { it.id != p.id }
            })
        }
    }

    /** Stops listening. A payload that is already running on the console keeps running. */
    fun stop() {
        val s = sender
        sender = null
        scope.launch(Dispatchers.IO) { s?.close() }
        if (_session.value?.phase == Phase.LISTENING) _session.update { it?.copy(phase = Phase.FINISHED) }
    }

    fun dismiss() { stop(); _session.value = null }
}

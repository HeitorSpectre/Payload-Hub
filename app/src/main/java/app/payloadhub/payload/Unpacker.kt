package app.payloadhub.payload

import android.content.Context
import android.net.Uri
import app.payloadhub.Preferences
import app.payloadhub.R
import app.payloadhub.Store
import app.payloadhub.core.*
import app.payloadhub.files.FilesModel
import app.payloadhub.transfer.*
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A file chosen by the owner. [src] is on the phone, or a path when it is already on the console. */
data class Picked(val name: String, val size: Long, val src: String)

/** What the owner confirms before anything moves. */
data class UnpackSheet(
    val onConsole: Boolean = false, val sets: List<ArchiveSet> = emptyList(), val pkgs: List<Picked> = emptyList(), val files: Map<String, Picked> = emptyMap(), val rejected: Int = 0,
    val installers: List<Installer> = emptyList(), val chosen: Installer? = null, val places: List<String> = listOf(HOME), val place: String = HOME, val reading: Boolean = true,
) {
    val installer get() = chosen ?: installers.firstOrNull()
    val ready get() = !reading && (sets.isNotEmpty() || pkgs.isNotEmpty()) && sets.all { it.complete }
    fun size(s: ArchiveSet) = s.parts.sumOf { files[it]?.size ?: 0 }

    companion object { const val HOME = "/data/homebrew" }
}

/** An order that waits for its files to reach the console. The passwords stay out: this goes to the disk of the phone. */
@Serializable data class Pending(val batch: Long, val consoleId: String, val order: HubOrder)

/** Has the console extract compressed files and install what is inside. */
class Unpacker(private val ctx: Context, private val scope: CoroutineScope, private val link: Link, private val wifi: Wifi, private val transfers: TransferEngine, private val files: FilesModel, private val packages: Packages, private val prefs: Preferences, val passwords: Passwords, private val open: (URL) -> URLConnection) {
    val sheet = MutableStateFlow<UnpackSheet?>(null)
    private val _jobs = MutableStateFlow<List<HubJob>>(emptyList())
    /** What the console is doing, newest first. */
    val jobs: StateFlow<List<HubJob>> = _jobs.asStateFlow()
    private val store = Store(File(ctx.filesDir, "unpack.json"), ListSerializer(Pending.serializer()), emptyList())
    private val pending = MutableStateFlow(store.read())
    private val poke = Channel<Unit>(Channel.CONFLATED)
    private val starting = Mutex()
    private var job: Job? = null

    init {
        scope.launch {
            var owner: String? = null
            combine(link.state.map { it.status to it.console }.distinctUntilChanged(), link.visible) { s, v -> s to v }.collectLatest { (l, v) ->
                val (s, console) = l
                if (console != owner) { owner = console; _jobs.value = emptyList() }
                if (s != Status.ONLINE) { _jobs.value = emptyList(); return@collectLatest }
                if (!v) return@collectLatest
                while (true) {
                    refresh()
                    withTimeoutOrNull(if (_jobs.value.any { it.active }) 1_500 else 8_000) { poke.receive() }
                }
            }
        }
        scope.launch {
            // the queue changes twice a second, and a delivery must not start over each time
            combine(transfers.items, pending, link.state) { t, p, l -> p.filter { o -> o.consoleId == link.console?.id && t.none { it.batch == o.batch && it.state != State.DONE } } to l.status }
                .distinctUntilChanged().collectLatest { (ready, _) -> ready.firstOrNull()?.let { deliver(it) } }
        }
    }

    private suspend fun refresh() {
        val c = link.console ?: return
        val new = withContext(Dispatchers.IO) { runCatching { client(c).jobs() }.getOrNull() }
        if (link.console?.id == c.id) _jobs.value = new.orEmpty().reversed()
    }

    private fun client(c: Console) = HubClient(c.host, open = open)

    // ---- choosing

    fun fromPhone(uris: List<Uri>) = prepare(false) { uris.mapNotNull { u -> files.keep(u); files.info(u)?.let { (name, size) -> Picked(name, size, u.toString()) } } to uris.size }

    /** The other parts of a chosen file are in the same folder, so one part is enough. */
    fun fromConsole(dir: String, chosen: List<Entry>, all: List<Entry>) = prepare(true) {
        val names = chosen.mapTo(mutableSetOf()) { it.name }
        val wanted = Archives.group(all.filter { !it.isDir }.map { it.name }).filter { s -> s.parts.any { it in names } }.flatMapTo(mutableSetOf()) { it.parts } + names
        all.filter { it.name in wanted }.map { Picked(it.name, it.size, Paths.join(dir, it.name)) } to wanted.size
    }

    private fun prepare(onConsole: Boolean, read: () -> Pair<List<Picked>, Int>) {
        job?.cancel()
        sheet.value = UnpackSheet(onConsole)
        job = scope.launch {
            val s = withContext(Dispatchers.IO) {
                val (all, asked) = read()
                val list = all.distinctBy { it.name }
                val sets = Archives.group(list.map { it.name })
                val pkgs = list.filter { it.name.endsWith(".pkg", true) }
                val c = link.console
                UnpackSheet(onConsole, sets, pkgs, list.associateBy { it.name }, asked - sets.sumOf { it.parts.size } - pkgs.size, c?.let { packages.find(it) }.orEmpty(), places = places(), reading = false)
            }
            sheet.value = s.copy(place = prefs.now.unpackPlace.takeIf { it in s.places } ?: UnpackSheet.HOME)
        }
    }

    /** The console and the drives in it. A drive that is not connected is an empty folder. */
    private suspend fun places(): List<String> = listOf(UnpackSheet.HOME) + runCatching {
        link.files.use { f ->
            f.list("/mnt").filter { it.isDir && DRIVE.matches(it.name) }.map { "/mnt/${it.name}" }.filter { d -> runCatching { f.list(d).isNotEmpty() }.getOrDefault(false) }.map { "$it/homebrew" }
        }
    }.getOrDefault(emptyList())

    fun choose(i: Installer) { sheet.value = sheet.value?.copy(chosen = i) }
    fun place(p: String) { sheet.value = sheet.value?.copy(place = p) }
    fun dismiss() { job?.cancel(); sheet.value = null }

    fun confirm(clean: Boolean, early: Boolean) {
        val s = sheet.value?.takeIf { it.ready } ?: return
        val c = link.console ?: return
        dismiss()
        prefs.set { it.copy(unpackClean = clean, unpackPlace = s.place) }
        val first = s.sets.firstOrNull()?.name ?: s.pkgs.first().name
        val more = s.sets.size + s.pkgs.size - 1
        // the language chosen in the app may not be the phone's
        val words = ctx.createConfigurationContext(prefs.override(ctx.resources.configuration))
        fun order(path: (String) -> String) = HubOrder(if (more > 0) "$first +$more" else first, s.sets.map { HubSet(path(it.first), it.parts.map(path)) }, s.pkgs.map { path(it.name) }, s.installer?.name.orEmpty(), s.place, clean, clean && early,
            mapOf("done" to R.string.tv_done, "kept" to R.string.tv_kept, "password" to R.string.tv_password, "failed" to R.string.tv_failed).mapValues { words.getString(it.value) })
        scope.launch {
            say {
                start(c)
                if (s.onConsole) {
                    send(c, order { s.files.getValue(it).src })
                    files.messages.emit(R.string.unpack_started to emptyList())
                } else {
                    val batch = transfers.newId()
                    // next to where the games go, so nothing has to cross from one drive to another
                    val dir = (if (s.place.startsWith("/data/")) "/data" else Paths.parent(s.place)) + "/PayloadHub/inbox/$batch"
                    link.files.use { f ->
                        var p = ""
                        for (part in dir.split('/').filter { it.isNotEmpty() }) { p += "/$part"; if (p != "/data" && p != "/mnt" && !DRIVE.matches(part)) try { f.mkdir(p) } catch (e: FtpError) { if (!e.exists) throw e } }
                    }
                    val picked = (s.sets.flatMap { it.parts } + s.pkgs.map { it.name }).map { s.files.getValue(it) }
                    // the queue first: an order whose files are not in it would count as delivered
                    transfers.add(picked.map { Transfer(transfers.newId(), c.id, Kind.UPLOAD, it.name, it.src, "$dir/${it.name}", it.size, batch = batch) })
                    pending(pending.value + Pending(batch, c.id, order { "$dir/$it" }))
                    files.messages.emit(R.string.added_to_queue to listOf(picked.size))
                }
            }
        }
    }

    // ---- the console's side

    /** Every file of this order has arrived, so the console takes over. */
    private suspend fun deliver(p: Pending) {
        while (true) {
            val c = link.console?.takeIf { it.id == p.consoleId } ?: return
            try { start(c); send(c, p.order); pending(pending.value - p); return }
            catch (e: HubRefused) {
                // "already" means that it had been delivered and only the answer got lost
                if (e.reason != "already") files.messages.tryEmit(if (e.reason.startsWith("missing:")) R.string.unpack_missing to listOf(e.reason.substringAfter(':')) else R.string.console_said to listOf(e.reason))
                pending(pending.value - p)
                return
            }
            catch (_: NoLoader) { files.messages.emit(R.string.unpack_no_loader to emptyList()); delay(30_000) }
            catch (_: IOException) { delay(5_000) }
        }
    }

    private fun pending(list: List<Pending>) { store.write(list); pending.value = list }
    private class NoLoader : IOException()

    private suspend fun send(c: Console, o: HubOrder) {
        withContext(Dispatchers.IO) { client(c).add(o.copy(passwords = passwords.list.value.map { it.password })) }
        poke.trySend(Unit)
    }

    /** Makes sure that the helper runs on the console, in the version that this app knows. */
    private suspend fun start(c: Console) = starting.withLock {
        withContext(Dispatchers.IO) {
            val now = runCatching { client(c).status() }.getOrNull()
            if (now != null && (now.version >= HubClient.VERSION || now.busy)) return@withContext
            val elf = ctx.assets.open("payloadhub.elf").use { it.readBytes() }
            val sender = PayloadSender(c.host, c.elfPort, wifi.sockets)
            // the loader keeps this open for as long as the helper lives
            val sending = scope.launch(Dispatchers.IO) { runCatching { sender.send(elf.inputStream(), elf.size.toLong(), {}, {}, {}) } }
            try {
                repeat(30) {
                    delay(500)
                    if ((runCatching { client(c).status() }.getOrNull()?.version ?: 0) >= HubClient.VERSION) return@withContext
                }
                throw NoLoader()
            } finally { sender.close(); sending.cancel() }
        }
    }

    /** Starts the helper when it is needed and asks it for something. Says what went wrong, and answers false. */
    suspend fun helper(c: Console, block: HubClient.() -> Unit): Boolean { var done = false; say { start(c); withContext(Dispatchers.IO) { client(c).block() }; done = true }; return done }

    private suspend fun say(block: suspend () -> Unit) = try { block() }
        catch (e: HubRefused) { files.messages.emit(when (e.reason) { "running" -> R.string.close_game to emptyList(); "busy" -> R.string.console_busy to emptyList(); "missing" -> R.string.already_gone to emptyList(); else -> R.string.console_said to listOf(e.reason) }) }
        catch (_: NoLoader) { files.messages.emit(R.string.unpack_no_loader to emptyList()) }
        catch (e: FtpError) { files.messages.emit(R.string.console_said to listOf(e.text)) }
        catch (_: IOException) { files.messages.emit(R.string.lost_connection to emptyList()) }

    private fun act(block: HubClient.() -> Unit) {
        val c = link.console ?: return
        scope.launch { say { withContext(Dispatchers.IO) { client(c).block() } }; poke.trySend(Unit) }
    }
    fun answer(j: HubJob, password: String, keep: Boolean) { if (keep) passwords.put(password); act { password(j.id, password) } }
    fun retry(j: HubJob, early: Boolean = false) { val all = passwords.list.value.map { it.password }; act { retry(j.id, early, all) } }
    fun cancel(j: HubJob) = act { cancel(j.id) }
    fun remove(j: HubJob) = act { remove(j.id) }
    fun clearFinished() { val over = jobs.value.filter { it.over }; if (over.isNotEmpty()) act { over.forEach { remove(it.id) } } }

    private companion object { val DRIVE = Regex("(ext|usb)\\d") }
}

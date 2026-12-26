package app.payloadhub.payload

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import app.payloadhub.Preferences
import app.payloadhub.R
import app.payloadhub.core.*
import app.payloadhub.files.FilesModel
import app.payloadhub.transfer.*
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One package chosen by the owner. [src] is a file on the phone, or a path when it is already on the console. */
data class Package(val name: String, val size: Long, val src: String, val onConsole: Boolean, val info: PkgInfo?)

/** What the owner confirms before anything moves. [reading] while the packages and the console are being checked. */
data class InstallSheet(val packages: List<Package> = emptyList(), val rejected: Int = 0, val installers: List<Installer> = emptyList(), val chosen: Installer? = null, val reading: Boolean = true) {
    val installer get() = chosen?.takeIf { it in installers } ?: installers.firstOrNull { i -> packages.all { !it.onConsole || i.takes(it.src) } } ?: installers.firstOrNull()
    /** Packages already on the console that [installer] cannot reach where they are. */
    val outOfReach get() = installer?.let { i -> packages.any { it.onConsole && !i.takes(it.src) } } == true
}

/** Sends packages to the console and has them installed there. */
class Packages(private val ctx: Context, private val scope: CoroutineScope, private val link: Link, private val wifi: Wifi, private val transfers: TransferEngine, private val files: FilesModel, private val prefs: Preferences) {
    val sheet = MutableStateFlow<InstallSheet?>(null)
    private var job: Job? = null

    fun fromPhone(uris: List<Uri>) = prepare {
        uris.map { u ->
            files.keep(u)
            val (name, size) = files.info(u) ?: return@map null
            var real = 0L
            val info = runCatching {
                ctx.contentResolver.openFileDescriptor(u, "r")!!.use { fd ->
                    ParcelFileDescriptor.AutoCloseInputStream(fd).channel.let { c ->
                        real = c.size()
                        Pkg.read(Locale.getDefault().toLanguageTag()) { at, n ->
                            val b = java.nio.ByteBuffer.allocate(n)
                            while (b.hasRemaining() && c.read(b, at + b.position()) > 0) Unit
                            b.array().copyOf(b.position())
                        }
                    }
                }
            }.getOrNull() ?: return@map null
            Package(name, if (real > 0) real else size, u.toString(), false, info)
        }
    }

    fun fromConsole(dir: String, list: List<Entry>) = prepare { list.map { Package(it.name, it.size, Paths.join(dir, it.name), true, null) } }

    private fun prepare(read: () -> List<Package?>) {
        job?.cancel()
        sheet.value = InstallSheet()
        job = scope.launch {
            val console = link.console
            val (all, installers) = withContext(Dispatchers.IO) { read() to console?.let { find(it) }.orEmpty() }
            // the update and the extras need the game to be there first
            sheet.value = InstallSheet(all.filterNotNull().sortedBy { it.info?.kind?.ordinal ?: 0 }, all.count { it == null }, installers, reading = false)
        }
    }

    fun check() { val s = sheet.value ?: return; job?.cancel(); sheet.value = s.copy(reading = true); job = scope.launch { val i = withContext(Dispatchers.IO) { link.console?.let { find(it) }.orEmpty() }; sheet.value = s.copy(installers = i, reading = false) } }
    fun dismiss() { job?.cancel(); sheet.value = null }

    fun choose(i: Installer) { sheet.value = sheet.value?.copy(chosen = i) }

    /** The folder on the console tells OnionHEN from HyperHEN. With both there, the owner picks. */
    suspend fun find(c: Console): List<Installer> {
        val all = installer(c).find()
        if (all.none { it.staged }) return all
        val data = runCatching { link.files.use { f -> f.list("/data").map { it.name } } }.getOrDefault(emptyList())
        return all.filter { i -> !i.staged || Paths.name(Paths.parent(i.folder)) in data }.ifEmpty { all }
    }

    private fun installer(c: Console) = PkgInstaller(c.host, sockets = wifi.sockets) { wifi.open(it) }

    fun confirm(delete: Boolean) {
        val s = sheet.value ?: return
        val console = link.console ?: return
        val installer = s.installer ?: return
        dismiss()
        if (s.packages.any { !it.onConsole }) if (installer.frees) prefs.set { it.copy(pkgDelete = delete) }
        scope.launch {
            val game = { p: Package -> p.info?.contentId?.substring(7, 16).orEmpty() }
            try {
                val taken = if (s.packages.all { it.onConsole }) mutableSetOf() else link.files.use { c ->
                    for (d in listOf(Paths.parent(installer.folder), installer.folder)) try { c.mkdir(d) } catch (e: FtpError) { if (!e.exists) throw e }
                    c.list(installer.folder).mapTo(mutableSetOf()) { it.name }
                }
                val batch = transfers.newId()
                transfers.add(s.packages.map { p ->
                    val label = p.info?.title?.let { t -> if (p.info.kind == PkgKind.GAME || p.info.version == null) t else "$t ${p.info.version}" } ?: p.name
                    if (p.onConsole) Transfer(transfers.newId(), console.id, Kind.INSTALL, label, p.src, p.src, p.size, done = p.size, batch = batch, install = true, sent = true, installer = installer, deleteAfter = delete && installer.frees, game = game(p), base = p.info?.kind == PkgKind.GAME)
                    else {
                        val name = (if (installer.staged) Pkg.strictName(p.name, taken) else Paths.free(Pkg.safeName(p.name), taken)).also { taken += it }
                        Transfer(transfers.newId(), console.id, Kind.UPLOAD, label, p.src, Paths.join(installer.folder, name), p.size, batch = batch, install = true, installer = installer, deleteAfter = delete && installer.frees, game = game(p), base = p.info?.kind == PkgKind.GAME)
                    }
                })
                files.messages.emit(R.string.added_to_queue to listOf(s.packages.size))
            } catch (e: FtpError) {
                files.messages.emit(R.string.console_said to listOf(e.text))
            } catch (_: IOException) {
                files.messages.emit(R.string.lost_connection to emptyList())
            }
        }
    }
}

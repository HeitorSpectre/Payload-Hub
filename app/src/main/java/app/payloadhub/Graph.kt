package app.payloadhub

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.AtomicFile
import app.payloadhub.core.Consoles
import app.payloadhub.core.Link
import app.payloadhub.core.Wifi
import app.payloadhub.files.FilesModel
import app.payloadhub.games.Library
import app.payloadhub.media.Gallery
import app.payloadhub.payload.Manager
import app.payloadhub.payload.Packages
import app.payloadhub.payload.Passwords
import app.payloadhub.payload.Payloads
import app.payloadhub.payload.Unpacker
import app.payloadhub.transfer.TransferEngine
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Graph.start(this)
    }
}

/** Everything that lives as long as the app does. */
@SuppressLint("StaticFieldLeak") // application context
object Graph {
    lateinit var ctx: Context private set
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var prefs: Preferences private set
    lateinit var wifi: Wifi private set
    lateinit var consoles: Consoles private set
    lateinit var link: Link private set
    lateinit var transfers: TransferEngine private set
    lateinit var gallery: Gallery private set
    lateinit var payloads: Payloads private set
    lateinit var files: FilesModel private set
    lateinit var manager: Manager private set
    lateinit var packages: Packages private set
    lateinit var unpacker: Unpacker private set
    lateinit var library: Library private set
    lateinit var updater: Updater private set

    fun start(app: Application) {
        ctx = app
        prefs = Preferences(app)
        wifi = Wifi(app)
        consoles = Consoles(app)
        link = Link(scope, wifi, consoles)
        transfers = TransferEngine(app, scope, wifi, consoles, prefs)
        gallery = Gallery(app, scope, link)
        payloads = Payloads(app, scope, link)
        manager = Manager(app, scope, link) { wifi.open(it) }
        updater = Updater(app, scope, BuildConfig.UPDATES, "https://github.com/HeitorSpectre/Payload-Hub/releases/latest")
        files = FilesModel(app, scope, link, transfers, prefs)
        packages = Packages(app, scope, link, wifi, transfers, files, prefs)
        unpacker = Unpacker(app, scope, link, wifi, transfers, files, packages, prefs, Passwords(File(app.filesDir, "passwords.bin"))) { wifi.open(it) }
        library = Library(app, scope, link, transfers, files, unpacker)
    }
}

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** One JSON file that is either the old version or the new one, never half of each. */
class Store<T>(file: File, private val serializer: KSerializer<T>, private val default: T) {
    private val file = AtomicFile(file)

    fun read(): T = runCatching { json.decodeFromString(serializer, file.readFully().decodeToString()) }.getOrDefault(default)

    @Synchronized fun write(value: T) {
        val out = runCatching { file.startWrite() }.getOrNull() ?: return
        try {
            out.write(json.encodeToString(serializer, value).toByteArray())
            file.finishWrite(out)
        } catch (_: Exception) {
            file.failWrite(out)
        }
    }
}

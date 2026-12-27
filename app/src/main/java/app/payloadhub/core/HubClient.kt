package app.payloadhub.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The helper on the console answered and said no. */
class HubRefused(val reason: String) : IOException(reason)

@Serializable data class HubPlace(val path: String, val free: Long = -1)
@Serializable data class HubStatus(val app: String = "", val version: Int = 0, val busy: Boolean = false, val installers: List<String> = emptyList(), val places: List<HubPlace> = emptyList())
@Serializable data class HubSet(val first: String, val parts: List<String>)
/** [kind] is 0 for the game, 1 for an update and 2 for extra content. */
@Serializable data class HubPkg(val title: String = "", val version: String = "", val kind: Int = 0, val state: String = "", val percent: Int = 0, val error: String = "")
@Serializable data class HubOrder(val name: String, val sets: List<HubSet>, val pkgs: List<String>, val installer: String, val dest: String, val clean: Boolean, val early: Boolean, val notes: Map<String, String> = emptyMap(), val passwords: List<String> = emptyList())
@Serializable data class HubJob(
    val id: String, val name: String = "", val state: String = "", val stage: String = "", val current: String = "", val error: String = "", val arg: String = "",
    val installer: String = "", val clean: Boolean = false, val early: Boolean = false, val kept: Boolean = false, val done: Long = 0, val total: Long = 0, val pkgs: List<HubPkg> = emptyList(), val results: List<String> = emptyList(),
) {
    val active get() = state == "queued" || state == "running"
    val over get() = state == "done" && !kept
}
@Serializable private data class Jobs(val jobs: List<HubJob>)
@Serializable private data class Reply(val ok: Boolean = false, val error: String = "", val id: String = "")
@Serializable private data class Uninstall(val title: String, val kind: String, val dir: String)
@Serializable private data class About(val id: String, val password: String? = null, val early: Boolean? = null, val installer: String? = null, val passwords: List<String>? = null)

/** Talks to the program that extracts and installs on the console. */
class HubClient(private val host: String, private val port: Int = PORT, private val open: (URL) -> URLConnection = { it.openConnection() }) {
    /** Null when something else uses that port. */
    fun status(): HubStatus? = runCatching { json.decodeFromString(HubStatus.serializer(), call("/api/status")) }.getOrElse { if (it is IOException) throw it else null }?.takeIf { it.app == "payloadhub" }
    fun jobs(): List<HubJob> = json.decodeFromString(Jobs.serializer(), call("/api/jobs")).jobs
    fun add(o: HubOrder): String = post("/api/jobs", json.encodeToString(HubOrder.serializer(), o)).id
    fun password(id: String, password: String) { post("/api/password", about(About(id, password = password))) }
    fun retry(id: String, early: Boolean, passwords: List<String>) { post("/api/retry", about(About(id, early = early, passwords = passwords))) }
    fun cancel(id: String) { post("/api/cancel", about(About(id))) }
    fun remove(id: String) { post("/api/remove", about(About(id))) }

    /** Removes the update of a game, or the extra content in [dir]. */
    fun uninstall(title: String, dir: String?) { post("/api/uninstall", json.encodeToString(Uninstall.serializer(), Uninstall(title, if (dir == null) "patch" else "dlc", dir.orEmpty()))) }

    private fun about(a: About) = json.encodeToString(About.serializer(), a)
    private fun post(path: String, body: String): Reply {
        val r = json.decodeFromString(Reply.serializer(), call(path, body))
        if (!r.ok) throw HubRefused(r.error)
        return r
    }

    private fun call(path: String, body: String? = null): String {
        val c = open(URL("http", host, port, path)) as HttpURLConnection
        try {
            c.connectTimeout = 4_000
            c.readTimeout = 30_000
            c.useCaches = false
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("X-Payload-Hub", "1")
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            return (if (c.responseCode < 400) c.inputStream else c.errorStream ?: throw IOException("${c.responseCode}")).use { it.readBytes().decodeToString() }
        } finally { c.disconnect() }
    }

    companion object {
        const val PORT = 8796
        /** The version that comes inside the app. */
        const val VERSION = 5
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    }
}

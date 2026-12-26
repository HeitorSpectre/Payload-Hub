package app.payloadhub.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder
import javax.net.SocketFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** The installer answered and said no. */
class InstallRefused(val text: String) : IOException(text)

/**
 * The programs that can install a package on the console, best first. [progress] says how far it is, [frees] is sure about the end,
 * so the package can go away, and [anywhere] takes packages from every folder, not only from its own.
 */
enum class Installer(val label: String, val folder: String, val progress: Boolean, val frees: Boolean, val anywhere: Boolean) {
    NEXHEN("nexHEN", "/data/nexHEN/pkgs", true, true, true),
    PKG_MANAGER("PKG Manager", "/data/PayloadHub/pkgs", true, true, true),
    ONIONHEN("OnionHEN", "/data/OnionHEN/pkgs", false, false, false),
    HYPERHEN("HyperHEN", "/data/HyperHEN/pkgs", false, false, false),
    ETAHEN("etaHEN", "/data/etaHEN/pkgs", false, false, true);

    /** OnionHEN and HyperHEN share the same installer. */
    val staged get() = this == ONIONHEN || this == HYPERHEN
    fun takes(path: String) = anywhere || Paths.parent(path) == folder
}

/** [state] is waiting, installing, done, error, or handed when the console went on alone and says nothing more. */
data class Installing(val id: Long, val target: String, val state: String, val percent: Int, val message: String) {
    val done get() = state == "done"
    val failed get() = state == "error"
    val handed get() = state == "handed"
}

/** Talks to whichever package installer is open on the console. */
class PkgInstaller(private val host: String, private val port: Int = 9090, private val managerPort: Int = 8844, private val statusPort: Int = 12800, private val sockets: SocketFactory = SocketFactory.getDefault(), private val open: (URL) -> URLConnection = { it.openConnection() }) {
    /** Every installer that answers. The one OnionHEN and HyperHEN share does not tell which of them it is, so both come back. */
    fun find(): List<Installer> = buildList {
        if (listens(port)) {
            try { nexhen(); add(Installer.NEXHEN) } catch (_: InstallRefused) { // a web server, but another one
                if (runCatching { json(call("GET", "/ping")).text("name") }.getOrNull() == "pkg-server") { add(Installer.ONIONHEN); add(Installer.HYPERHEN) }
            } catch (_: IOException) { if (!speaksWeb()) add(Installer.ETAHEN) }
        }
        if (listens(managerPort) && runCatching { manager() }.isSuccess) add(Installer.PKG_MANAGER)
    }.sorted()

    private fun listens(p: Int) = try { sockets.createSocket().use { it.connect(InetSocketAddress(host, p), 4_000) }; true } catch (_: IOException) { false }

    /** etaHEN never answers as a web server. One that does is something else, even when the request above failed. */
    private fun speaksWeb() = try {
        sockets.createSocket().use { s ->
            s.connect(InetSocketAddress(host, port), 4_000)
            s.soTimeout = 5_000
            s.getOutputStream().apply { write("GET /state HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
            s.getInputStream().readNBytes(5).decodeToString() == "HTTP/"
        }
    } catch (_: IOException) { false }

    /**
     * The PS5 refuses to install from /data (0x80B2150F) and takes the same folder as /user/data. nexHEN and etaHEN pass on the path
     * as it comes, so they get that one; PKG Manager serves the file itself, and OnionHEN and HyperHEN put the path together on their own.
     */
    private fun system(path: String) = if (path.startsWith("/data/")) "/user$path" else path

    private fun nexhen() = list("items", call("GET", "/state")).map { i -> Installing(i.long("id"), i.text("target"), i.text("state"), i.percent("pct"), i.text("msg")) }

    private fun manager() = list("jobs", call("GET", "/api/queue", at = managerPort)).map { i ->
        val state = when (val s = i.text("state")) { "completed" -> "done"; "submitted" -> "handed"; "failed", "blocked", "canceled", "aborted" -> "error"; "installing" -> s; else -> "waiting" }
        Installing(i.long("id"), i.text("path"), state, i.percent("progress"), i.text("error"))
    }

    /** The newest request for this package, or null when the installer does not know it. */
    fun status(by: Installer, path: String): Installing? = (if (by == Installer.PKG_MANAGER) manager() else nexhen()).filter { it.target == path || by == Installer.NEXHEN && it.target == system(path) }.maxByOrNull { it.id }

    /** Asks for the installation. OnionHEN and HyperHEN return the id to [follow], which is empty when they do not know it. */
    fun install(by: Installer, path: String, size: Long): String {
        when (by) {
            Installer.NEXHEN -> call("POST", "/api/install", body("target", system(path)))
            Installer.PKG_MANAGER -> { val o = json(call("POST", "/api/install", body("path", path), managerPort)); if (o.text("success") != "true") throw InstallRefused(o.text("error").ifEmpty { "?" }) }
            Installer.ETAHEN -> socket(path)
            else -> {
                // the package is already whole in its folder, so only the closing request of an upload is left
                val o = json(call("POST", "/install?name=${URLEncoder.encode(Paths.name(path), "UTF-8")}&offset=$size&total=$size&finalize=1", "", wait = 120_000))
                if (o.text("ok") != "true") throw InstallRefused(o.text("error").ifEmpty { "?" })
                return o.text("content_id")
            }
        }
        return ""
    }

    /** Waits for OnionHEN or HyperHEN to finish. False when they stopped talking about this package before the end. */
    fun follow(id: String, alive: () -> Unit): Boolean {
        val c = open(URL("http://$host:$statusPort/api/stream")) as HttpURLConnection
        try {
            c.connectTimeout = 4_000
            c.readTimeout = 20_000
            var idle = 0
            try { c.connect() } catch (_: java.net.ConnectException) { return false } // its status page is off or on another port
            c.inputStream.bufferedReader().firstLine { line ->
                if (!line.startsWith("data:")) return@firstLine null
                alive()
                val o = json(line.removePrefix("data:"))
                val other = o.text("cid").let { it.isNotEmpty() && it != id }
                when (o.text("phase")) {
                    "complete" -> if (other) null else true
                    "error", "failed" -> if (other) null else throw InstallRefused(o.text("error").ifEmpty { "?" })
                    "idle" -> if (++idle > 40) false else null // about ten seconds
                    else -> { idle = 0; null }
                }
            }?.let { return it }
            return false
        } finally { c.disconnect() }
    }

    private inline fun <T> java.io.BufferedReader.firstLine(look: (String) -> T?): T? { while (true) { val l = readLine() ?: return null; look(l)?.let { return it } } }

    /** True when the console no longer works on this package. Only installers with [Installer.progress] can stop. */
    fun cancel(by: Installer, path: String): Boolean {
        if (!by.progress) return false
        val i = status(by, path) ?: return false
        if (i.done || i.failed) return true
        if (i.handed) return false
        if (by == Installer.NEXHEN) call("POST", "/cancel?id=${i.id}", "") else call("POST", "/api/queue/cancel", """{"id":${i.id}}""", managerPort)
        return true
    }

    /** etaHEN reads one JSON text straight from the socket. */
    private fun socket(path: String) {
        sockets.createSocket().use { s ->
            s.connect(InetSocketAddress(host, port), 4_000)
            s.soTimeout = 60_000
            s.getOutputStream().apply { write(body("url", system(path)).toByteArray()); flush() }
            // the answer may come in pieces, and some keep the connection open after it
            val b = ByteArray(1024); var text = ""; var found: MatchResult? = null
            while (found == null && text.length < 8192) { val n = s.getInputStream().read(b); if (n < 0) break; text += String(b, 0, n); found = RES.find(text) }
            val code = found?.groupValues?.get(1) ?: throw InstallRefused(text.take(200).ifBlank { "?" })
            if (code != "0") throw InstallRefused(code.toLongOrNull()?.let { "0x%08X".format(it.toInt()) } ?: code)
        }
    }

    private companion object { val RES = Regex("\"res\"\\s*:\\s*\"?(-?\\w+)(?=[\",\\s}])") }
    private fun body(key: String, value: String) = JsonObject(mapOf(key to JsonPrimitive(value))).toString()
    private fun json(text: String) = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrElse { throw InstallRefused(text.trim().take(200).ifEmpty { "?" }) }
    private fun list(key: String, text: String) = (json(text)[key] as? JsonArray ?: throw InstallRefused("?")).mapNotNull { it as? JsonObject }
    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull ?: 0
    private fun JsonObject.percent(k: String) = ((this[k] as? JsonPrimitive)?.doubleOrNull ?: 0.0).toInt().coerceIn(0, 100)

    private fun call(method: String, path: String, body: String? = null, at: Int = port, wait: Int = 10_000): String {
        val c = open(URL("http://$host:$at$path")) as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 4_000
            c.readTimeout = wait
            c.useCaches = false
            c.setRequestProperty("Connection", "close")
            if (body != null) {
                val b = body.toByteArray()
                c.setRequestProperty("Content-Type", "application/json")
                c.doOutput = true
                c.setFixedLengthStreamingMode(b.size)
                c.outputStream.use { it.write(b) }
            }
            val code = c.responseCode
            if (code < 0) throw IOException("Not a web server")
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            // some put the reason inside JSON
            if (code !in 200..299) throw InstallRefused(runCatching { json(text).text("error") }.getOrNull()?.ifEmpty { null } ?: text.trim().take(200).ifEmpty { "$code" })
            return text
        } finally { c.disconnect() }
    }
}

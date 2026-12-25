package app.payloadhub.core

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Payload Manager answered and said no. */
class ManagerError(val code: Int, val text: String) : IOException("$code $text")

/** One installed payload. [key] is how the startup list names it. */
data class Slot(val key: String, val name: String, val version: String, val filename: String, val id: String?, val source: String?, val sourceUrl: String?, val checksum: String, val about: String)

/** One payload the manager can download by itself. */
data class Offer(val id: String, val name: String, val version: String, val checksum: String, val about: String, val source: String, val sourceUrl: String)

data class ManagerState(val version: String, val list: List<String>, val enabled: Boolean, val startDelay: Int, val options: Map<String, Boolean>, val slots: List<Slot>)

/** The same payload, installed from somewhere else. */
class OtherSource(val slot: String, val source: String, val version: String) : IOException("Installed from $source")

/** Talks to itsPLK's Payload Manager the way its own page does, so its checks and safe writes always apply. */
class ManagerClient(private val host: String, private val port: Int = PORT, private val open: (URL) -> URLConnection = { it.openConnection() }) {
    fun state(): ManagerState {
        val c = obj(call("GET", "/get_config"))
        val p = obj(call("GET", "/list_payloads"))
        val items = p["items"] as? JsonArray ?: throw ManagerError(0, "items")
        if (c["AUTOLOAD_LIST"] !is JsonPrimitive) throw ManagerError(0, "AUTOLOAD_LIST")
        return ManagerState(
            (p["self"] as? JsonObject)?.text("running_version").orEmpty(), split(c.text("AUTOLOAD_LIST")),
            (c["AUTOLOAD_ENABLED"] as? JsonPrimitive)?.booleanOrNull == true, (c["AUTOLOAD_DELAY"] as? JsonPrimitive)?.intOrNull ?: 0,
            OPTIONS.mapNotNull { k -> (c[k] as? JsonPrimitive)?.booleanOrNull?.let { k to it } }.toMap(),
            items.mapNotNull { it as? JsonObject }.filter { it.text("slot").isNotEmpty() && it.text("id") != SELF }.map {
                val file = it.text("filename")
                Slot(it.text("slot"), it.text("name").ifEmpty { file.replace(Regex("\\.(elf|bin)$", RegexOption.IGNORE_CASE), "") }, it.text("version"), file,
                    it.text("id").ifEmpty { null }, it.text("source_name").ifEmpty { null }, it.text("source_url").ifEmpty { null }, it.text("checksum"), it.text("description"))
            }.sortedBy { it.name.lowercase() },
        )
    }

    /** Only the settings named here change; the manager keeps the others. */
    fun set(vararg values: Pair<String, Any>) {
        val body = JsonObject(values.associate { (k, v) -> k to when (v) { is Boolean -> JsonPrimitive(v); is Number -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) } }).toString().toByteArray()
        call("POST", "/set_config", body.inputStream(), body.size.toLong(), "application/json")
    }

    fun setList(list: List<String>) {
        if (list.any { ',' in it || it.isBlank() || it.any(Char::isISOControl) } || list.sumOf { it.toByteArray().size + 1 } >= 4096) throw ManagerError(0, "AUTOLOAD_LIST")
        set("AUTOLOAD_LIST" to list.joinToString(","))
    }

    fun start(slot: String) { call("POST", "/loadpayload:" + slot.split('/').joinToString("/", transform = ::enc), timeout = 30_000) }
    fun delete(slot: String) { call("POST", "/manage:delete?slot=" + enc(slot), timeout = 30_000) }
    fun exists(filename: String) = (obj(call("GET", "/manage:check?filename=" + enc(filename)))["file_exists"] as? JsonPrimitive)?.booleanOrNull == true

    /** [mode] is new, replace or keep_both. */
    fun upload(filename: String, mode: String, data: InputStream, size: Long, sent: (Long) -> Unit) {
        call("POST", "/manage:upload?filename=${enc(filename)}&mode=$mode", data, size, "application/octet-stream", 60_000, sent)
    }

    fun offers(refresh: Boolean): List<Offer> {
        val o = obj(if (refresh) call("POST", "/repository_refresh", timeout = 90_000) else call("GET", "/repository_payloads", timeout = 90_000))
        return (o["sources"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap { s ->
            (s["payloads"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
                Offer(it.text("id"), it.text("name").ifEmpty { it.text("filename") }, it.text("version"), it.text("checksum"), it.text("description"), s.text("name"), s.text("url"))
            }
        }.filter { it.id.isNotEmpty() && it.id != SELF }
    }

    /** Downloads on the console. Installing again from the same place is how the manager updates. */
    fun install(o: Offer, replace: String? = null) {
        val path = "/repository_install?id=${enc(o.id)}&source_url=${enc(o.sourceUrl)}" + if (replace != null) "&mode=replace&replace_slot=" + enc(replace) else ""
        val r = obj(call("POST", path, timeout = 180_000, refusal = { code, text ->
            val c = runCatching { obj(text)["conflict"] as? JsonObject }.getOrNull()
            if (c != null) OtherSource(c.text("slot"), c.text("source_name"), c.text("version")) else ManagerError(code, message(text))
        }))
        if ((r["ok"] as? JsonPrimitive)?.booleanOrNull != true) throw ManagerError(200, r.text("message"))
    }

    private fun call(method: String, path: String, body: InputStream? = null, size: Long = 0, type: String? = null, timeout: Int = 15_000, sent: (Long) -> Unit = {}, refusal: (Int, String) -> IOException = { c, t -> ManagerError(c, message(t)) }): String {
        val c = open(URL("http://$host:$port$path")) as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 4_000
            c.readTimeout = timeout
            c.useCaches = false
            c.instanceFollowRedirects = false
            c.setRequestProperty("Connection", "close")
            if (method == "POST") {
                // Only on changes: on a read, this header tells the manager that its page is open, and the startup list may begin.
                c.setRequestProperty("X-PLDMGR-Request", "1")
                if (type != null) c.setRequestProperty("Content-Type", type)
                c.doOutput = true
                // a fixed length also stops the system from quietly sending the same order twice
                c.setFixedLengthStreamingMode(size)
                c.outputStream.use { out ->
                    val b = ByteArray(64 * 1024); var n = 0L
                    while (body != null) { val r = body.read(b); if (r < 0) break; out.write(b, 0, r); n += r; sent(n) }
                }
            }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code !in 200..299) throw refusal(code, text)
            return text
        } finally { c.disconnect() }
    }

    companion object {
        const val PORT = 8084
        const val SELF = "pldmgr"
        const val MAX_DELAY = 3_600_000L
        val OPTIONS = listOf("AUTO_BROWSER_OPEN", "AUTOLOAD_RETURN_TO_DASHBOARD", "AUTOLOAD_RETURN_HOME", "KILL_DISC_PLAYER_ON_STARTUP", "SCAN_USB_PAYLOADS", "AUTO_INSTALL_APP", "SHOW_DASHBOARD_ICONS", "MULTI_SOURCES_ENABLED", "PAYLOAD_API_ENABLED")

        fun split(csv: String) = csv.split(',').map { it.trim() }.filter { it.isNotEmpty() }

        /** Milliseconds of a delay entry such as "!6500", or null when the entry is a payload. */
        fun delay(entry: String): Long? = if (entry.startsWith("!")) entry.drop(1).toLongOrNull() else null

        /** What a person types in seconds, with a comma or a dot, as milliseconds. */
        fun seconds(text: String): Long? = text.trim().replace(',', '.').toBigDecimalOrNull()?.movePointRight(3)?.let { if (it.signum() > 0 && it <= MAX_DELAY.toBigDecimal()) it.toLong().takeIf { n -> n > 0 } else null }

        /** Same rule as the manager's own Update button: a newer version, or the same one with other bytes. */
        fun newer(slot: Slot, o: Offer): Boolean {
            val c = compare(o.version, slot.version)
            return c > 0 || c == 0 && o.checksum.isNotEmpty() && slot.checksum.isNotEmpty() && !o.checksum.equals(slot.checksum, true)
        }

        fun compare(a: String, b: String): Int {
            fun parts(v: String) = Regex("\\d+|[a-z]+").findAll(v.trim().lowercase().removePrefix("v")).map { it.value }.toList()
            val x = parts(a); val y = parts(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val p = x.getOrNull(i); val q = y.getOrNull(i)
                // letters after the number mean "before the release": 1.0-beta comes before 1.0
                if (p == null) return if (q!![0].isLetter()) 1 else -1
                if (q == null) return if (p[0].isLetter()) -1 else 1
                if (p[0].isDigit() != q[0].isDigit()) return if (p[0].isDigit()) 1 else -1
                val c = if (p[0].isDigit()) p.toBigInteger().compareTo(q.toBigInteger()) else p.compareTo(q)
                if (c != 0) return c
            }
            return 0
        }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun obj(text: String): JsonObject = try { Json.parseToJsonElement(text) as JsonObject } catch (e: Exception) { throw ManagerError(0, "JSON") }
        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun List<JsonElement>?.orEmpty() = this ?: emptyList()
        private fun message(text: String) = runCatching { obj(text) }.getOrNull()?.let { it.text("message").ifEmpty { it.text("error") } }?.ifEmpty { null } ?: text.trim().take(200)
    }
}

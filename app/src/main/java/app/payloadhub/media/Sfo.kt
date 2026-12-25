package app.payloadhub.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object TitleName {
    /** PS5: param.json, in the phone's language when the game has it. */
    fun fromJson(text: String, locale: String): String? = runCatching {
        val p = Json.parseToJsonElement(text.trimStart('\uFEFF')).jsonObject["localizedParameters"]!!.jsonObject
        val default = p["defaultLanguage"]?.jsonPrimitive?.content
        fun name(k: String?): String? = k?.let(p::get)?.let { runCatching { it.jsonObject["titleName"]!!.jsonPrimitive.content }.getOrNull() }
        name(locale) ?: p.keys.firstOrNull { it.substringBefore('-') == locale.substringBefore('-') }?.let(::name) ?: name(default)
    }.getOrNull()

    /** PS4: param.sfo, a small key and value table. */
    fun fromSfo(b: ByteArray): String? = sfo(b, "TITLE")

    fun sfo(b: ByteArray, key: String): String? = runCatching {
        fun u16(o: Int) = (b[o].toInt() and 255) or (b[o + 1].toInt() and 255 shl 8)
        fun u32(o: Int) = u16(o) or (u16(o + 2) shl 16)
        fun text(o: Int): String { var e = o; while (b[e] != 0.toByte()) e++; return String(b, o, e - o, Charsets.UTF_8) }
        require(u32(0) == 0x46535000)
        val keys = u32(8); val data = u32(12)
        (0 until u32(16)).map { 20 + it * 16 }.firstOrNull { text(keys + u16(it)) == key }?.let { text(data + u32(it + 12)) }
    }.getOrNull()
}

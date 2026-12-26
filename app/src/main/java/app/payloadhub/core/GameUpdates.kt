package app.payloadhub.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Asks Sony for the newest version of a game. Only the code of the game is sent. */
class GameUpdates(private val ps4: String = "http://gs-sec.ww.np.dl.playstation.net/plo/np", private val open: (URL) -> URLConnection = { it.openConnection() }) {
    /** Null when Sony has no update for it. */
    fun newest(t: Title): Newest? {
        val url = if (t.ps5) t.feed.ifEmpty { throw IOException("no address") } else link(ps4, t.id)
        val c = open(URL(url)) as HttpURLConnection
        try {
            c.connectTimeout = 8_000; c.readTimeout = 10_000; c.instanceFollowRedirects = false
            return when (val code = c.responseCode) {
                200 -> c.inputStream.use { s ->
                    val b = ByteArray(MAX); var n = 0
                    while (n < MAX) { val r = s.read(b, n, MAX - n); if (r < 0) break; n += r }
                    parse(String(b, 0, n)) ?: throw IOException("unreadable")
                }
                404 -> null
                else -> throw IOException("$code")
            }
        } finally { c.disconnect() }
    }

    companion object {
        private const val MAX = 512 * 1024
        // the key is public: every PS4 builds the same address with it
        private const val KEY = "AD62E37F905E06BC19593142281C112CEC0E7EC3E97EFDCAEFCDBAAFA6378D84"
        private val PACKAGE = Regex("<package\\s[^>]*>")
        private val FEED = Regex("https://sgst\\.prod\\.dl\\.playstation\\.net/[\\w/.-]+-version\\.xml")

        /** The address comes from the console, so it has to be one of Sony's. */
        fun isFeed(url: String) = FEED.matches(url)

        fun link(base: String, id: String): String {
            val m = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(KEY.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), "HmacSHA256")) }
            return "$base/$id/${m.doFinal("np_$id".toByteArray()).joinToString("") { "%02x".format(it) }}/$id-ver.xml"
        }

        fun parse(xml: String): Newest? = PACKAGE.findAll(xml).mapNotNull { p ->
            fun a(n: String) = Regex("\\s$n=\"([^\"]*)\"").find(p.value)?.groupValues?.get(1)
            val v = (a("version") ?: a("content_ver"))?.takeIf { Regex("\\d+(\\.\\d+)+").matches(it) } ?: return@mapNotNull null
            Newest(v, a("size")?.toLongOrNull() ?: 0, a("system_ver")?.toLongOrNull()?.let { (it ushr 16).toInt() } ?: 0)
        }.maxWithOrNull { x, y -> Titles.compare(x.version, y.version) }
    }
}

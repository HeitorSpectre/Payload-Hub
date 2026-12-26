package app.payloadhub.core

import app.payloadhub.json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

data class Update(val version: String, val url: String, val size: Long, val sha256: String?)

/** Reads the latest release of the app and downloads its APK. Android itself refuses an APK signed by anyone else. */
class Updates(private val address: String, private val page: String? = null) {
    @Serializable private data class Asset(val name: String, val size: Long = 0, val digest: String? = null, @SerialName("browser_download_url") val url: String)
    @Serializable private data class Release(@SerialName("tag_name") val tag: String, val assets: List<Asset> = emptyList())

    /** GitHub answered, but not with what was asked. */
    class Refused(val code: Int) : IOException("HTTP $code")

    /**
     * The newest version, or null when [current] is already it. GitHub's API allows few requests per address, and a VPN
     * shares one address among many people, so the public page of the latest release is the second way.
     */
    fun check(current: String): Update? = try { fromApi(current) } catch (e: Exception) {
        if (page == null || e !is IOException && e !is IllegalArgumentException) throw e
        try { fromPage(page, current) } catch (_: IOException) { throw e }
    }

    /** The page of the latest release sends us on to an address that ends in its tag. */
    private fun fromPage(page: String, current: String): Update? {
        val c = URL(page).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000; c.instanceFollowRedirects = false
        val tag = try { if (c.responseCode !in 301..308) throw Refused(c.responseCode); c.getHeaderField("Location").orEmpty().substringAfter("/releases/tag/", "").substringBefore('?') } finally { c.disconnect() }
        if (!Regex("v\\d[\\w.-]*").matches(tag)) throw IOException("No release there")
        val version = tag.removePrefix("v")
        if (!newer(version, current)) return null
        val url = page.removeSuffix("latest") + "download/$tag/Payload-Hub-$version.apk"
        val size = open(url, head = true) { it.contentLengthLong }
        if (size <= 0) throw IOException("The release has no APK")
        return Update(version, url, size, null)
    }

    private fun fromApi(current: String): Update? {
        val r = json.decodeFromString(Release.serializer(), open(address) { it.inputStream.use { s -> s.readBytes().decodeToString() } })
        val version = r.tag.removePrefix("v")
        if (!newer(version, current)) return null
        val apk = r.assets.find { it.name.endsWith(".apk", true) && it.size > 0 } ?: throw IOException("The release has no APK")
        return Update(version, apk.url, apk.size, apk.digest?.removePrefix("sha256:"))
    }

    /** A dropped connection continues from what is already in the file. */
    fun download(u: Update, to: File, wait: Long = 1_500, progress: (Float) -> Unit) {
        to.parentFile?.mkdirs()
        to.delete()
        var fails = 0
        while (to.length() < u.size) {
            val before = to.length()
            try {
                open(u.url, before) { c ->
                    c.inputStream.use { input ->
                        FileOutputStream(to, c.responseCode == 206).use { out ->
                            var total = if (c.responseCode == 206) before else 0L
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n); total += n
                                progress((total.toFloat() / u.size).coerceAtMost(1f))
                            }
                        }
                    }
                }
                if (to.length() <= before) throw IOException("Nothing arrived")
            } catch (e: IOException) {
                fails = if (to.length() > before) 1 else fails + 1
                if (fails > 5) throw e
                Thread.sleep(wait * fails)
            }
        }
        val hash = MessageDigest.getInstance("SHA-256")
        to.inputStream().use { i -> val buf = ByteArray(64 * 1024); while (true) { val n = i.read(buf); if (n < 0) break; hash.update(buf, 0, n) } }
        val sum = hash.digest().joinToString("") { "%02x".format(it) }
        if (to.length() != u.size || u.sha256 != null && !sum.equals(u.sha256, true)) { to.delete(); throw IOException("The download is damaged") }
    }

    private fun <T> open(url: String, from: Long = 0, head: Boolean = false, read: (HttpURLConnection) -> T): T {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 20_000
        if (head) { c.requestMethod = "HEAD"; c.setRequestProperty("Accept-Encoding", "identity") }
        if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
        try {
            if (c.responseCode != 200 && c.responseCode != 206) throw Refused(c.responseCode)
            return read(c)
        } finally {
            c.disconnect()
        }
    }

    companion object {
        /** 1.10 comes after 1.9, and 1.0.1 after 1.0. */
        fun newer(a: String, b: String): Boolean {
            val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }; val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
            return false
        }
    }
}

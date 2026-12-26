package app.payloadhub

import app.payloadhub.core.Updates
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    private val apk = ByteArray(300_000) { (it * 7).toByte() }
    private val sum = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }

    /** A tiny web server with one release and its APK. */
    private fun <T> served(tag: String, digest: String, cut: Int = Int.MAX_VALUE, limited: Boolean = false, test: (Updates) -> T): T = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1")).use { s ->
        val at = "http://127.0.0.1:${s.localPort}"
        thread(isDaemon = true) {
            runCatching {
                while (true) s.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    val ask = r.readLine().split(' '); val path = ask[1]
                    if (limited && path == "/latest") { c.getOutputStream().write("HTTP/1.1 403 rate limit exceeded\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                    if (path == "/releases/latest") { c.getOutputStream().write("HTTP/1.1 302 Found\r\nLocation: $at/releases/tag/$tag\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@use }
                    var from = 0
                    while (true) { val l = r.readLine(); if (l.isEmpty()) break; if (l.startsWith("Range: bytes=")) from = l.substringAfter('=').removeSuffix("-").toInt() }
                    val body = when (path) {
                        "/latest" -> """{"tag_name":"$tag","extra":1,"assets":[{"name":"notes.txt","size":1,"browser_download_url":"$at/n"},{"name":"Payload-Hub.apk","size":${apk.size},"digest":"sha256:$digest","browser_download_url":"$at/apk"}]}""".toByteArray()
                        "/apk", "/releases/download/$tag/Payload-Hub-${tag.drop(1)}.apk" -> apk.copyOfRange(from, apk.size)
                        else -> null
                    }
                    c.getOutputStream().run { write("HTTP/1.1 ${if (body == null) "404 No" else if (from > 0) "206 Partial" else "200 OK"}\r\nContent-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray()); if (body != null && ask[0] != "HEAD") write(body, 0, minOf(body.size, if (path == "/apk") cut else body.size)); flush() }
                }
            }
        }
        test(Updates("$at/latest", if (limited) "$at/releases/latest" else null))
    }

    @Test fun versions() {
        assertTrue(Updates.newer("1.0.1", "1.0")); assertTrue(Updates.newer("1.10", "1.9")); assertTrue(Updates.newer("2.0", "1.9.9"))
        assertFalse(Updates.newer("1.0", "1.0")); assertFalse(Updates.newer("1.0", "1.0.0")); assertFalse(Updates.newer("1.0", "1.0.1"))
    }

    @Test fun findsAndDownloads() = served("v1.2", sum) { u ->
        assertNull(u.check("1.2")); assertNull(u.check("1.3"))
        val new = u.check("1.0.1")!!
        assertEquals("1.2", new.version)
        val f = File.createTempFile("update", ".apk")
        var last = 0f
        u.download(new, f) { last = it }
        assertArrayEquals(apk, f.readBytes()); assertEquals(1f, last)
        f.delete(); Unit
    }

    /** The server hangs up after every 90,000 bytes. */
    @Test fun continuesAfterDrops() = served("v1.2", sum, cut = 90_000) { u ->
        val f = File.createTempFile("update", ".apk")
        u.download(u.check("1.0")!!, f, wait = 1) {}
        assertArrayEquals(apk, f.readBytes()); f.delete(); Unit
    }

    @Test fun refusesDamagedDownload() = served("v1.2", "0".repeat(64)) { u ->
        val f = File.createTempFile("update", ".apk")
        assertThrows(IOException::class.java) { u.download(u.check("1.0")!!, f) {} }
        assertFalse(f.exists())
    }

    /** Behind a VPN the API often says no: too many people on the same address. */
    @Test fun findsTheUpdateWhenTheApiRefuses() = served("v1.2", sum, limited = true) { u ->
        assertNull(u.check("1.2"))
        val new = u.check("1.0.2")!!
        assertEquals("1.2", new.version); assertEquals(apk.size.toLong(), new.size)
        val f = File.createTempFile("update", ".apk")
        u.download(new, f) {}
        assertArrayEquals(apk, f.readBytes()); f.delete(); Unit
    }

    @Test fun saysWhatGitHubAnswered() = served("v1.2", sum) { u ->
        val at = u.check("1.0")!!.url.removeSuffix("/apk")
        assertEquals(404, assertThrows(Updates.Refused::class.java) { Updates("$at/none", "$at/none").check("1.0") }.code); Unit
    }

    @Test fun missingReleaseIsAnError() = served("v1.2", sum) { _ ->
        assertThrows(IOException::class.java) { Updates("http://127.0.0.1:1/latest").check("1.0") }; Unit
    }
}

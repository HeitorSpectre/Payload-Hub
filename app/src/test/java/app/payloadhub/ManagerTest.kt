package app.payloadhub

import app.payloadhub.core.*
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread
import org.junit.*
import org.junit.Assert.*

class ManagerTest {
    private class Seen(val method: String, val path: String, val marker: String?, val body: ByteArray)
    private val seen = java.util.Collections.synchronizedList(mutableListOf<Seen>())
    private val answers = mutableMapOf<String, Pair<Int, String>>()
    private lateinit var web: ServerSocket

    @Before fun up() {
        web = ServerSocket(0)
        thread(isDaemon = true) { try { while (true) web.accept().use(::serve) } catch (_: java.io.IOException) {} }
        answers["/get_config"] = 200 to """{"AUTOLOAD_ENABLED":true,"AUTOLOAD_LIST":"local/kstuff,!6500, repo/ftpsrv@e8cce5d1","AUTOLOAD_DELAY":5,"SCAN_USB_PAYLOADS":true,"NEW_THING":3}"""
        answers["/list_payloads"] = 200 to """{"self":{"id":"pldmgr","running_version":"0.6.6"},"items":[{"slot":"repo/ftpsrv@e8cce5d1","kind":"repo","filename":"ftpsrv_v0.23.elf","id":"ftpsrv","name":"ftpsrv","version":"v0.23","source_url":"https://x/p.json","checksum":"aa"},{"slot":"local/kstuff","kind":"local","filename":"kstuff.ELF"}]}"""
    }
    @After fun down() = web.close()

    private fun line(i: InputStream): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
    private fun serve(s: Socket) {
        val i = s.getInputStream().buffered()
        val (method, path) = line(i).split(' ')
        val head = generateSequence { line(i).ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = i.readNBytes(head["content-length"]?.toInt() ?: 0)
        seen += Seen(method, path, head["x-pldmgr-request"], body)
        val (code, text) = answers[URLDecoder.decode(path.substringBefore('?'), "UTF-8")] ?: (200 to "OK")
        val b = text.toByteArray()
        s.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b); flush() }
    }
    private fun client() = ManagerClient("127.0.0.1", web.localPort)

    @Test fun readsTheListAndNeverPretendsToBeThePage() {
        val s = client().state()
        assertEquals(listOf("local/kstuff", "!6500", "repo/ftpsrv@e8cce5d1"), s.list)
        assertEquals(6500L, ManagerClient.delay(s.list[1])); assertNull(ManagerClient.delay(s.list[0]))
        assertTrue(s.enabled); assertEquals(5, s.startDelay); assertEquals("0.6.6", s.version)
        assertEquals(mapOf("SCAN_USB_PAYLOADS" to true), s.options)
        assertEquals(listOf("ftpsrv", "kstuff"), s.slots.map { it.name })
        assertTrue(seen.all { it.method == "GET" && it.marker == null })
    }

    @Test fun savesOnlyWhatChanged() {
        client().setList(listOf("local/kstuff", "!2500", "local/a \"b\""))
        assertEquals("""{"AUTOLOAD_LIST":"local/kstuff,!2500,local/a \"b\""}""", seen[0].body.decodeToString())
        assertEquals("1", seen[0].marker)
        client().set("AUTOLOAD_DELAY" to 12, "AUTOLOAD_ENABLED" to false)
        assertEquals("""{"AUTOLOAD_DELAY":12,"AUTOLOAD_ENABLED":false}""", seen[1].body.decodeToString())
    }

    @Test fun refusesAListTheManagerCouldNotRead() {
        for (l in listOf(listOf("a,b"), listOf("a\nb"), listOf(" "), List(600) { "local/x$it" })) assertThrows(ManagerError::class.java) { client().setList(l) }
        assertTrue(seen.isEmpty())
    }

    @Test fun startsDeletesAndUploads() {
        client().start("repo/ftpsrv@e8"); client().delete("local/a b")
        assertEquals(listOf("/loadpayload:repo/ftpsrv%40e8", "/manage:delete?slot=local%2Fa%20b"), seen.map { it.path })
        assertTrue(seen.all { it.method == "POST" && it.body.isEmpty() })
        val data = ByteArray(200_000) { it.toByte() }; var last = 0L
        client().upload("Ação+1.elf", "keep_both", data.inputStream(), data.size.toLong()) { last = it }
        assertEquals("/manage:upload?filename=A%C3%A7%C3%A3o%2B1.elf&mode=keep_both", seen[2].path); assertArrayEquals(data, seen[2].body); assertEquals(200_000, last)
    }

    @Test fun tellsRefusalsApart() {
        val o = Offer("ftpsrv", "ftpsrv", "v1", "", "", "S", "https://x/p.json")
        answers["/repository_install"] = 400 to """{"ok":false,"conflict":{"slot":"repo/ftpsrv@11","source_name":"Other","version":"v0.9"}}"""
        assertEquals("repo/ftpsrv@11", assertThrows(OtherSource::class.java) { client().install(o) }.slot)
        answers["/repository_install"] = 400 to """{"ok":false,"message":"Checksum mismatch"}"""
        assertEquals("Checksum mismatch", assertThrows(ManagerError::class.java) { client().install(o) }.text)
        answers["/repository_install"] = 200 to """{"ok":true}"""; client().install(o, "repo/ftpsrv@11")
        assertTrue(seen.last().path.endsWith("&mode=replace&replace_slot=repo%2Fftpsrv%4011"))
        answers["/list_payloads"] = 200 to """["/data/a.elf"]"""
        assertThrows(ManagerError::class.java) { client().state() }
    }

    @Test fun secondsAsPeopleTypeThem() {
        assertEquals(6500L, ManagerClient.seconds("6,5")); assertEquals(1L, ManagerClient.seconds("0.001")); assertEquals(3_600_000L, ManagerClient.seconds("3600"))
        for (t in listOf("", "0", "-1", "3600.1", "1.2.3", "a", "0.0001")) assertNull(t, ManagerClient.seconds(t))
    }

    @Test fun comparesVersionsLikeTheManager() {
        assertTrue(ManagerClient.compare("v1.10", "1.9") > 0); assertTrue(ManagerClient.compare("1.0", "1.0-beta") > 0); assertTrue(ManagerClient.compare("1.0.1", "1.0") > 0)
        assertEquals(0, ManagerClient.compare("V2.0", "2.00".replace("00", "0")))
        val s = client().state().slots.first { it.id == "ftpsrv" }
        fun o(v: String, sum: String) = Offer("ftpsrv", "", v, sum, "", "", "")
        assertTrue(ManagerClient.newer(s, o("v0.24", ""))); assertTrue(ManagerClient.newer(s, o("v0.23", "bb"))); assertFalse(ManagerClient.newer(s, o("v0.23", "AA"))); assertFalse(ManagerClient.newer(s, o("v0.22", "bb")))
    }
}

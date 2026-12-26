package app.payloadhub

import app.payloadhub.core.*
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class HubTest {
    private var answer = 200 to "{}"
    private val asked = mutableListOf<Triple<String, String, String?>>()
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    init {
        thread(isDaemon = true) {
            while (true) (try { server.accept() } catch (_: IOException) { return@thread }).use { c ->
                val r = c.getInputStream().bufferedReader()
                val top = generateSequence { r.readLine()?.ifEmpty { null } }.toList()
                fun header(n: String) = top.firstOrNull { it.startsWith("$n:", true) }?.substringAfter(':')?.trim()
                val body = String(CharArray(header("Content-Length")?.toInt() ?: 0).also { b -> var n = 0; while (n < b.size) n += r.read(b, n, b.size - n) })
                asked += Triple(top.first(), body, header("X-Payload-Hub"))
                val b = answer.second.toByteArray()
                c.getOutputStream().apply { write("HTTP/1.1 ${answer.first} X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b); flush() }
            }
        }
    }
    private val hub = HubClient("127.0.0.1", server.localPort)
    @After fun stop() = server.close()

    @Test fun readsWhatTheConsoleSays() {
        answer = 200 to """{"app":"payloadhub","version":1,"busy":true,"pid":7,"installers":["NEXHEN"],"places":[{"path":"/data/homebrew","free":5}]}"""
        assertEquals(listOf("NEXHEN"), hub.status()!!.installers)
        answer = 200 to """{"jobs":[{"id":"3","name":"g","state":"running","stage":"installing","total":10,"done":4,"new":1,"pkgs":[{"title":"A","kind":1,"percent":40,"state":"installing"}]}]}"""
        val j = hub.jobs().single()
        assertTrue(j.active); assertEquals(40, j.pkgs[0].percent)
    }

    @Test fun anotherProgramOnThePortIsNotTheHelper() {
        answer = 200 to "<html>"; assertNull(hub.status())
        answer = 200 to """{"app":"other"}"""; assertNull(hub.status())
    }

    @Test fun ordersCarryTheHeaderAndTheRefusalComesBack() {
        answer = 200 to """{"ok":true,"id":"9"}"""
        assertEquals("9", hub.add(HubOrder("g", listOf(HubSet("/data/a.rar", listOf("/data/a.rar"))), emptyList(), "NEXHEN", "/data/homebrew", true, false, emptyMap(), listOf("se\"nha"))))
        assertEquals("1", asked.last().third); assertTrue(asked.last().second.contains("se\\\"nha"))
        hub.retry("9", false, emptyList()); assertFalse(asked.last().second.contains("installer"))
        answer = 409 to """{"ok":false,"error":"missing:a.rar"}"""
        assertEquals("missing:a.rar", assertThrows(HubRefused::class.java) { hub.cancel("9") }.reason)
        server.close(); assertThrows(IOException::class.java) { hub.jobs() }
    }
}

package app.payloadhub

import app.payloadhub.core.*
import app.payloadhub.transfer.*
import app.payloadhub.transfer.State
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import org.junit.*
import org.junit.Assert.*

class PkgTest {
    private val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
    private lateinit var web: ServerSocket
    private var answer: (String) -> Pair<Int, String>? = { null }
    /** nexHEN takes etaHEN's bare text too, but answers it as a web server, in two pieces. */
    private var webAnswersText = false

    @Before fun up() { web = ServerSocket(0); thread(isDaemon = true) { try { while (true) web.accept().use(::serve) } catch (_: java.io.IOException) {} } }
    @After fun down() = web.close()

    private fun line(i: InputStream): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
    /** Speaks like nexHEN when [answer] knows the request, and like etaHEN when the text starts with a brace. */
    private fun serve(s: Socket) {
        val i = s.getInputStream().buffered()
        i.mark(1); val first = i.read(); if (first < 0) return; i.reset()
        if (first == '{'.code) {
            val b = ByteArray(1024); val n = i.read(b); val text = String(b, 0, n); seen += text
            if (webAnswersText) { val r = answer(text)!!.second; s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${r.length}\r\nConnection: close\r\n\r\n".toByteArray()); flush(); Thread.sleep(150); write(r.toByteArray()); flush() }; return }
            s.getOutputStream().apply { write((answer(text)?.second ?: "").toByteArray()); flush() }; return
        }
        val request = line(i).substringBeforeLast(' ')
        val head = generateSequence { line(i).ifEmpty { null } }.toList()
        val size = head.firstOrNull { it.startsWith("content-length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
        val body = i.readNBytes(size).decodeToString()
        assertTrue(head.none { it.startsWith("origin", true) }) // nexHEN refuses pages that are not its own
        seen += "$request $body".trim()
        val (code, text) = answer(request) ?: return
        val b = text.toByteArray()
        s.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b); flush() }
    }
    private val closed by lazy { ServerSocket(0).use { it.localPort } }
    /** Only one of the ports is open at a time unless the test says so. */
    private fun client(main: Int = web.localPort, manager: Int = closed) = PkgInstaller("127.0.0.1", main, manager, web.localPort)

    @Test fun knowsWhichInstallersAnswer() {
        answer = { if (it == "GET /state") 200 to """{"deleteAfter":false,"items":[]}""" else 404 to "" }
        assertEquals(listOf(Installer.NEXHEN), client().find())
        answer = { null } // etaHEN does not speak HTTP on this port
        assertEquals(listOf(Installer.ETAHEN), client().find())
        answer = { if (it == "GET /ping") 200 to """{"ok":true,"name":"pkg-server","version":"1.0","port":9090}""" else 404 to """{"ok":false,"error":"not_found"}""" }
        assertEquals(listOf(Installer.ONIONHEN, Installer.HYPERHEN), client().find())
        answer = { 404 to "<html>" } // something else lives there
        assertEquals(emptyList<Installer>(), client().find())
        answer = { if (it == "GET /api/queue") 200 to """{"active_id":0,"jobs":[]}""" else 404 to "" }
        assertEquals(listOf(Installer.PKG_MANAGER), client(closed, web.localPort).find())
        answer = { when (it) { "GET /api/queue" -> 200 to """{"active_id":0,"jobs":[]}"""; "GET /state" -> 200 to """{"items":[]}"""; else -> null } }
        assertEquals(listOf(Installer.NEXHEN, Installer.PKG_MANAGER), client(web.localPort, web.localPort).find())
        assertEquals(emptyList<Installer>(), client(closed).find())
    }

    @Test fun nexhen() {
        answer = { when (it) {
            "GET /state" -> 200 to """{"deleteAfter":false,"items":[{"id":7,"label":"a","target":"/user/data/nexHEN/pkgs/a.pkg","state":"installing","sent":0,"size":9,"speed":0,"pct":42.7,"msg":""},{"id":8,"target":"/b.pkg","state":"error","pct":0.0,"msg":"No space"}]}"""
            "POST /api/install" -> 200 to """{"status":"success","message":"Queued","already_queued":false}"""
            else -> 400 to "Expected an absolute .pkg path" } }
        client().install(Installer.NEXHEN, "/data/nexHEN/pkgs/a \"b\".pkg", 9)
        // the PS5 refuses /data with 0x80B2150F; nexHEN itself calls that place /user/data
        assertEquals("""POST /api/install {"target":"/user/data/nexHEN/pkgs/a \"b\".pkg"}""", seen[0])
        client().status(Installer.NEXHEN, "/data/nexHEN/pkgs/a.pkg")!!.let { assertEquals(42, it.percent); assertFalse(it.done) }
        client().status(Installer.NEXHEN, "/b.pkg")!!.let { assertTrue(it.failed); assertEquals("No space", it.message) }
        assertNull(client().status(Installer.NEXHEN, "/c.pkg"))
        assertEquals("Expected an absolute .pkg path", assertThrows(InstallRefused::class.java) { client().cancel(Installer.NEXHEN, "/data/nexHEN/pkgs/a.pkg") }.text)
        seen.clear(); client().cancel(Installer.NEXHEN, "/b.pkg") // already over
        assertEquals(listOf("GET /state"), seen.toList())
    }

    @Test fun pkgManager() {
        val m = client(closed, web.localPort); val by = Installer.PKG_MANAGER
        fun job(id: Int, state: String, error: String = "") = """{"id":$id,"order":$id,"state":"$state","path":"/data/PayloadHub/pkgs/a.pkg","error":"$error","progress":37.5,"is_direct_storage":false}"""
        var jobs = listOf(job(9, "installing"), job(4, "failed", "old")) // slots are reused, so the order means nothing
        answer = { if (it == "GET /api/queue") 200 to """{"active_id":9,"jobs":[${jobs.joinToString()}]}""" else 200 to """{"success":true,"message":"Installation queued"}""" }
        m.install(by, "/data/PayloadHub/pkgs/a.pkg", 9)
        assertEquals("""POST /api/install {"path":"/data/PayloadHub/pkgs/a.pkg"}""", seen[0])
        m.status(by, "/data/PayloadHub/pkgs/a.pkg")!!.let { assertEquals("installing" to 37, it.state to it.percent) }
        assertTrue(m.cancel(by, "/data/PayloadHub/pkgs/a.pkg"))
        assertEquals("""POST /api/queue/cancel {"id":9}""", seen.last())
        fun state(s: String) = run { jobs = listOf(job(9, s, "Base is not installed")); m.status(by, "/data/PayloadHub/pkgs/a.pkg")!! }
        jobs = listOf(job(9, "submitted")); assertFalse(m.cancel(by, "/data/PayloadHub/pkgs/a.pkg")); assertFalse(m.cancel(by, "/other.pkg")); assertFalse(m.cancel(Installer.ETAHEN, "/a.pkg"))
        assertTrue(state("completed").done); assertTrue(state("submitted").handed); assertTrue(state("blocked").failed); assertEquals("waiting", state("preparing").state)
        // it says no with a 200
        answer = { 200 to """{"success":false,"error":"Package file not found or cannot be opened"}""" }
        assertEquals("Package file not found or cannot be opened", assertThrows(InstallRefused::class.java) { m.install(by, "/x.pkg", 9) }.text)
        answer = { 400 to """{"success":false,"error":"Insufficient storage space to install package"}""" }
        assertEquals("Insufficient storage space to install package", assertThrows(InstallRefused::class.java) { m.install(by, "/x.pkg", 9) }.text)
    }

    @Test fun onionhenAndHyperhen() {
        val by = Installer.HYPERHEN
        fun frames(vararg f: Pair<String, String>) = 200 to f.joinToString("") { (phase, id) -> "data: {\"ok\":true,\"phase\":\"$phase\",\"error\":\"0x80990015\",\"cid\":\"$id\"}\n\n" }
        answer = { 200 to """{"ok":true,"installed":false,"content_id":"UP1","phase":"accepted"}""" }
        assertEquals("UP1", client().install(by, "/data/HyperHEN/pkgs/a.pkg", 77))
        assertEquals("POST /install?name=a.pkg&offset=77&total=77&finalize=1", seen[0])
        answer = { frames("complete" to "OTHER", "installing" to "UP1", "complete" to "UP1") }
        var seenFrames = 0
        assertTrue(client().follow("UP1") { seenFrames++ }); assertEquals(3, seenFrames)
        answer = { frames("installing" to "UP1", "error" to "UP1") }
        assertEquals("0x80990015", assertThrows(InstallRefused::class.java) { client().follow("UP1") {} }.text)
        answer = { frames("installing" to "UP1") } // the console went away or finished long ago
        assertFalse(client().follow("UP1") {})
        assertFalse(PkgInstaller("127.0.0.1", statusPort = closed).follow("UP1") {})
        answer = { 400 to """{"ok":false,"error":"size_gap","expected":77,"got":0}""" }
        assertEquals("size_gap", assertThrows(InstallRefused::class.java) { client().install(by, "/data/HyperHEN/pkgs/a.pkg", 77) }.text)
        assertTrue(by.takes("/data/HyperHEN/pkgs/a.pkg")); assertFalse(by.takes("/data/a.pkg")); assertTrue(Installer.PKG_MANAGER.takes("/data/a.pkg"))
    }

    /** Seen on a real PS5: behind a VPN the web request failed, nexHEN was taken for etaHEN and its "yes" was shown as an error. */
    @Test fun nexhenIsNeverTakenForEtahen() {
        answer = { if (it == "GET /state") 200 to """{"items":[]}""" else 404 to "" }
        val blocked = PkgInstaller("127.0.0.1", web.localPort, closed) { throw java.io.IOException("Operation not permitted") }
        assertEquals(emptyList<Installer>(), blocked.find())
        webAnswersText = true
        answer = { 200 to """{ "res" : "0" }""" }
        client().install(Installer.ETAHEN, "/data/etaHEN/pkgs/a.pkg", 9)
        answer = { 200 to """{ "res" : "1" }""" }
        assertEquals("0x00000001", assertThrows(InstallRefused::class.java) { client().install(Installer.ETAHEN, "/x.pkg", 9) }.text)
    }

    @Test fun etahen() {
        answer = { 200 to """{"res":"0"}""" }
        client().install(Installer.ETAHEN, "/data/etaHEN/pkgs/a.pkg", 9)
        assertEquals("""{"url":"/user/data/etaHEN/pkgs/a.pkg"}""", seen[0])
        answer = { 200 to """{"res":"-2137849854"}""" }
        assertEquals("0x80930002", assertThrows(InstallRefused::class.java) { client().install(Installer.ETAHEN, "/x.pkg", 9) }.text)
    }

    private fun sfo(vararg v: Pair<String, String>): ByteArray {
        val keys = v.joinToString("") { it.first + "\u0000" }.toByteArray(); val data = v.map { (it.second + "\u0000").toByteArray() }
        val b = ByteBuffer.allocate(20 + v.size * 16 + keys.size + data.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46535000).putInt(0x101).putInt(20 + v.size * 16).putInt(20 + v.size * 16 + keys.size).putInt(v.size)
        var k = 0; var d = 0
        v.forEachIndexed { i, (key, _) -> b.putShort(k.toShort()).putShort(0x204).putInt(data[i].size).putInt(data[i].size).putInt(d); k += key.length + 1; d += data[i].size }
        b.put(keys); data.forEach(b::put)
        return b.array()
    }
    private fun cnt(id: String, entry: Int, content: ByteArray): ByteArray {
        val b = ByteBuffer.allocate(0x300 + content.size)
        b.putInt(0, 0x7F434E54).putInt(0x10, 1).putInt(0x18, 0x200)
        b.position(0x40); b.put(id.toByteArray())
        b.putInt(0x200, entry).putInt(0x210, 0x300).putInt(0x214, content.size)
        b.position(0x300); b.put(content)
        return b.array()
    }
    private fun read(f: ByteArray) = Pkg.read("pt-BR") { at, n -> if (at >= f.size) ByteArray(0) else f.copyOfRange(at.toInt(), minOf(f.size, at.toInt() + n)) }

    @Test fun readsPackages() {
        val id = "UP2026-CUSA09457_00-TIATESTE00000001"
        assertEquals(PkgInfo("PS4", id, "My Game", "1.02", PkgKind.PATCH), read(cnt(id, 0x1000, sfo("APP_VER" to "01.02", "CATEGORY" to "gp", "TITLE" to "My Game"))))
        val ps5 = ByteBuffer.allocate(0x1000).order(ByteOrder.BIG_ENDIAN).putInt(0, 0x7F464948).order(ByteOrder.LITTLE_ENDIAN).putLong(0x58, 0x1000).array() +
            cnt("UP0006-PPSA29802_00-PVZRELOADEDGAME0", 0x2000, """{"localizedParameters":{"defaultLanguage":"en-US","en-US":{"titleName":"Plants"}}}""".toByteArray())
        assertEquals("PS5" to "Plants", read(ps5)!!.let { it.console to it.title })
        // damaged inside: still sent, because only the console decides
        assertEquals(PkgInfo("PS4", null, null, null, null), read(ByteBuffer.allocate(0x200).putInt(0x7F434E54).array()))
        assertNull(read(ByteArray(0x200))); assertNull(read(ByteArray(3)))
    }

    @Test fun namesEveryInstallerAccepts() {
        assertEquals("Jogo _ a__o (1).pkg", Pkg.safeName("Jogo \" ação (1).PKG"))
        assertEquals("package.pkg", Pkg.safeName(".pkg"))
        assertEquals("Jogo__1_v1_0.pkg", Pkg.strictName("Jogo (1)v1...0.pkg", emptySet()))
        assertEquals("a-2.pkg", Pkg.strictName("a.pkg", setOf("a.pkg")))
        assertTrue(Pkg.strictName("x".repeat(300), setOf("x".repeat(80) + ".pkg")).length <= 96)
    }

    @Test fun theGameGoesBeforeItsUpdate() {
        fun t(id: Long, s: State, install: Boolean = true, batch: Long = 1) = Transfer(id, "c", Kind.UPLOAD, "n", "s", "d", 1, state = s, install = install, batch = batch)
        assertNull(Queue.next(listOf(t(1, State.RUNNING), t(2, State.QUEUED))))
        assertEquals(2L, Queue.next(listOf(t(1, State.DONE), t(2, State.QUEUED)))!!.id)
        assertEquals(3L, Queue.next(listOf(t(1, State.RUNNING), t(2, State.QUEUED), t(3, State.QUEUED, install = false)))!!.id)
        assertEquals(2L, Queue.next(listOf(t(1, State.RUNNING, batch = 9), t(2, State.QUEUED)))!!.id)
    }

    @Test fun anUpdateWaitsForAGameThatFailed() {
        fun t(id: Long, s: State, game: String = "CUSA00001", base: Boolean = false, batch: Long = 1) = Transfer(id, "c", Kind.UPLOAD, "n", "s", "d", 1, state = s, install = true, batch = batch, game = game, base = base)
        val game = t(1, State.FAILED, base = true)
        val held = Queue.hold(listOf(game, t(2, State.QUEUED), t(3, State.QUEUED, "CUSA00002"), t(4, State.QUEUED, batch = 9), t(5, State.QUEUED, ""), t(6, State.DONE)), game)
        assertEquals(listOf(State.FAILED, State.FAILED, State.QUEUED, State.QUEUED, State.QUEUED, State.DONE), held.map { it.state }); assertEquals(Fail.GAME, held[1].error)
        assertEquals("an update that failed holds nothing", State.QUEUED, Queue.hold(listOf(t(2, State.QUEUED)), t(1, State.FAILED))[0].state)
        val done = game.copy(state = State.DONE)
        assertEquals(State.QUEUED, Queue.release(held, done)[1].state)
        assertEquals("another error stays", State.FAILED, Queue.release(listOf(t(2, State.FAILED).copy(error = "x")), done)[0].state)
    }
}

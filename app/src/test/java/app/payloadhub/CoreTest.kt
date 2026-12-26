package app.payloadhub

import app.payloadhub.core.*
import app.payloadhub.transfer.*
import java.io.*
import java.net.ServerSocket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class CoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var ftp: FakeFtp
    private lateinit var phone: File
    private val bytes = ByteArray(700_000) { (it * 31 + it / 251).toByte() }

    private val local = object : LocalFiles {
        override fun size(uri: String) = File(uri).length()
        override fun open(uri: String, offset: Long) = File(uri).inputStream().apply { skipNBytes(offset) }
        override fun written(uri: String) = File(uri).length()
        override fun append(uri: String, offset: Long): OutputStream {
            val f = RandomAccessFile(uri, "rw"); f.setLength(offset); f.seek(offset)
            return object : OutputStream() {
                override fun write(b: Int) = f.write(b)
                override fun write(b: ByteArray, o: Int, l: Int) = f.write(b, o, l)
                override fun close() = f.close()
            }
        }
    }

    @Before fun up() { ftp = FakeFtp(tmp.newFolder("ps5")); phone = tmp.newFolder("phone") }
    @After fun down() = ftp.close()

    private fun client(timeout: Int = 3_000) = FtpClient("127.0.0.1", ftp.port, timeoutMs = timeout).connect()
    private fun runner() = TransferRunner({ client() }, local)
    private fun t(kind: Kind, src: String, dst: String, size: Long = bytes.size.toLong()) = Transfer(1, "c", kind, "x", src, dst, size)

    /** Same loop as the app: keep the progress and try again. */
    private fun retry(start: Transfer): Pair<Transfer, List<Long>> {
        var t = start; val starts = mutableListOf<Long>()
        repeat(4) {
            var first = true
            try {
                runner().run(t) { n -> if (first) { starts += n; first = false }; t = t.copy(done = n) }
                return t to starts
            } catch (e: FtpError) { throw e } catch (_: IOException) {}
        }
        throw AssertionError("never finished")
    }

    @Test fun listsNamesWithSpacesAndAccents() {
        File(ftp.root, "Pasta é ção").mkdir(); File(ftp.root, " a; b.bin").writeBytes(ByteArray(5))
        val l = client().list("/").sortedBy { it.name }
        assertEquals(listOf(" a; b.bin", "Pasta é ção"), l.map { it.name })
        assertEquals(listOf(false, true), l.map { it.isDir })
        assertEquals(1798166220000, l[0].modified)
    }

    @Test fun connectionSurvivesAnErrorReply() {
        val c = client()
        assertThrows(FtpError::class.java) { c.list("/nada") }
        assertNull(c.size("/nada")); assertEquals(0, c.list("/").size); assertFalse(c.broken)
    }

    @Test fun rejectsLineBreaksInNames() { assertThrows(FtpError::class.java) { client().delete("/a\r\nDELE /b") }; assertFalse(ftp.commands.any { it == "DELE /b" }) }

    @Test fun parsesListWhenThereIsNoMlsd() {
        assertEquals(Entry("a b.pkg", false, 5_368_709_120, 0), FtpClient.parseList("-rwxrwxrwx 1 0 0 5368709120 Dec 25 02:37 a b.pkg"))
        assertEquals("lnk", FtpClient.parseList("lrwxrwxrwx 1 0 0 4 Dec 25  2025 lnk -> /data")!!.name)
    }

    @Test fun uploadContinuesAfterACut() {
        val f = File(phone, "a").apply { writeBytes(bytes) }; ftp.cutAfter = 300_000
        val (_, starts) = retry(t(Kind.UPLOAD, f.path, "/a.bin"))
        assertArrayEquals(bytes, File(ftp.root, "a.bin").readBytes())
        assertTrue("started again from $starts", starts.size == 2 && starts[1] > 100_000)
        assertEquals(listOf("a.bin"), ftp.root.list()!!.toList())
    }

    @Test fun downloadContinuesAfterACut() {
        File(ftp.root, "a.bin").writeBytes(bytes); val f = File(phone, "a"); ftp.cutAfter = 300_000
        val (_, starts) = retry(t(Kind.DOWNLOAD, "/a.bin", "").copy(localUri = f.path))
        assertArrayEquals(bytes, f.readBytes()); assertTrue("$starts", starts.size == 2 && starts[1] > 100_000)
    }

    @Test fun copyInsideTheConsoleContinuesAndCutRemovesTheOriginal() {
        File(ftp.root, "a.bin").writeBytes(bytes); ftp.cutAfter = 300_000
        retry(t(Kind.COPY, "/a.bin", "/b.bin").copy(deleteSource = true))
        assertArrayEquals(bytes, File(ftp.root, "b.bin").readBytes()); assertFalse(File(ftp.root, "a.bin").exists())
    }

    @Test fun cutKeepsTheOriginalWhenTheCopyFails() {
        File(ftp.root, "a.bin").writeBytes(bytes); ftp.cutAfter = 100_000
        assertThrows(IOException::class.java) { runner().run(t(Kind.COPY, "/a.bin", "/b.bin").copy(deleteSource = true)) {} }
        assertTrue(File(ftp.root, "a.bin").exists()); assertFalse(File(ftp.root, "b.bin").exists())
    }

    @Test fun leftoverFromAnotherTransferIsNotContinued() {
        File(ftp.root, "a.bin.payloadhub-part").writeBytes(ByteArray(400_000))
        val f = File(phone, "a").apply { writeBytes(bytes) }
        runner().run(t(Kind.UPLOAD, f.path, "/a.bin")) {}
        assertArrayEquals(bytes, File(ftp.root, "a.bin").readBytes())
    }

    @Test fun existingFileStaysUntilTheNewOneIsWhole() {
        File(ftp.root, "a.bin").writeText("old"); val f = File(phone, "a").apply { writeBytes(bytes) }; ftp.cutAfter = 100_000
        assertThrows(IOException::class.java) { runner().run(t(Kind.UPLOAD, f.path, "/a.bin")) {} }
        assertEquals("old", File(ftp.root, "a.bin").readText())
    }

    @Test fun emptyFileAndChangedSource() {
        val f = File(phone, "e").apply { createNewFile() }
        runner().run(t(Kind.UPLOAD, f.path, "/e", 0)) {}; assertEquals(0, File(ftp.root, "e").length()); assertTrue(File(ftp.root, "e").exists())
        File(ftp.root, "a.bin").writeBytes(bytes)
        assertThrows(SourceChanged::class.java) { runner().run(t(Kind.DOWNLOAD, "/a.bin", "", 10).copy(localUri = File(phone, "z").path)) {} }
    }

    @Test fun aFileThatGrowsWhileItIsSentIsNotAccepted() {
        val f = File(phone, "g").apply { writeBytes(bytes) }; var grown = false
        assertThrows(SourceChanged::class.java) { runner().run(t(Kind.UPLOAD, f.path, "/g.bin")) { if (!grown) { grown = true; f.appendBytes(ByteArray(9)) } } }
        assertFalse(File(ftp.root, "g.bin").exists())
        // with its new size it goes on from where it was
        val starts = mutableListOf<Long>()
        runner().run(t(Kind.UPLOAD, f.path, "/g.bin", f.length()).copy(done = bytes.size.toLong())) { starts += it }
        assertArrayEquals(f.readBytes(), File(ftp.root, "g.bin").readBytes()); assertTrue("${starts[0]}", starts[0] > bytes.size - 100_000)
    }

    @Test fun aConnectionInUseDoesNotOutliveItsConsole() = kotlinx.coroutines.runBlocking {
        val other = FakeFtp(tmp.newFolder("other")); File(other.root, "b").writeText("b"); File(ftp.root, "a").writeText("a")
        try {
            var port = ftp.port
            val pool = FtpPool(1) { FtpClient("127.0.0.1", port).connect() }
            // the owner picks another console while the first one is still being read
            pool.use { port = other.port; pool.clear() }
            assertEquals(listOf("b"), pool.use { c -> c.list("/").map { it.name } })
        } finally { other.close() }
    }

    @Test fun frozenConnectionEndsInATimeout() {
        File(ftp.root, "a.bin").writeBytes(bytes); ftp.freezeAfter = 100_000
        val c = client(700)
        assertThrows(SocketTimeoutException::class.java) { c.read("/a.bin").use { it.readBytes() } }
        assertTrue(c.broken)
    }

    @Test fun payloadArrivesWholeAndOutputComesBack() {
        ServerSocket(0).use { s ->
            var got = ByteArray(0)
            thread { s.accept().use { got = it.getInputStream().readBytes(); it.getOutputStream().write("Olá\r\n\u0000".toByteArray()) } }
            val out = StringBuilder(); var sent = false
            PayloadSender("127.0.0.1", s.localPort).send(bytes.inputStream(), bytes.size.toLong(), {}, { sent = true }) { out.append(it) }
            assertArrayEquals(bytes, got); assertTrue(sent); assertEquals("Olá\n", out.toString())
        }
        assertTrue(PayloadSender.isElf(byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2))); assertFalse(PayloadSender.isElf(ByteArray(2)))
        assertTrue(PayloadSender.refused("[elfldr.elf] Unknown payload format\n"))
    }

    @Test fun addressTyping() {
        assertEquals("192.168.1.11", Address.clean("192,168,1,11")); assertEquals("192.168.1.11", Address.clean(" 192..168.1.11.5"))
        assertEquals("192.168.", Address.clean("192.168."))
        assertTrue(Address.valid("192.168.1.11")); for (x in listOf("192.168.1", "192.168.1.", "256.1.1.1", "0.0.0.0", "")) assertFalse(x, Address.valid(x))
        assertNull(Address.port("70000")); assertEquals(9021, Address.port("9021"))
    }

    @Test fun pathsAndQueueOrder() {
        assertEquals("a (2).bin", Paths.free("a.bin", setOf("a.bin", "a (1).bin"))); assertEquals(".x (1)", Paths.free(".x", setOf(".x")))
        assertEquals("/", Paths.parent("/data")); assertEquals("/data/x", Paths.join("/data", "x")); assertEquals("/x", Paths.join("/", "x"))
        assertTrue(Paths.inside("/data/a/b", "/data/a")); assertFalse(Paths.inside("/data/ab", "/data/a"))
        assertFalse(Paths.isSafe("/system/x")); assertTrue(Paths.isSafe("/data/x")); assertFalse(Paths.validName("a/b"))
        val q = listOf(t(Kind.UPLOAD, "", "").copy(id = 1), t(Kind.UPLOAD, "", "").copy(id = 2, priority = Priority.HIGH), t(Kind.UPLOAD, "", "").copy(id = 0, state = State.PAUSED))
        assertEquals(2L, Queue.next(q)!!.id)
    }

    @Test fun listsTheRightFolderOnEveryServer() {
        java.io.File(ftp.root, "data/one").mkdirs(); java.io.File(ftp.root, "data/one/a.bin").writeText("a"); java.io.File(ftp.root, "data/two").mkdirs(); java.io.File(ftp.root, "data/two/b.bin").writeText("b")
        for ((deaf, noCwd) in listOf(false to false, true to false, false to true)) {
            ftp.deaf = deaf; ftp.noCwd = noCwd
            app.payloadhub.core.FtpClient("127.0.0.1", ftp.port).connect().use { c ->
                assertEquals("$deaf $noCwd", listOf("a.bin"), c.list("/data/one").map { it.name })
                assertEquals("$deaf $noCwd", listOf("b.bin"), c.list("/data/two").map { it.name })
                assertEquals("$deaf $noCwd", listOf("one", "two"), c.list("/data").map { it.name }.sorted())
                assertEquals(1L, c.size("/data/one/a.bin"))
                val e = runCatching { c.list("/data/none") }.exceptionOrNull()
                assertTrue("$deaf $noCwd $e", e is app.payloadhub.core.FtpError && e.missing)
            }
        }
    }
}

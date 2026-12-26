package app.payloadhub.core

import java.io.Closeable
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.net.SocketFactory

/** The server answered and said no. Trying again will not help. */
class FtpError(val code: Int, val text: String) : IOException("$code $text") {
    val crossDevice get() = text.contains("Cross-device", true)
    val missing get() = text.contains("No such file", true)
    val exists get() = text.contains("File exists", true)
    val noSpace get() = text.contains("No space", true)
}

data class Entry(val name: String, val isDir: Boolean, val size: Long, val modified: Long)

/**
 * A small FTP client for the servers that run on a jailbroken PS5. One instance is one control
 * connection and must be used by one thread at a time; [close] may be called from any thread to
 * break a transfer that is stuck.
 */
class FtpClient(
    private val host: String,
    private val port: Int,
    private val sockets: SocketFactory = SocketFactory.getDefault(),
    private val timeoutMs: Int = 20_000,
) : Closeable {
    private val control: Socket = sockets.createSocket()
    private lateinit var input: InputStream
    private lateinit var output: OutputStream
    @Volatile private var data: Socket? = null
    @Volatile var broken = false
        private set
    private var useList = false
    private var noCwd = false

    fun connect(connectTimeoutMs: Int = 9_000): FtpClient = apply {
        guard {
            control.connect(InetSocketAddress(host, port), connectTimeoutMs)
            control.soTimeout = timeoutMs
            control.tcpNoDelay = true
            input = control.getInputStream().buffered()
            output = control.getOutputStream()
            expect(reply(), 200..299)
            val user = send("USER anonymous")
            if (user.code == 331) expect(send("PASS payloadhub"), 200..299) else expect(user, 200..299)
            expect(send("TYPE I"), 200..299)
        }
    }

    fun noop() { expect(send("NOOP"), 200..299) }

    fun list(path: String): List<Entry> {
        // some versions of ftpsrv ignore the path and always list the current folder, so go there first
        val at = if (noCwd) " $path" else try { expect(send("CWD $path"), 200..299); "" } catch (e: FtpError) {
            if (e.code !in 500..504) throw e
            noCwd = true
            " $path"
        }
        val lines = if (useList) null else try {
            readLines("MLSD$at")
        } catch (e: FtpError) {
            if (e.code !in 500..504) throw e
            useList = true
            null
        }
        return (lines?.mapNotNull(::parseMlsd) ?: readLines("LIST$at").mapNotNull(::parseList))
            .filter { it.name != "." && it.name != ".." }
    }

    /** Size of a file, or null when it does not exist. */
    fun size(path: String): Long? = try {
        expect(send("SIZE $path"), 200..299).text.trim().toLongOrNull()
    } catch (e: FtpError) {
        if (e.missing) null else throw e
    }

    /** The stream ends at the end of the file; closing it early breaks this connection. */
    fun read(path: String, offset: Long = 0): InputStream {
        val s = transfer("RETR $path", offset)
        return object : FilterInputStream(s.getInputStream()) {
            private var ended = false
            override fun read(): Int = guard { `in`.read() }.also { if (it < 0) ended = true }
            override fun read(b: ByteArray, off: Int, len: Int): Int = guard { `in`.read(b, off, len) }.also { if (it < 0) ended = true }
            override fun close() {
                closeData()
                if (ended) expect(reply(), 200..299) else this@FtpClient.close()
            }
        }
    }

    /** Closing the stream waits for the server to confirm that it wrote everything. */
    fun write(path: String, offset: Long = 0): OutputStream {
        val s = transfer("STOR $path", offset)
        return object : FilterOutputStream(s.getOutputStream()) {
            private var closed = false
            override fun write(b: ByteArray, off: Int, len: Int) = guard { out.write(b, off, len) }
            override fun close() {
                if (closed) return
                closed = true
                guard { s.shutdownOutput() }
                closeData()
                expect(reply(), 200..299)
            }
        }
    }

    fun rename(from: String, to: String) {
        expect(send("RNFR $from"), 300..399)
        expect(send("RNTO $to"), 200..299)
    }

    fun mkdir(path: String) { expect(send("MKD $path"), 200..299) }
    fun delete(path: String) { expect(send("DELE $path"), 200..299) }
    fun rmdir(path: String) { expect(send("RMD $path"), 200..299) }

    override fun close() {
        broken = true
        closeData()
        runCatching { control.close() }
    }

    private fun closeData() { runCatching { data?.close() }; data = null }

    private fun readLines(command: String): List<String> {
        val s = transfer(command, 0)
        val text = guard { s.getInputStream().readBytes() }.toString(Charsets.UTF_8)
        closeData()
        expect(reply(), 200..299)
        return text.split('\n').map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
    }

    private fun transfer(command: String, offset: Long): Socket {
        val s = passive()
        try {
            if (offset > 0) expect(send("REST $offset"), 300..399)
            expect(send(command), 100..199)
        } catch (e: IOException) {
            closeData()
            throw e
        }
        return s
    }

    private fun passive(): Socket {
        var r = send("EPSV")
        val dataPort = if (r.code == 229) {
            r.text.substringAfter("(|||").substringBefore('|').toIntOrNull()
        } else {
            r = expect(send("PASV"), 227..227)
            // the address inside the reply is ignored: it is wrong on some servers
            Regex("""\d+,\d+,\d+,\d+,(\d+),(\d+)""").find(r.text)?.destructured?.let { (a, b) -> a.toInt() * 256 + b.toInt() }
        } ?: throw FtpError(r.code, r.text)
        return guard {
            sockets.createSocket().also {
                data = it
                it.soTimeout = timeoutMs
                it.connect(InetSocketAddress(host, dataPort), 8_000)
            }
        }
    }

    private class Reply(val code: Int, val text: String)

    private fun expect(r: Reply, ok: IntRange): Reply = if (r.code in ok) r else throw FtpError(r.code, r.text)

    private fun send(command: String): Reply {
        if (command.any { it == '\r' || it == '\n' }) throw FtpError(553, "Invalid name")
        return guard {
            output.write((command + "\r\n").toByteArray(Charsets.UTF_8))
            output.flush()
            reply()
        }
    }

    private fun reply(): Reply = guard {
        var line = line()
        val code = line.take(3).toIntOrNull() ?: throw IOException("Not an FTP server: ${line.take(60)}")
        if (line.getOrNull(3) == '-') {
            while (true) {
                line = line()
                if (line.startsWith("$code ")) break
            }
        }
        Reply(code, line.drop(4))
    }

    private fun line(): String {
        val b = java.io.ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) throw IOException("Connection closed")
            if (c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > 16_384) throw IOException("Not an FTP server")
        }
        return b.toString("UTF-8")
    }

    /** After a network failure the state of the conversation is unknown, so the connection is dropped. */
    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: FtpError) {
        throw e
    } catch (e: IOException) {
        close()
        throw e
    } catch (e: RuntimeException) {
        close()
        throw IOException(e)
    }

    companion object {
        fun parseMlsd(line: String): Entry? {
            val cut = line.indexOf("; ")
            if (cut < 0) return null
            val facts = line.substring(0, cut).split(';').associate { it.substringBefore('=').lowercase() to it.substringAfter('=') }
            val type = facts["type"]?.lowercase().orEmpty()
            val time = facts["modify"]?.take(14)?.takeIf { it.length == 14 && it.all(Char::isDigit) }?.let {
                runCatching {
                    LocalDateTime.of(it.substring(0, 4).toInt(), it.substring(4, 6).toInt(), it.substring(6, 8).toInt(),
                        it.substring(8, 10).toInt(), it.substring(10, 12).toInt(), it.substring(12, 14).toInt())
                        .toInstant(ZoneOffset.UTC).toEpochMilli()
                }.getOrNull()
            } ?: 0L
            return Entry(line.substring(cut + 2), type.endsWith("dir"), facts["size"]?.toLongOrNull() ?: 0, time)
        }

        private val LIST = Regex("""^([-dlcbps])\S*\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\w{3}\s+\d+\s+[\d:]+)\s(.+)$""")

        /** LIST has no year for recent files, so the date is left out instead of guessed. */
        fun parseList(line: String): Entry? = LIST.find(line)?.destructured?.let { (type, size, _, name) ->
            Entry(if (type == "l") name.substringBefore(" -> ") else name, type == "d", size.toLong(), 0)
        }
    }
}

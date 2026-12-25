package app.payloadhub.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/** Sends one payload to the ELF loader and reads what it prints. [close] stops listening. */
class PayloadSender(private val host: String, private val port: Int, private val sockets: SocketFactory = SocketFactory.getDefault()) : Closeable {
    private var socket: Socket? = null
    @Volatile private var closed = false

    fun send(data: InputStream, size: Long, progress: (Long) -> Unit, sent: () -> Unit, output: (String) -> Unit) {
        val s = sockets.createSocket()
        synchronized(this) { if (closed) throw IOException("Cancelled"); socket = s }
        s.use {
            s.connect(InetSocketAddress(host, port), 5_000)
            val out = s.getOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = data.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
                progress(total)
            }
            if (total != size) throw IOException("Incomplete payload")
            out.flush()
            s.shutdownOutput()
            sent()
            // a payload that stays running keeps this open for as long as it lives
            s.soTimeout = 1_000
            val input = s.getInputStream()
            while (!closed) {
                val n = try { input.read(buf) } catch (_: SocketTimeoutException) { continue } catch (_: IOException) { break }
                if (n < 0) break
                output(String(buf, 0, n, Charsets.UTF_8).replace("\u0000", "").replace("\r", ""))
            }
        }
    }

    override fun close() {
        synchronized(this) { closed = true; runCatching { socket?.close() } }
    }

    companion object {
        private val ELF = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte())
        fun isElf(head: ByteArray) = head.size >= 4 && head.copyOf(4).contentEquals(ELF)

        /** The loader reports its own refusals as text, for example "[elfldr.elf] Unknown payload format". */
        fun refused(output: String) = output.contains("[elfldr.elf]") && output.contains("Unknown payload format")
    }
}

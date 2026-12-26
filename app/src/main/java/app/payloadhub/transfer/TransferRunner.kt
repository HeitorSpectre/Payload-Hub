package app.payloadhub.transfer

import app.payloadhub.core.FtpClient
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Files on the phone, kept behind an interface so the transfer rules can be tested without Android. */
interface LocalFiles {
    /** The real size now, or null when it cannot be known. What Android lists can be older than the file. */
    fun size(uri: String): Long?
    fun open(uri: String, offset: Long): InputStream
    /** Bytes already written to the file of an unfinished download. */
    fun written(uri: String): Long
    fun append(uri: String, offset: Long): OutputStream
}

class SourceChanged : IOException("The file changed size during the transfer")

/**
 * Runs one attempt of a transfer. Calling it again continues from what the other side already has.
 * Files on the console are written as "name.payloadhub-part" and only take their real name when the size matches.
 */
class TransferRunner(private val connect: () -> FtpClient, private val local: LocalFiles) : Closeable {
    private val clients = mutableListOf<FtpClient>()
    @Volatile private var closed = false

    private fun client(): FtpClient {
        val c = connect()
        synchronized(clients) { if (closed) { c.close(); throw IOException("Stopped") }; clients += c }
        return c
    }

    override fun close() = synchronized(clients) { closed = true; clients.forEach { it.close() } }

    fun run(t: Transfer, progress: (Long) -> Unit) {
        try {
            when (t.kind) {
                Kind.UPLOAD -> toConsole(t, progress, { local.size(t.src) ?: t.size }, { local.open(t.src, it) })
                Kind.COPY -> {
                    val source = client()
                    toConsole(t, progress, { source.size(t.src) ?: throw IOException("No such file") }, { source.read(t.src, it) })
                    if (t.deleteSource) source.delete(t.src)
                }
                Kind.DOWNLOAD -> toPhone(t, progress)
                Kind.INSTALL -> {} // nothing to move: the file is already there
            }
        } finally {
            close()
        }
    }

    private fun toConsole(t: Transfer, progress: (Long) -> Unit, size: () -> Long, open: (Long) -> InputStream) {
        val c = client()
        val part = t.dst + PART
        if (size() != t.size) throw SourceChanged()
        // only trust a partial file that this same transfer started
        val have = if (t.done > 0) c.size(part) ?: 0 else 0
        // step back a little: the last block may not have reached the disk
        val from = if (have > t.size) 0 else (have - BACK).coerceAtLeast(0)
        progress(from)
        val input = open(from)
        val out = c.write(part, from)
        val sent = pump(input, out, from, progress)
        out.close()
        input.close()
        if (sent != t.size || size() != t.size) throw SourceChanged()
        val stored = c.size(part)
        if (stored != t.size) throw IOException("Size check failed: $stored of ${t.size}")
        c.rename(part, t.dst)
    }

    private fun toPhone(t: Transfer, progress: (Long) -> Unit) {
        val c = client()
        if ((c.size(t.src) ?: throw IOException("No such file")) != t.size) throw SourceChanged()
        val uri = requireNotNull(t.localUri)
        val have = local.written(uri)
        val from = if (have > t.size) 0 else (have - BACK).coerceAtLeast(0)
        progress(from)
        val input = c.read(t.src, from)
        val got = local.append(uri, from).use { pump(input, it, from, progress) }
        input.close()
        if (got != t.size || local.written(uri) != t.size) throw IOException("Size check failed: $got of ${t.size}")
    }

    private fun pump(input: InputStream, out: OutputStream, from: Long, progress: (Long) -> Unit): Long {
        val buf = ByteArray(256 * 1024)
        var total = from
        while (!closed) {
            val n = input.read(buf)
            if (n < 0) return total
            out.write(buf, 0, n)
            total += n
            progress(total)
        }
        throw IOException("Stopped")
    }

    companion object {
        const val PART = ".payloadhub-part"
        private const val BACK = 64 * 1024L
    }
}

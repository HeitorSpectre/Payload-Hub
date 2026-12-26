package app.payloadhub

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Behaves like ftpsrv on the console, and can cut or freeze the data connection after some bytes. */
class FakeFtp(val root: File) : AutoCloseable {
    private val server = ServerSocket(0)
    val port get() = server.localPort
    /** Like ftpsrv 0.23: listing ignores the path. */
    @Volatile var deaf = false
    @Volatile var noCwd = false
    @Volatile var cutAfter = -1L
    @Volatile var freezeAfter = -1L
    val commands = java.util.Collections.synchronizedList(mutableListOf<String>())

    init { thread(isDaemon = true) { while (true) { val s = try { server.accept() } catch (_: IOException) { break }; thread(isDaemon = true) { runCatching { serve(s) } } } } }

    private fun f(p: String) = File(root, p)

    private fun serve(s: Socket) = s.use {
        val r = s.getInputStream().bufferedReader(); val w = s.getOutputStream()
        fun say(t: String) { w.write((t + "\r\n").toByteArray()); w.flush() }
        var data: ServerSocket? = null; var rest = 0L; var from = ""; var cwd = "/"
        say("220-Welcome\r\n220 Service is ready")
        while (true) {
            val line = r.readLine() ?: return
            commands += line
            val arg = line.substringAfter(' ', "")
            when (line.substringBefore(' ')) {
                "USER" -> say("230 User logged in")
                "TYPE", "NOOP" -> say("200 OK")
                "EPSV" -> { data = ServerSocket(0); say("229 Entering Extended Passive Mode (|||${data!!.localPort}|)") }
                "REST" -> { rest = arg.toLong(); say("350 REST OK") }
                "SIZE" -> if (f(arg).exists()) say("213 ${f(arg).length()}") else say("550 No such file or directory")
                "MKD" -> if (f(arg).mkdir()) say("257 \"$arg\"") else say("550 File exists")
                "DELE" -> if (f(arg).delete()) say("250 File deleted") else say("550 No such file or directory")
                "RNFR" -> { from = arg; say("350 Awaiting new name") }
                "RNTO" -> { f(arg).delete(); if (f(from).renameTo(f(arg))) say("250 Path renamed") else say("550 No such file or directory") }
                "CWD" -> if (noCwd) say("502 Command not recognized") else if (f(arg).isDirectory) { cwd = arg; say("250 OK") } else say("550 No such file or directory")
                "MLSD" -> if (!f(if (deaf || arg.isEmpty()) cwd else arg).isDirectory) say("550 No such file or directory") else {
                    say("150 Opening"); data!!.accept().use { d -> f(if (deaf || arg.isEmpty()) cwd else arg).listFiles()!!.forEach { x ->
                        d.getOutputStream().write("type=${if (x.isDirectory) "dir" else "file"};size=${x.length()};modify=20261225023700;UNIX.mode=0777; ${x.name}\r\n".toByteArray()) } }
                    say("226 Done")
                }
                "RETR", "STOR" -> {
                    val up = line.startsWith("STOR"); val at = rest; rest = 0
                    if (!up && !f(arg).exists()) { say("550 No such file or directory"); continue }
                    say("150 Opening")
                    var moved = 0L; var cut = false
                    data!!.accept().use { d ->
                        RandomAccessFile(f(arg), if (up) "rw" else "r").use { x ->
                            if (up) x.setLength(at)
                            x.seek(at); val b = ByteArray(8192)
                            while (true) {
                                if (cutAfter in 0..moved) { cutAfter = -1; cut = true; break }
                                if (freezeAfter in 0..moved) { freezeAfter = -1; Thread.sleep(60_000) }
                                val n = if (up) d.getInputStream().read(b) else x.read(b)
                                if (n < 0) break
                                if (up) x.write(b, 0, n) else d.getOutputStream().write(b, 0, n)
                                moved += n
                            }
                        }
                    }
                    if (cut) return
                    say("226 Transfer completed")
                }
                else -> say("502 Command not recognized")
            }
        }
    }

    override fun close() = server.close()
}

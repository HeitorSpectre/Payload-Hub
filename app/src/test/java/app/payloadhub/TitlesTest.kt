package app.payloadhub

import app.payloadhub.core.*
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

/** The rows have the shape that a real PS5 (14.23) keeps in app.db and addcont.db. */
class TitlesTest {
    private val ps4 = mapOf("titleId" to "CUSA00001", "titleName" to "A Game", "size" to "1000", "platform" to "1", "appType" to "1", "discStatus" to "0", "isTitleDiscInserted" to "0",
        "icon0Info" to "/user/appmeta/CUSA00001/icon0.png?ts=1798", "AppInfoJson" to """{"APP_VER":"01.04","VERSION":"01.00","PUBTOOL_VERSION":0,"_install_version":1451003504943431681}""")
    private val feed = "https://sgst.prod.dl.playstation.net/sgst/prod/00/np/PPSA00001_00/41f2-version.xml"
    private val ps5 = mapOf("titleId" to "PPSA00001", "titleName" to "B Game", "size" to "5", "platform" to "0", "appType" to "1", "discStatus" to "0",
        "AppInfoJson" to """{"CONTENT_VERSION":"01.003.000","#catalog_content_version":"01.003.001","VERSION_FILE_URI":"$feed          "}""")

    @Test fun readsPs4AndPs5Games() {
        val a = Titles.title(ps4)!!
        assertEquals("01.04", a.version); assertEquals("/user/appmeta/CUSA00001/icon0.png", a.icon); assertFalse(a.ps5); assertFalse(a.disc); assertEquals("14.23", Titles.system(a.system))
        val b = Titles.title(ps5)!!
        assertTrue(b.ps5); assertEquals("01.003.000", b.version); assertEquals(feed, b.feed); assertEquals("01.003.001", Titles.missing(b, null)!!.version)
    }

    @Test fun discIsADiscInOrOut() {
        assertTrue(Titles.title(ps4 + mapOf("discStatus" to "1", "isTitleDiscInserted" to "1"))!!.run { disc && inserted })
        assertTrue(Titles.title(ps4 + mapOf("discStatus" to "1"))!!.run { disc && !inserted })
        // discStatus goes back to 0 when the disc leaves; the date of the disc stays
        fun disc(date: String) = Titles.title(ps4 + ("AppInfoJson" to """{"APP_VER":"01.04","DISC_STATUS":0,"DISC_INSERT_DATE":$date}"""))!!
        assertTrue(disc("\"2026-11-28 21:53:43.458\"").run { disc && !inserted })
        assertFalse(disc("\"\"").disc); assertFalse(disc("null").disc); assertFalse(disc("0").disc)
    }

    @Test fun onlyInstalledGames() {
        assertNull(Titles.title(ps4 + ("titleId" to "NPXS40047")))
        assertNull("a video app", Titles.title(ps5 + ("appType" to "5")))
        assertNull("announced, not installed", Titles.title(ps5 + ("size" to "0")))
        assertNull("a home-made tile", Titles.title(ps5 + mapOf("titleId" to "PLDM00001", "appType" to "0")))
    }

    @Test fun strangeValuesDoNotBreakIt() {
        val t = Titles.title(ps5 + mapOf("titleName" to null, "AppInfoJson" to """{"CONTENT_VERSION":0,"VERSION_FILE_URI":"https://example.com/x-version.xml"}""", "icon0Info" to "/user/../etc/x.png"))!!
        assertEquals("PPSA00001", t.name); assertEquals("", t.version); assertEquals("", t.feed); assertEquals("", t.icon)
        assertNotNull(Titles.title(ps4 + ("AppInfoJson" to "{broken")))
        assertNull(Titles.missing(t, Newest("09.00")))
    }

    @Test fun readsExtras() {
        val row = mapOf("title_id" to "CUSA00001", "content_id" to "UP2026-CUSA00001_00-TWDS300000000EP2", "dir_name" to "", "title" to "Episode 2", "version" to "01.00", "size" to "9")
        assertEquals("CUSA00001" to Extra("TWDS300000000EP2", "Episode 2", "01.00", 9), Titles.extra(row))
        assertNull(Titles.extra(row + ("dir_name" to "../../x")))
    }

    @Test fun comparesVersions() {
        assertTrue(Titles.compare("01.10", "01.09") > 0); assertEquals(0, Titles.compare("1.0", "01.00.000")); assertTrue(Titles.compare("01.003.000", "01.003.001") < 0)
        assertEquals("1.04", Titles.show("01.04")); assertEquals("0.90", Titles.show("00.90"))
        val t = Titles.title(ps5)!!
        assertNull("Sony counts more than what the console remembers", Titles.missing(t, Newest("01.003.000")))
    }

    @Test fun readsSonysAnswers() {
        // the first address is a published example of the PlayStation's own
        assertEquals("http://h/CUSA00001/1123f23c1f00810a5e43fcb409ada7823bc5ad21b357817e314b6c4832cf6f9f/CUSA00001-ver.xml", GameUpdates.link("http://h", "CUSA00001"))
        assertEquals(Newest("01.07", 36569088, 0x200), GameUpdates.parse("""<titlepatch titleid="CUSA00001"><tag name="8" mandatory="true"><package version="01.07" size="36569088" digest="D" system_ver="33554432" type="cumulative"><paramsfo/></package></tag></titlepatch>"""))
        val b = GameUpdates.parse("""<title_patch><app_tag><package content_ver="02.000.003" delta_url="http://x" metadata_ver="40" system_ver="337641479"/></app_tag></title_patch>""")!!
        assertEquals("02.000.003", b.version); assertEquals("14.20", Titles.system(b.system))
        assertNull(GameUpdates.parse("<html>sign in to this Wi-Fi</html>"))
    }

    @Test fun noAnswerIsNotTheSameAsNoUpdate() {
        var answer = "404 Not Found" to ""
        val s = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (true) (try { s.accept() } catch (_: IOException) { return@thread }).use { c ->
            val r = c.getInputStream().bufferedReader(); while (!r.readLine().isNullOrEmpty()) Unit
            c.getOutputStream().apply { write("HTTP/1.1 ${answer.first}\r\nContent-Length: ${answer.second.length}\r\nConnection: close\r\n\r\n${answer.second}".toByteArray()); flush() }
        } }
        val u = GameUpdates("http://127.0.0.1:${s.localPort}"); val t = Titles.title(ps4)!!
        assertNull(u.newest(t))
        for (bad in listOf("503 Busy" to "", "200 OK" to "<html/>", "302 Found" to "")) { answer = bad; assertThrows(bad.first, IOException::class.java) { u.newest(t) } }
        answer = "200 OK" to """<package version="01.05" size="3">"""
        assertEquals("01.05", Titles.missing(t, u.newest(t))!!.version)
        s.close()
        assertThrows(IOException::class.java) { u.newest(t) }
    }
}

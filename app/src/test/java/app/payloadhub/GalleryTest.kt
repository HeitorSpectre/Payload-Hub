package app.payloadhub

import app.payloadhub.media.*
import org.junit.Assert.*
import org.junit.Test

class GalleryTest {
    private fun f(n: String, s: Long = 1) = File0(n, s)

    @Test fun joinsPhotosWithTheirSdrCopyAndSkipsSideFiles() {
        val l = Gallery.build(mapOf(
            "photo/NPXS40087/PPSA01547/1cf" to Folder(1, listOf(f("20261121_214750_00279913.jxr", 9), f("20261121_214750_00279913.meta"), f("20261121_214750_00279913.dat"))),
            "photo/NPXS40087/CUSA11998/223" to Folder(1, listOf(f("20261129_174542_00351312.jxr"))),
            "video/NPXS40087/PPSA01547/1b9" to Folder(1, listOf(f("20261121_223903_00137758.webm", 7), f("20261121_223903_00137758.ext"))),
            "sdr/photo/NPXS40087/PPSA01547/1cf" to Folder(1, listOf(f("20261121_214750_00279913.jpg", 5))),
        ))
        assertEquals(listOf("20261129_174542_00351312", "20261121_223903_00137758", "20261121_214750_00279913"), l.map { it.name })
        val (ps4, video, photo) = l
        assertTrue(ps4.needsConversion); assertEquals("CUSA11998", ps4.title)
        assertFalse(photo.needsConversion); assertEquals(5, photo.bestSize)
        assertEquals("/user/av_contents/sdr/photo/NPXS40087/PPSA01547/1cf/20261121_214750_00279913.jpg", photo.best)
        assertEquals(listOf("/user/av_contents/thumbnails/sdr/photo/NPXS40087/PPSA01547/1cf/20261121_214750_00279913.jpg.jpg", "/user/av_contents/thumbnails/photo/NPXS40087/PPSA01547/1cf/20261121_214750_00279913.jxr.jxr"), photo.thumbs)
        assertEquals("/user/av_contents/thumbnails/sdr/video/NPXS40087/PPSA01547/1b9/20261121_223903_00137758.webm.jpg", video.thumbs[0])
        assertEquals("/user/av_contents/thumbnails/video/NPXS40087/PPSA01547/1b9/20261121_223903_00137758.webm.jxr", video.thumbs[1])
        assertTrue(video.video && video.best.endsWith(".webm"))
    }

    @Test fun gameNames() {
        val j = """{"localizedParameters":{"defaultLanguage":"en-US","en-US":{"titleName":"Game"},"pt-BR":{"titleName":"Jogo"}}}"""
        assertEquals("Jogo", TitleName.fromJson(j, "pt-BR")); assertEquals("Jogo", TitleName.fromJson(j, "pt-PT")); assertEquals("Game", TitleName.fromJson(j, "ja-JP"))
        assertNull(TitleName.fromJson("{}", "pt-BR")); assertNull(TitleName.fromSfo(ByteArray(10)))
        // header, one entry "TITLE" -> "Olá"
        val b = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46535000).putInt(0x101).putInt(36).putInt(44).putInt(1).putShort(0).putShort(0x204).putInt(5).putInt(8).putInt(0).put("TITLE\u0000".toByteArray()); b.position(44); b.put("Olá\u0000".toByteArray())
        assertEquals("Olá", TitleName.fromSfo(b.array()))
    }
}

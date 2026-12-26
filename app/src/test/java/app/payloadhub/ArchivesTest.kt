package app.payloadhub

import app.payloadhub.core.Archives
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchivesTest {
    private fun one(vararg n: String) = Archives.group(n.toList()).single()

    @Test fun rarParts() {
        val s = one("Game.part3.rar", "Game.part1.rar", "game.part2.rar")
        assertEquals("Game.part1.rar", s.first); assertEquals(3, s.parts.size); assertTrue(s.complete)
        assertEquals(listOf("Game.part02.rar"), one("Game.part01.rar", "Game.part03.rar").missing)
        assertEquals((1..12).map { "G.part$it.rar" }, one(*(1..12).map { "G.part$it.rar" }.shuffled().toTypedArray()).parts)
    }

    @Test fun oldRar() {
        val s = one("a.r01", "a.rar", "a.r00")
        assertEquals("a.rar", s.first); assertEquals(listOf("a.rar", "a.r00", "a.r01"), s.parts); assertTrue(s.complete)
        assertEquals(listOf("a.rar"), one("a.r00", "a.r01").missing)
        assertEquals(listOf("a.r00"), one("a.rar", "a.r01").missing)
        val long = listOf("a.rar") + (0..99).map { "a.r%02d".format(it) } + "a.s00"
        assertEquals(long, one(*long.shuffled().toTypedArray()).parts)
    }

    @Test fun oldZip() {
        val s = one("a.zip", "a.z02", "a.z01")
        assertEquals("a.zip", s.first); assertEquals(listOf("a.z01", "a.z02", "a.zip"), s.parts); assertTrue(s.complete)
        assertEquals(listOf("a.zip"), one("a.z01").missing)
    }

    @Test fun numbered() {
        val s = one("Game.7z.002", "Game.7z.001")
        assertEquals("Game", s.name); assertEquals("Game.7z.001", s.first); assertTrue(s.complete)
        assertEquals(listOf("x.zip.001"), one("x.zip.002").missing)
    }

    @Test fun manyTogether() {
        val s = Archives.group(listOf("b.rar", "a.part1.rar", "a.part2.rar", "c.tar.gz", "game.pkg", "notes.txt", "b.zip"))
        assertEquals(listOf("a", "b", "b", "c"), s.map { it.name })
        assertTrue(s.all { it.complete })
    }

    @Test fun others() {
        assertTrue(Archives.isArchive("A.7Z")); assertTrue(Archives.isArchive("a.r00")); assertTrue(Archives.isArchive("a.zst"))
        assertFalse(Archives.isArchive("game.pkg")); assertFalse(Archives.isArchive("payload.elf")); assertFalse(Archives.isArchive("rar"))
        assertTrue(Archives.group(listOf("game.pkg", "a.000")).isEmpty())
    }
}

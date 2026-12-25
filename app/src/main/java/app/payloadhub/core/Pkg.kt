package app.payloadhub.core

import app.payloadhub.media.TitleName

enum class PkgKind { GAME, PATCH, EXTRA }

/** What a package says about itself, before anything is sent. */
data class PkgInfo(val console: String, val contentId: String?, val title: String?, val version: String?, val kind: PkgKind?)

object Pkg {
    private const val CNT = 0x7F434E54L // PS4 package, also found inside the PS5 ones
    private const val FIH = 0x7F464948L // PS5 package

    /** Null when the file is not a package. [read] returns fewer bytes only at the end of the file. */
    fun read(locale: String, read: (Long, Int) -> ByteArray): PkgInfo? {
        val head = read(0, 0x100)
        if (head.size < 0x80) return null
        val ps5 = when (be(head, 0)) { CNT -> false; FIH -> true; else -> return null }
        val name = if (ps5) "PS5" else "PS4"
        // whatever cannot be read is left out: only the console decides if a package is good
        return runCatching {
            val base = if (ps5) le64(head, 0x58) else 0L
            val h = if (ps5) read(base, 0x100) else head
            require(be(h, 0) == CNT)
            val id = String(h, 0x40, 36, Charsets.US_ASCII).takeIf { ID.matches(it) }
            val count = be(h, 0x10).toInt().also { require(it in 1..4096) }
            val table = read(base + be(h, 0x18), count * 32)
            val entries = (0 until count).associate { be(table, it * 32) to (be(table, it * 32 + 16) to be(table, it * 32 + 20)) }
            fun entry(key: Long) = entries[key]?.let { (at, size) -> if (size in 1..1_000_000) read(base + at, size.toInt()) else null }
            val sfo = entry(0x1000)
            val category = sfo?.let { TitleName.sfo(it, "CATEGORY") }
            PkgInfo(name, id, sfo?.let(TitleName::fromSfo) ?: entry(0x2000)?.let { TitleName.fromJson(it.decodeToString(), locale) },
                sfo?.let { TitleName.sfo(it, "APP_VER") ?: TitleName.sfo(it, "VERSION") }?.removePrefix("0"),
                when { category == null -> null; category.startsWith("gp") -> PkgKind.PATCH; category.startsWith("ac") -> PkgKind.EXTRA; category.startsWith("gd") -> PkgKind.GAME; else -> null })
        }.getOrElse { PkgInfo(name, null, null, null, null) }
    }

    /** Names that every installer accepts, whatever the file was called on the phone. */
    fun safeName(name: String): String = name.dropLast(if (name.endsWith(".pkg", true)) 4 else 0).map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-()[] ") it else '_' }.joinToString("").trim().take(150).ifEmpty { "package" } + ".pkg"

    /** OnionHEN and HyperHEN are stricter: no spaces or brackets, no two dots together and at most 96 letters. */
    fun strictName(name: String, taken: Set<String>): String {
        val base = safeName(name).dropLast(4).map { if (it in " ()[]") '_' else it }.joinToString("").replace(Regex("\\.{2,}"), "_").take(80)
        return generateSequence(1) { it + 1 }.map { if (it == 1) "$base.pkg" else "$base-$it.pkg" }.first { it !in taken }
    }

    private val ID = Regex("[A-Z0-9]{6}-[A-Z0-9]{9}_\\d\\d-[A-Z0-9]{16}")
    private fun be(b: ByteArray, o: Int) = (0..3).fold(0L) { n, i -> n shl 8 or (b[o + i].toLong() and 255) }
    private fun le64(b: ByteArray, o: Int) = (7 downTo 0).fold(0L) { n, i -> n shl 8 or (b[o + i].toLong() and 255) }
}

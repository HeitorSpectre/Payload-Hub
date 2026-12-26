package app.payloadhub.core

/** One compressed file, whole or in parts. [first] is the part that opens it, and [missing] names the parts that are not there. */
data class ArchiveSet(val name: String, val first: String, val parts: List<String>, val missing: List<String>) {
    val complete get() = missing.isEmpty()
}

/** Finds the compressed files in a list of names and puts their parts together. */
object Archives {
    private val PART_RAR = Regex("(.+)\\.part(\\d+)\\.rar", RegexOption.IGNORE_CASE)
    private val NUMBERED = Regex("(.+)\\.(\\d{3,4})")
    private val OLD_RAR = Regex("(.+)\\.([r-y])(\\d{2})", RegexOption.IGNORE_CASE)
    private val OLD_ZIP = Regex("(.+)\\.z(\\d{2})", RegexOption.IGNORE_CASE)
    private val SINGLE = Regex("(.+?)\\.(tar\\.(?:gz|bz2|xz|zst|lzma)|7z|zipx?|rar|tar|tgz|tbz2?|txz|tzst|gz|bz2|xz|zst|lzma|lzh|lha|arj|cab|cpio|xar)", RegexOption.IGNORE_CASE)

    private class Part(val file: String, val group: String, val base: String, val number: Int, val named: (Int) -> String)

    fun isArchive(name: String) = part(name) != null || SINGLE.matches(name)

    fun group(names: List<String>): List<ArchiveSet> {
        val all = names.distinct()
        val parts = all.mapNotNull(::part)
        val split = parts.groupBy { it.group }
        val sets = split.map { (_, list) -> join(list.sortedBy { it.number }) }
        // ".rar" and ".zip" can be the opening part of an old set, which part() cannot know from one name alone
        val opened = mutableSetOf<String>()
        val joined = sets.map { s ->
            val ext = s.first.let { f -> when { OLD_RAR.matches(f) -> ".rar"; OLD_ZIP.matches(f) -> ".zip"; else -> return@map s } }
            val opening = all.firstOrNull { it.equals(s.name + ext, true) }
            if (opening != null) opened += opening
            val rest = if (ext == ".rar") listOfNotNull(opening) + s.parts else s.parts + listOfNotNull(opening)
            s.copy(first = opening ?: s.first, parts = rest, missing = if (opening == null) listOf(s.name + ext) + s.missing else s.missing)
        }
        val whole = all.filter { it !in opened && part(it) == null }.mapNotNull { n -> SINGLE.matchEntire(n)?.let { ArchiveSet(it.groupValues[1], n, listOf(n), emptyList()) } }
        return (joined + whole).sortedBy { it.name.lowercase() }
    }

    private fun part(name: String): Part? {
        PART_RAR.matchEntire(name)?.let { m ->
            val (base, n) = m.destructured
            return Part(name, "p:" + base.lowercase(), base, n.toIntOrNull() ?: return null) { "$base.part${it.toString().padStart(n.length, '0')}.rar" }
        }
        OLD_RAR.matchEntire(name)?.let { m ->
            val (base, letter, n) = m.destructured
            return Part(name, "r:" + base.lowercase(), base, (letter[0].lowercaseChar() - 'r') * 100 + n.toInt() + 1) { "$base.${'r' + (it - 1) / 100}${((it - 1) % 100).toString().padStart(2, '0')}" }
        }
        OLD_ZIP.matchEntire(name)?.let { m ->
            val (base, n) = m.destructured
            return Part(name, "z:" + base.lowercase(), base, n.toInt()) { "$base.z${it.toString().padStart(2, '0')}" }
        }
        NUMBERED.matchEntire(name)?.let { m ->
            val (base, n) = m.destructured
            if (n.toInt() == 0) return null
            return Part(name, "n:" + base.lowercase(), base, n.toInt()) { "$base.${it.toString().padStart(n.length, '0')}" }
        }
        return null
    }

    private fun join(list: List<Part>): ArchiveSet {
        val have = list.mapTo(mutableSetOf()) { it.number }
        val missing = (1..list.last().number).filter { it !in have }.map(list.first().named)
        val base = list.first().base
        val name = if (list.first().group.startsWith("n:")) SINGLE.matchEntire(base)?.groupValues?.get(1) ?: base else base
        return ArchiveSet(name, list.first().file, list.map { it.file }, missing)
    }
}

package app.payloadhub.core

object Paths {
    fun join(dir: String, name: String) = if (dir.endsWith('/')) dir + name else "$dir/$name"
    fun parent(path: String) = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }
    fun name(path: String) = path.trimEnd('/').substringAfterLast('/')

    /** Places meant for the owner's files. Deleting anywhere else can break the console. */
    fun isSafe(path: String): Boolean = listOf("/data/", "/user/data/", "/mnt/usb", "/mnt/ext").any { path.startsWith(it) }

    /** True when [path] is [dir] or lives inside it. */
    fun inside(path: String, dir: String) = path == dir || path.startsWith(dir.trimEnd('/') + "/")

    /** "file.bin" -> "file (1).bin", skipping the names already in use. */
    fun free(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return generateSequence(1) { it + 1 }.map { "${name.substring(0, dot)} ($it)${name.substring(dot)}" }.first { it !in taken }
    }

    fun validName(name: String) = name.isNotBlank() && name != "." && name != ".." && name.none { it == '/' || it < ' ' }
}

object Address {
    /** Turns what a numeric keyboard can produce into an address: Brazilian keyboards type a comma. */
    fun clean(text: String): String {
        val s = text.replace(',', '.').replace(' ', '.').filter { it.isDigit() || it == '.' }.replace(Regex("""\.{2,}"""), ".").trimStart('.')
        return s.split('.').take(4).joinToString(".") { it.take(3) }
    }

    fun valid(ip: String): Boolean {
        val p = ip.split('.')
        return p.size == 4 && p.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) && it.toInt() <= 255 } && p[0].toInt() in 1..223
    }

    fun port(text: String): Int? = text.toIntOrNull()?.takeIf { it in 1..65535 }
}

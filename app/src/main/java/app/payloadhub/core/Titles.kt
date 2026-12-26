package app.payloadhub.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Extra content of a game. [dir] is its folder on the console. */
@Serializable data class Extra(val dir: String, val name: String, val version: String = "", val size: Long = 0)

/** A game installed on the console, as the console itself describes it. */
@Serializable data class Title(
    val id: String, val name: String, val ps5: Boolean, val disc: Boolean = false, val inserted: Boolean = false, val size: Long = 0,
    val version: String = "", /** The newest version that the console has heard of. */ val known: String = "",
    /** Where Sony announces the updates of a PS5 game. */ val feed: String = "", val icon: String = "",
    /** The update's own package, when the console keeps one apart from the game. */ val patch: String = "", val extras: List<Extra> = emptyList(),
    /** The console's own software, which says if it can run an update. */ val system: Int = 0,
)

/** What Sony has for a game. [system] is the software that it asks for, 0x1420 for 14.20. */
@Serializable data class Newest(val version: String, val size: Long = 0, val system: Int = 0)

object Titles {
    private val ID = Regex("[A-Z]{4}\\d{5}")
    private val GAME = Regex("(CUSA|PPSA)\\d{5}")
    private val ICON = Regex("/(user|mnt|system_data)/[^\\r\\n?]+\\.png")
    private val DIR = Regex("[A-Z0-9_-]{1,16}")
    // the console keeps when the disc of a game was last put in, also after it leaves
    private val DATE = Regex("^\\d{4}-\\d\\d-\\d\\d")
    private val VERSION = Regex("\\d+(\\.\\d+)+")

    /** Null for what is not an installed game: parts of the system, video apps, home-made tiles and games that were only announced. */
    fun title(row: Map<String, String?>): Title? {
        val id = row["titleId"]?.takeIf { ID.matches(it) && !it.startsWith("NPXS") } ?: return null
        val size = row["size"]?.toLongOrNull() ?: 0
        val type = row["appType"]?.toIntOrNull() ?: 0
        if (size <= 0 || type == 5 || type == 0 && !GAME.matches(id)) return null
        val info = runCatching { Json.parseToJsonElement(row["AppInfoJson"].orEmpty()) as JsonObject }.getOrNull()
        fun info(key: String) = (info?.get(key) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        fun version(vararg keys: String) = keys.firstNotNullOfOrNull { k -> info(k).takeIf { VERSION.matches(it) } }.orEmpty()
        val ps5 = row["platform"]?.toIntOrNull()?.let { it == 0 } ?: id.startsWith("PPSA")
        val inserted = row["isTitleDiscInserted"] == "1"
        return Title(id, row["titleName"]?.trim()?.ifEmpty { null } ?: id, ps5, inserted || (row["discStatus"]?.toIntOrNull() ?: 0) != 0 || DATE.containsMatchIn(info("DISC_INSERT_DATE")), inserted, size,
            if (ps5) version("CONTENT_VERSION", "APP_VER") else version("APP_VER", "VERSION"), version("#catalog_content_version"),
            info("VERSION_FILE_URI").takeIf { GameUpdates.isFeed(it) }.orEmpty(), row["icon0Info"].orEmpty().substringBefore('?').takeIf { ICON.matches(it) && ".." !in it }.orEmpty(),
            system = info("_install_version").toLongOrNull()?.let { (it ushr 48).toInt() } ?: 0)
    }

    fun extra(row: Map<String, String?>): Pair<String, Extra>? {
        val id = row["title_id"]?.takeIf { ID.matches(it) } ?: return null
        val dir = (row["dir_name"]?.ifEmpty { null } ?: row["content_id"]?.takeIf { it.length == 36 }?.substring(20))?.takeIf { DIR.matches(it) } ?: return null
        return id to Extra(dir, row["title"]?.trim()?.ifEmpty { null } ?: dir, row["version"].orEmpty(), row["size"]?.toLongOrNull() ?: 0)
    }

    /** 01.10 is newer than 01.09, and 1.0 is the same as 01.00.000. */
    fun compare(a: String, b: String): Int {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        return (0 until maxOf(x.size, y.size)).firstNotNullOfOrNull { i -> (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 }).takeIf { it != 0 } } ?: 0
    }

    /** The update that is missing, or null. Sony's answer counts more than what the console remembers. */
    fun missing(t: Title, sony: Newest?): Newest? = (sony ?: Newest(t.known)).takeIf { t.version.isNotEmpty() && it.version.isNotEmpty() && compare(it.version, t.version) > 0 }

    /** 01.04 is shown as 1.04. */
    fun show(version: String) = version.replace(Regex("^0+(?=\\d)"), "")
    fun system(v: Int) = "%x.%02x".format(v shr 8, v and 255)
}

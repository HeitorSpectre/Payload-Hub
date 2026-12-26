package app.payloadhub

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.io.File
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

enum class Theme { SYSTEM, LIGHT, DARK }

@Serializable
data class Settings(
    val theme: Theme = Theme.SYSTEM,
    /** Empty follows the phone. */
    val language: String = "",
    /** Percent, on top of the size chosen on the phone. */
    val textSize: Int = 100,
    val bold: Boolean = false,
    val contrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val largeRows: Boolean = false,
    val keepScreen: Boolean = false,
    val autoClear: Boolean = false,
    val notifyDone: Boolean = true,
    val startFolder: String = "/data",
    val hidden: Boolean = true,
    val thumbs: Int = 1,
    val autoplay: Boolean = true,
    val confirmSend: Boolean = false,
    val pkgDelete: Boolean = true,
    val unpackClean: Boolean = true,
    val unpackPlace: String = "/data/homebrew",
    /** The owner knows what looking for updates sends to Sony. */
    val askedSony: Boolean = false,
)

class Preferences(private val ctx: Context) {
    private val store = Store(File(ctx.filesDir, "settings.json"), Settings.serializer(), Settings())
    private val _state = MutableStateFlow(store.read())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val now get() = _state.value

    init { refreshLanguage() }

    fun set(change: (Settings) -> Settings) { _state.value = change(_state.value); store.write(_state.value) }

    /** Since Android 13 the language can also be changed in the phone's own settings, so the phone has the last word. */
    fun refreshLanguage() {
        if (Build.VERSION.SDK_INT < 33) return
        val l = ctx.getSystemService(LocaleManager::class.java).applicationLocales
        val tag = if (l.isEmpty) "" else l[0].language
        if (tag != now.language) set { it.copy(language = tag) }
    }

    fun setLanguage(tag: String) {
        set { it.copy(language = tag) }
        if (Build.VERSION.SDK_INT >= 33) ctx.getSystemService(LocaleManager::class.java).applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }

    /** What the choices here change in the phone's own configuration. Reaches every dialog and menu too. */
    fun override(base: Configuration): Configuration = Configuration().apply {
        fontScale = base.fontScale * now.textSize / 100f
        if (now.theme != Theme.SYSTEM) uiMode = (base.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (now.theme == Theme.DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        if (Build.VERSION.SDK_INT < 33) {
            val list = if (now.language.isEmpty()) Resources.getSystem().configuration.locales else LocaleList(Locale.forLanguageTag(now.language))
            LocaleList.setDefault(list)
            setLocales(list)
        }
    }
}

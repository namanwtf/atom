package atom.general.language

import android.app.LocaleManager
import android.content.Context
import android.icu.util.ULocale
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * Per-app language: "Follow system", English (the default strings) or a shipped translation. A BCP-47 tag goes in
 * [available] once its translations exist in every module's values folder for it (and in the app's
 * locales_config.xml); [set] applies it through the platform per-app language API (Android 13+; the system Settings
 * page for per-app languages uses the same state).
 *
 * Folder and tag differ for two of them: Simplified Chinese lives in values-zh-rCN (tag "zh-CN"; a plain "zh" phone
 * resolves to it too), and Indonesian in values-in, Android's old code, which serves both "id" and "in".
 */
object AppLanguage {
    /** Languages the screens ship in: English (the default strings) and the translations. */
    val available: List<String> = listOf("en", "hi", "es", "pt", "zh-CN", "ar", "fr", "id")

    val perAppSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Selected tag, or null when following the system. */
    fun current(context: Context): String? {
        if (!perAppSupported) return null
        val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales ?: return null
        return if (locales.isEmpty) null else tagFor(locales[0])
    }

    /**
     * The [available] tag that [locale] shows, or its own tag when ATOM does not ship it. "hi-IN" chosen in Android's
     * own page is the Hindi ATOM ships; "zh", "zh-Hans" and "zh-Hans-CN" are the Simplified Chinese one, while
     * Traditional Chinese is not; "in" and "id" are both Indonesian.
     */
    fun tagFor(locale: Locale): String {
        val language = when (val l = locale.language) {
            "in" -> "id"
            else -> l
        }
        if (language == "zh") {
            val script = ULocale.addLikelySubtags(ULocale.forLocale(locale)).script
            return if (script == "Hans") "zh-CN" else locale.toLanguageTag()
        }
        return language
    }

    /** The language's own name, the way a speaker of it would look for it in a list ("Français", "中文"). */
    fun nativeName(tag: String): String = when (tag) {
        "zh-CN" -> "中文"
        "ar" -> "العربية"
        "fr" -> "Français"
        "id" -> "Bahasa Indonesia"
        else -> Locale.forLanguageTag(tag).let { l -> l.getDisplayLanguage(l).replaceFirstChar { it.titlecase(l) } }
    }

    /** The language's name in the language the screens show now, or null when that is the same as [nativeName]. */
    fun localName(tag: String): String? {
        val shown = Locale.getDefault()
        val name = Locale.forLanguageTag(tag).getDisplayLanguage(shown).replaceFirstChar { it.titlecase(shown) }
        return name.takeIf { it.isNotBlank() && it != nativeName(tag) }
    }

    /** Applies [tag] (null = follow system). Ignored for tags not in [available]. */
    fun set(context: Context, tag: String?) {
        if (!perAppSupported) return
        if (tag != null && tag !in available) return
        val lm = context.getSystemService(LocaleManager::class.java) ?: return
        lm.applicationLocales = if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }
}

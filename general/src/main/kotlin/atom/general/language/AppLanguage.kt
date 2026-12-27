package atom.general.language

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList

/**
 * Per-app language: "Follow system", English (the default strings) or a shipped translation. A BCP-47 tag goes in
 * [available] once its translations exist in every module's values-<tag> folder (and in the app's
 * locales_config.xml); [set] applies it through the platform per-app language API (Android 13+; the system Settings
 * page for per-app languages uses the same state).
 */
object AppLanguage {
    /** Languages the screens ship in: English (the default strings) and the translations. */
    val available: List<String> = listOf("en", "hi", "es", "pt")

    val perAppSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** Selected tag, or null when following the system. */
    fun current(context: Context): String? {
        if (!perAppSupported) return null
        val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales ?: return null
        // "hi-IN" chosen in Android's own page is the Hindi ATOM ships.
        return if (locales.isEmpty) null else locales[0].language
    }

    /** Applies [tag] (null = follow system). Ignored for tags not in [available]. */
    fun set(context: Context, tag: String?) {
        if (!perAppSupported) return
        if (tag != null && tag !in available) return
        val lm = context.getSystemService(LocaleManager::class.java) ?: return
        lm.applicationLocales = if (tag == null) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }
}

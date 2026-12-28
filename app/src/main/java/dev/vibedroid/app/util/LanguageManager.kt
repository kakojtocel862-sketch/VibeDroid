package dev.vibedroid.app.util

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import dev.vibedroid.app.R
import java.util.Locale

data class AppLanguage(
    val tag: String,
    val labelRes: Int,
)

object LanguageManager {
    val languages: List<AppLanguage> = listOf(
        AppLanguage("en", R.string.language_en),
        AppLanguage("ru", R.string.language_ru),
        AppLanguage("uk", R.string.language_uk),
        AppLanguage("zh-CN", R.string.language_zh_cn),
        AppLanguage("es", R.string.language_es),
        AppLanguage("pt-BR", R.string.language_pt_br),
        AppLanguage("de", R.string.language_de),
    )

    /** Returns the supported BCP-47 tag currently applied to the app. */
    fun currentTag(): String {
        val locales = AppCompatDelegate.getApplicationLocales()
        val requested = if (!locales.isEmpty) {
            locales.toLanguageTags()
        } else {
            Locale.getDefault().toLanguageTag()
        }
        return matchSupported(requested)
    }

    /** Short language code used for store i18n lookups ("ru", "zh", "pt", ...). */
    fun currentLanguageCode(): String = currentTag().substringBefore('-').lowercase(Locale.ROOT)

    fun setLanguage(tag: String) {
        val localeList = if (tag.isBlank()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(tag)
        }
        AppCompatDelegate.setApplicationLocales(localeList)
    }

    private fun matchSupported(requested: String): String {
        val normalized = requested.replace('_', '-').lowercase(Locale.ROOT)
        // Exact match first (zh-CN, pt-BR).
        languages.firstOrNull { it.tag.lowercase(Locale.ROOT) == normalized }?.let { return it.tag }
        // Chinese variants all map to Simplified Chinese in this app.
        if (normalized.startsWith("zh")) return "zh-CN"
        // Brazilian Portuguese is the only Portuguese locale.
        if (normalized.startsWith("pt")) return "pt-BR"
        val languageOnly = normalized.substringBefore('-')
        languages.firstOrNull { it.tag.substringBefore('-').lowercase(Locale.ROOT) == languageOnly }?.let { return it.tag }
        return "en"
    }
}

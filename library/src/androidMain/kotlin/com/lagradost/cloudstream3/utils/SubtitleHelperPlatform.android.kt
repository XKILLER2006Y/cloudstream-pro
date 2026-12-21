package com.lagradost.cloudstream3.utils

import androidx.core.os.LocaleListCompat
import java.util.Locale

/**
 * Per-app language preferences set via AppCompatDelegate.setApplicationLocales()
 * are not reflected in Locale.getDefault(), so use the AppCompat-adjusted list.
 */
actual fun getCurrentLocale(): String =
    LocaleListCompat.getAdjustedDefault().get(0)?.toLanguageTag()
        ?: Locale.getDefault().toLanguageTag()

actual fun localizedLanguageName(ietfTag: String, localizedTo: String): String? {
    val localeOfLangCode = Locale.forLanguageTag(ietfTag)
    val localeOfLocalizeTo = Locale.forLanguageTag(localizedTo)
    val displayName = localeOfLangCode.getDisplayName(localeOfLocalizeTo)
    return displayName.takeIf { isUsableLanguageDisplayName(ietfTag, it) }
}

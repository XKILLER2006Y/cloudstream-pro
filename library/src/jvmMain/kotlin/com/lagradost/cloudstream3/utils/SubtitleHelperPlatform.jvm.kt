package com.lagradost.cloudstream3.utils

import java.util.Locale

actual fun getCurrentLocale(): String =
    Locale.getDefault().toLanguageTag()

actual fun localizedLanguageName(ietfTag: String, localizedTo: String): String? {
    val localeOfLangCode = Locale.forLanguageTag(ietfTag)
    val localeOfLocalizeTo = Locale.forLanguageTag(localizedTo)
    val displayName = localeOfLangCode.getDisplayName(localeOfLocalizeTo)
    return displayName.takeIf { isUsableLanguageDisplayName(ietfTag, it) }
}
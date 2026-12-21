package com.lagradost.cloudstream3.utils

/**
 * Returns the current locale as an IETF BCP 47 language tag.
 */
expect fun getCurrentLocale(): String

/**
 * Returns the display name of [ietfTag] localized into [localizedTo].
 * Returns null if the platform couldn't produce a meaningful name
 * (i.e. it just echoed back the tag or contained a bare language code with parentheses).
 */
expect fun localizedLanguageName(ietfTag: String, localizedTo: String): String?

/**
 * Shared validation for platform display names. Kept in common code so the
 * Android, JVM and web actuals reject the same blank, echoed and fallback
 * forms instead of drifting apart.
 */
internal fun isUsableLanguageDisplayName(ietfTag: String, displayName: String?): Boolean {
    if (ietfTag.isBlank() || displayName.isNullOrBlank()) return false
    if (displayName.equals(ietfTag, ignoreCase = true)) return false
    val langCodeWithCountry = "${ietfTag.substringBefore('-')} ("
    return !displayName.contains(langCodeWithCountry, ignoreCase = true)
}
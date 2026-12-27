package com.limcore.vpn.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val UNITS = listOf("Б", "КБ", "МБ", "ГБ", "ТБ", "ПБ")
private val EN_UNITS = listOf("B", "KB", "MB", "GB", "TB", "PB")
private val RU = Locale.forLanguageTag("ru")

/** "4,4 ТБ" */
fun formatBytes(bytes: Long, locale: Locale = RU): String {
    val units = if (locale.language == "ru") UNITS else EN_UNITS
    val numberLocale = if (locale.language == "ru") RU else Locale.ENGLISH
    var value = bytes.toDouble().coerceAtLeast(0.0)
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val number = if (unit == 0 || value >= 100) "%.0f".format(numberLocale, value) else "%.1f".format(numberLocale, value)
    return "$number ${units[unit]}"
}

/** "12,4 МБ/с" */
fun formatSpeed(bytesPerSecond: Long, locale: Locale = RU): String =
    formatBytes(bytesPerSecond, locale) + if (locale.language == "ru") "/с" else "/s"

@Composable
fun displayBytes(bytes: Long): String = formatBytes(bytes, LocalConfiguration.current.locales[0])

@Composable
fun displaySpeed(bytesPerSecond: Long): String = formatSpeed(bytesPerSecond, LocalConfiguration.current.locales[0])

/** "00:12:47" */
fun formatDuration(millis: Long): String {
    val s = (millis / 1000).coerceAtLeast(0)
    return "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

fun formatDate(epochSeconds: Long): String = SimpleDateFormat("dd.MM.yyyy", RU).format(Date(epochSeconds * 1000))

/** "28.09.2026 17:39" */
fun formatUpdatedFull(epochMillis: Long): String = SimpleDateFormat("dd.MM.yyyy HH:mm", RU).format(Date(epochMillis))

/**
 * Splits a country flag off a server name ("🇫🇮 Финляндия"); it's drawn as a picture.
 * Right-to-left names often carry invisible direction marks (RLM, isolates) around the flag
 * or put it at the end ("هلند 🇳🇱"): both are found too. Other emoji (🏳️, ⚡️) stay in the name,
 * as in Happ.
 */
fun splitFlag(name: String): Pair<String?, String> {
    val trimmed = name.trimInvisible()
    val start = trimmed.flagStart()
    if (start < 0) return null to trimmed
    val rest = when (start) {
        0 -> trimmed.substring(4)
        trimmed.length - 4 -> trimmed.substring(0, start)
        else -> trimmed.substring(0, start).trimInvisible() + " " + trimmed.substring(start + 4).trimInvisible()
    }
    return trimmed.substring(start, start + 4) to rest.trimInvisible()
}

// A country flag is two regional indicators, each two UTF-16 code units.
private fun String.flagStart(): Int {
    if (length <= 4) return -1
    fun flagAt(index: Int) = codePointAt(index).isRegionalIndicator() && codePointAt(index + 2).isRegionalIndicator()
    return when {
        flagAt(0) -> 0
        flagAt(length - 4) -> length - 4
        // Some providers append a server number after the flag ("Stockholm 🇸🇪 21").
        else -> (1 until length - 4).firstOrNull { index -> flagAt(index) } ?: -1
    }
}

// Country names come from the flag supplied with the profile. No remote GeoIP lookup.
private val countryNames by lazy {
    Locale.getISOCountries().associate { code ->
        val locale = Locale.Builder().setRegion(code).build()
        val key = (code[0] - 'A') * 26 + (code[1] - 'A')
        key to listOf(code, locale.getDisplayCountry(RU), locale.getDisplayCountry(Locale.ENGLISH))
    }
}

private fun String.countryIndex(): Int {
    val name = trimInvisible()
    val start = name.flagStart()
    if (start < 0) return -1
    return (name.codePointAt(start) - 0x1F1E6) * 26 + name.codePointAt(start + 2) - 0x1F1E6
}

internal fun matchesCountry(name: String, term: String): Boolean =
    countryNames[name.countryIndex()]?.any { it.contains(term, ignoreCase = true) } == true

/** Resolve the localized country names once per query, independently of live ping reordering. */
internal fun countryMatcher(term: String): (String) -> Boolean {
    val matches = BooleanArray(26 * 26)
    countryNames.forEach { (key, names) ->
        matches[key] = names.any { it.contains(term, ignoreCase = true) }
    }
    return { name -> name.countryIndex().let { it >= 0 && matches[it] } }
}

private fun Int.isRegionalIndicator() = this in 0x1F1E6..0x1F1FF

/** Trims spaces and invisible format characters (U+200E/F, U+202A–E, U+2066–9, BOM…). */
private fun String.trimInvisible() = trim { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }

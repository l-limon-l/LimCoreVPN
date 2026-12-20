package com.limcore.vpn.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val UNITS = listOf("Б", "КБ", "МБ", "ГБ", "ТБ", "ПБ")
private val RU = Locale.forLanguageTag("ru")

/** "4,4 ТБ" */
fun formatBytes(bytes: Long): String {
    var value = bytes.toDouble().coerceAtLeast(0.0)
    var unit = 0
    while (value >= 1024 && unit < UNITS.lastIndex) {
        value /= 1024
        unit++
    }
    val number = if (unit == 0 || value >= 100) "%.0f".format(RU, value) else "%.1f".format(RU, value)
    return "$number ${UNITS[unit]}"
}

/** "12,4 МБ/с" */
fun formatSpeed(bytesPerSecond: Long): String = formatBytes(bytesPerSecond) + "/с"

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
    // A country flag is two regional indicators, each two UTF-16 code units.
    // Avoid a locale-dependent character iterator for every new row.
    val flagLength = 4
    if (trimmed.length <= flagLength) return null to trimmed
    fun flagAt(index: Int) = trimmed.codePointAt(index).isRegionalIndicator() &&
        trimmed.codePointAt(index + 2).isRegionalIndicator()
    if (flagAt(0)) {
        val rest = trimmed.substring(flagLength).trimInvisible()
        if (rest.isNotEmpty()) return trimmed.substring(0, flagLength) to rest
    }
    val start = trimmed.length - flagLength
    if (flagAt(start)) {
        val rest = trimmed.substring(0, start).trimInvisible()
        if (rest.isNotEmpty()) return trimmed.substring(start) to rest
    }
    return null to trimmed
}

// Country names come from the flag supplied with the profile. No remote GeoIP lookup.
private val countryNames by lazy {
    Locale.getISOCountries().associate { code ->
        val locale = Locale.Builder().setRegion(code).build()
        val flag = buildString { code.forEach { appendCodePoint(0x1F1E6 + (it - 'A')) } }
        flag to listOf(code, locale.getDisplayCountry(RU), locale.getDisplayCountry(Locale.ENGLISH))
    }
}

internal fun matchesCountry(name: String, term: String): Boolean {
    val flag = splitFlag(name).first ?: return false
    return countryNames[flag]?.any { it.contains(term, ignoreCase = true) } == true
}

private fun Int.isRegionalIndicator() = this in 0x1F1E6..0x1F1FF

/** Trims spaces and invisible format characters (U+200E/F, U+202A–E, U+2066–9, BOM…). */
private fun String.trimInvisible() = trim { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }

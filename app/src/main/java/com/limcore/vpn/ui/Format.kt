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
    if (trimmed.isEmpty()) return null to trimmed
    val iterator = java.text.BreakIterator.getCharacterInstance()
    iterator.setText(trimmed)
    val end = iterator.next()
    if (end < trimmed.length && trimmed.codePointAt(0).isRegionalIndicator()) {
        val rest = trimmed.substring(end).trimInvisible()
        if (rest.isNotEmpty()) return trimmed.substring(0, end) to rest
    }
    val start = iterator.last().let { iterator.previous() }
    if (start > 0 && trimmed.codePointAt(start).isRegionalIndicator()) {
        val rest = trimmed.substring(0, start).trimInvisible()
        if (rest.isNotEmpty()) return trimmed.substring(start) to rest
    }
    return null to trimmed
}

private fun Int.isRegionalIndicator() = this in 0x1F1E6..0x1F1FF

/** Trims spaces and invisible format characters (U+200E/F, U+202A–E, U+2066–9, BOM…). */
private fun String.trimInvisible() = trim { it.isWhitespace() || Character.getType(it) == Character.FORMAT.toInt() }

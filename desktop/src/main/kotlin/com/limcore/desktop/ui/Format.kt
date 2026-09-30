package com.limcore.desktop.ui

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
 * Splits a leading flag or other emoji ("🇫🇮 Финляндия", "🏳️ whitelist") off a server name.
 * Names that start with an emoji used as decoration (⚡️) keep it.
 */
fun splitFlag(name: String): Pair<String?, String> {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return null to trimmed
    val iterator = java.text.BreakIterator.getCharacterInstance()
    iterator.setText(trimmed)
    val end = iterator.next()
    val first = trimmed.substring(0, end)
    val codePoint = first.codePointAt(0)
    val isFlag = codePoint in 0x1F1E6..0x1F1FF || codePoint in 0x1F3F3..0x1F3F4
    return if (isFlag && end < trimmed.length) first to trimmed.substring(end).trim() else null to trimmed
}

/**
 * Windows fonts have no flag emoji, so a flag is shown as its country code: "🇫🇮" → "FI".
 * Null if [flag] isn't made of regional indicators.
 */
fun flagCode(flag: String?): String? {
    if (flag == null) return null
    val letters = flag.codePoints().toArray().filter { it in 0x1F1E6..0x1F1FF }.map { 'A' + (it - 0x1F1E6) }
    return letters.takeIf { it.size == 2 }?.joinToString("")
}

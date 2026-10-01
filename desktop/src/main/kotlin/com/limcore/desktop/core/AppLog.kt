package com.limcore.desktop.core

import com.limcore.desktop.AppPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The app's own log ("Основной лог"), kept in memory for the Logs screen and in a file.
 * Every line carries a [Tag], as in Happ ("[30.09 13:02:14] [SUBSCRIPTION]: …"), so the
 * Logs screen can also show the lines of one area on their own tab.
 */
object AppLog {
    enum class Tag { INIT, CORE, TUN, PROXY, SUBSCRIPTION, SERVICE, PING, UI }

    data class Line(val tag: Tag, val error: Boolean, val text: String)

    private const val MAX_LINES = 3000
    private val time = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss")
    val file: File by lazy { File(AppPaths.logsDir, "app.log") }

    private val _lines = MutableStateFlow<List<Line>>(emptyList())
    val lines: StateFlow<List<Line>> = _lines.asStateFlow()

    fun i(message: String, tag: Tag = Tag.UI) = add(tag, false, message)

    fun e(message: String, error: Throwable? = null, tag: Tag = Tag.UI) =
        add(tag, true, if (error == null) message else "$message: ${error.message ?: error}")

    private fun add(tag: Tag, error: Boolean, message: String) {
        val level = if (error) " ERROR" else ""
        val text = "[${LocalDateTime.now().format(time)}] [${tag.name}]$level: $message"
        _lines.update { (it + Line(tag, error, text)).takeLast(MAX_LINES) }
        runCatching {
            if (file.length() > 4_000_000) file.writeText("")
            file.appendText(text + "\n")
        }
    }

    fun clear() {
        _lines.value = emptyList()
        runCatching { file.writeText("") }
    }
}

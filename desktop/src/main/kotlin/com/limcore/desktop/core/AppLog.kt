package com.limcore.desktop.core

import com.limcore.desktop.AppPaths
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** The app's own log ("Основной лог"): kept in memory for the Logs screen and in a file. */
object AppLog {
    private const val MAX_LINES = 2000
    private val time = DateTimeFormatter.ofPattern("dd.MM HH:mm:ss")
    private val file: File by lazy { File(AppPaths.logsDir, "app.log") }

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun i(message: String) = add("INFO", message)

    fun e(message: String, error: Throwable? = null) =
        add("ERROR", if (error == null) message else "$message: ${error.message ?: error}")

    private fun add(level: String, message: String) {
        val line = "[${LocalDateTime.now().format(time)}] [$level]: $message"
        _lines.update { (it + line).takeLast(MAX_LINES) }
        runCatching {
            if (file.length() > 2_000_000) file.writeText("")
            file.appendText(line + "\n")
        }
    }

    fun clear() {
        _lines.value = emptyList()
        runCatching { file.writeText("") }
    }
}

package com.limcore.vpn.vpn

import android.content.Context
import com.limcore.vpn.data.LogArchive
import com.limcore.vpn.telemetry.Scrubber
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostics the user can copy from the Logs screen: app events plus Xray's own error
 * and access logs (the latter shows which outbound every connection went through).
 */
object AppLog {
    private const val APP_LOG_LIMIT = 256 * 1024L
    private const val XRAY_LOG_LIMIT = 2 * 1024 * 1024L
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private var dir: File? = null

    fun init(context: Context) {
        dir = File(context.filesDir, "logs").apply { mkdirs() }
    }

    private fun file(name: String) = File(checkNotNull(dir) { "AppLog.init not called" }, name)

    val appLog get() = file("app.log")
    val xrayErrorLog get() = file("xray-error.log")
    val xrayAccessLog get() = file("xray-access.log")
    val hevLog get() = file("hev.log")

    /** Share the files themselves, not the truncated text displayed on the Logs screen. */
    fun createReport(context: Context): File {
        val reports = File(context.cacheDir, "reports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
        return File(reports, "LimCore-report-$stamp.zip").also { output ->
            LogArchive.write(output, "LimCore ${com.limcore.vpn.BuildConfig.VERSION_NAME}\nAndroid ${android.os.Build.VERSION.RELEASE}\n",
                mapOf("app" to checkNotNull(dir), "crash.txt" to File(context.filesDir, "crash.txt")))
        }
    }

    @Synchronized
    fun i(message: String) = write("I", message)

    @Synchronized
    fun e(message: String, error: Throwable? = null) =
        write("E", if (error == null) message else "$message: ${error.stackTraceToString()}")

    private fun write(level: String, message: String) = bestEffort {
        val log = appLog
        if (log.length() > APP_LOG_LIMIT) keepTail(log, APP_LOG_LIMIT / 2)
        // The local support archive includes this file verbatim, even for failed imports.
        log.appendText("${time.format(Date())} $level ${Scrubber.scrubCredentials(message)}\n")
    }

    /** Storage pressure must not turn a logging failure into a disconnect or a crash. */
    private inline fun bestEffort(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            // Logging here would recurse.
        } catch (_: SecurityException) {
            // The log directory is inaccessible.
        }
    }

    /** Starts fresh Xray logs for a new connection. */
    fun resetXrayLogs() {
        listOf(xrayErrorLog, xrayAccessLog, hevLog).forEach { log -> bestEffort { log.writeText("") } }
    }

    /** Xray keeps appending; truncating is safe because it writes in append mode. */
    fun capXrayLogs() {
        listOf(xrayErrorLog, xrayAccessLog, hevLog).forEach { if (it.length() > XRAY_LOG_LIMIT) truncate(it) }
    }

    @Synchronized
    fun clear() {
        listOf(appLog, xrayErrorLog, xrayAccessLog, hevLog).forEach { truncate(it) }
    }

    /** A log may disappear or be truncated between opening it and taking the snapshot. */
    fun tail(file: File, maxBytes: Long = 64 * 1024): String {
        var result = ""
        bestEffort { result = LogSnapshot.tail(file, maxBytes) }
        return result
    }

    private fun truncate(file: File) = bestEffort {
        if (file.exists()) RandomAccessFile(file, "rw").use { it.setLength(0) }
    }

    private fun keepTail(file: File, bytes: Long) {
        val tail = tail(file, bytes)
        file.writeText(tail)
    }
}

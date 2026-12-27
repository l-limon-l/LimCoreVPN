package com.limcore.vpn.vpn

import com.limcore.vpn.telemetry.ReportProblem
import com.limcore.vpn.telemetry.TelemetryException
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/** Bound reads to the size observed at open, even while the core appends or rotates a log. */
internal object LogSnapshot {
    fun tail(file: File, maxBytes: Long): String {
        if (maxBytes <= 0) return ""
        return try {
            RandomAccessFile(file, "r").use { input ->
                val end = input.length()
                val count = minOf(end, maxBytes, Int.MAX_VALUE.toLong()).toInt()
                val offset = end - count
                input.seek(offset)
                val text = input.readAtMost(count)
                if (offset > 0) text.substringAfter('\n') else text
            }
        } catch (_: FileNotFoundException) {
            ""
        }
    }

    fun report(sources: Map<String, File>, maxBytes: Int = 16 * 1024 * 1024): Map<String, String> {
        var remaining = maxBytes.toLong()
        return sources.mapValues { (_, file) ->
            if (!file.isFile) return@mapValues ""
            try {
                RandomAccessFile(file, "r").use { input ->
                    val count = input.length()
                    if (count > remaining) throw TelemetryException(ReportProblem.TOO_LARGE)
                    remaining -= count
                    input.readAtMost(count.toInt())
                }
            } catch (e: FileNotFoundException) {
                if (file.exists()) throw e
                ""
            }
        }
    }

    private fun RandomAccessFile.readAtMost(count: Int): String {
        val bytes = ByteArray(count)
        var used = 0
        while (used < count) {
            val read = read(bytes, used, count - used)
            if (read <= 0) break
            used += read
        }
        return String(bytes, 0, used, Charsets.UTF_8)
    }
}

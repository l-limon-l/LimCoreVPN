package com.limcore.vpn.vpn

import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon

/** Status bar icon showing the current speed: the number above, the unit below. */
object SpeedIcon {
    private const val SIZE = 96

    /** "0"/"KB", "512"/"KB", "3.4"/"MB", "12"/"MB" for bytes per second. */
    fun label(bytesPerSecond: Long): List<String> {
        val kb = bytesPerSecond / 1024.0
        return when {
            kb < 1000 -> listOf(kb.toInt().toString(), "KB")
            kb / 1024 < 10 -> listOf(String.format(java.util.Locale.US, "%.1f", kb / 1024), "MB")
            else -> listOf((kb / 1024).toInt().coerceAtMost(999).toString(), "MB")
        }
    }

    fun create(bytesPerSecond: Long): Icon {
        val (value, unit) = label(bytesPerSecond)
        val bitmap = createBitmap(SIZE, SIZE)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        paint.textSize = if (value.length <= 2) 56f else 44f
        canvas.drawText(value, SIZE / 2f, 52f, paint)
        paint.textSize = 36f
        canvas.drawText(unit, SIZE / 2f, 90f, paint)
        return Icon.createWithBitmap(bitmap)
    }
}

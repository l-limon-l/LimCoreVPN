package com.limcore.vpn.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrCodecTest {
    private val link = "vless://11111111-2222-3333-4444-555555555555@r.example.com:443?security=reality&sni=www.microsoft.com" +
        "&fp=chrome&pbk=KEY&sid=abcd&flow=xtls-rprx-vision&type=tcp#%F0%9F%87%B3%F0%9F%87%B1%20Netherlands"

    private fun render(text: String, scale: Int = 4, invert: Boolean = false): Triple<IntArray, Int, Int> {
        val matrix = QrCodec.encode(text)
        val w = matrix.width * scale
        val h = matrix.height * scale
        val pixels = IntArray(w * h) { i ->
            val dark = matrix[(i % w) / scale, (i / w) / scale] != invert
            if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        return Triple(pixels, w, h)
    }

    @Test
    fun `encoded link decodes back from pixels, also inverted`() {
        for (invert in listOf(false, true)) {
            val (pixels, w, h) = render(link, invert = invert)
            assertEquals(link, QrCodec.decodePixels(pixels, w, h))
        }
    }

    @Test
    fun `decodes a luminance plane with row padding`() {
        val (pixels, w, h) = render("https://sub.example.com/abc", scale = 5)
        val stride = w + 16
        val y = ByteArray(stride * h) { 0x80.toByte() }
        for (row in 0 until h) for (col in 0 until w) y[row * stride + col] = (pixels[row * w + col] and 0xFF).toByte()
        assertEquals("https://sub.example.com/abc", QrCodec.decodeLuminance(y, stride, w, h))
    }

    @Test
    fun `blank picture has no code`() {
        assertNull(QrCodec.decodePixels(IntArray(100 * 100) { -1 }, 100, 100))
    }
}

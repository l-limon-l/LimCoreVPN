package com.limcore.vpn.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test
    fun `splits country and white flags off names`() {
        assertEquals("🇫🇮" to "Финляндия", splitFlag("🇫🇮 Финляндия"))
        assertEquals("🇪🇺" to "⚡️Автовыбор⚡️", splitFlag("🇪🇺 ⚡️Автовыбор⚡️"))
        assertEquals(null to "🏳️ whitelist 1", splitFlag("🏳️ whitelist 1"))
    }

    @Test
    fun `keeps names without a leading flag`() {
        assertEquals(null to "⚡ Автовыбор", splitFlag("⚡ Автовыбор"))
        assertEquals(null to "Server", splitFlag("Server"))
        assertEquals(null to "🇫🇮", splitFlag("🇫🇮"))
    }

    @Test
    fun `formats sizes the Russian way`() {
        assertEquals("4,4 ТБ", formatBytes((4.4 * 1024 * 1024 * 1024 * 1024).toLong()))
        assertEquals("512 Б", formatBytes(512))
        assertEquals("1,5 МБ/с", formatSpeed(1536 * 1024))
    }
}

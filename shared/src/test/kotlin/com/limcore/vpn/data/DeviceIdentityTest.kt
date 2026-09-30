package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceIdentityTest {
    private val real = DeviceIdentity("00000000deadbeef", "Android", "16", "Pixel 9")

    @Test
    fun blankValuesKeepTheRealOnes() {
        assertEquals(real, real.overriddenBy(DeviceIdentity.NONE))
        assertEquals(real, real.overriddenBy(DeviceIdentity("  ", "", "", "")))
    }

    @Test
    fun ownValuesReplaceTheRealOnes() {
        val sent = real.overriddenBy(DeviceIdentity(" 0123456789abcdef ", "AndroidOS", "", "SM-S928B"))
        assertEquals(DeviceIdentity("0123456789abcdef", "AndroidOS", "16", "SM-S928B"), sent)
    }

    @Test
    fun randomHwidLooksLikeOurs() {
        val hwid = DeviceIdentity.randomHwid()
        assertTrue(hwid.matches(Regex("[0-9a-f]{16}")))
        assertNotEquals(hwid, DeviceIdentity.randomHwid())
    }

    @Test
    fun headerValuesMustBePrintableAscii() {
        assertTrue(DeviceIdentity.isValidValue("Galaxy S24 Ultra (SM-S928B)"))
        assertFalse(DeviceIdentity.isValidValue("Пиксель"))
        assertFalse(DeviceIdentity.isValidValue("a\nb"))
    }
}

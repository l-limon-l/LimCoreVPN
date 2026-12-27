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
        // Right-to-left names: direction marks around the flag, or the flag at the end.
        assertEquals("🇳🇱" to "هلند - 51 روز", splitFlag("\u200F🇳🇱 هلند - 51 روز"))
        assertEquals("🇳🇱" to "هلند - 51 روز", splitFlag("\u2067🇳🇱\u2069 هلند - 51 روز"))
        assertEquals("🇩🇪" to "آلمان - سرور 3", splitFlag("آلمان - سرور 3 🇩🇪\u200F"))
        assertEquals("🇫🇮" to "Финляндия", splitFlag("\uFEFF 🇫🇮 Финляндия"))
    }

    @Test
    fun `formats sizes the Russian way`() {
        assertEquals("4,4 ТБ", formatBytes((4.4 * 1024 * 1024 * 1024 * 1024).toLong()))
        assertEquals("512 Б", formatBytes(512))
        assertEquals("1,5 МБ/с", formatSpeed(1536 * 1024))
    }

    @Test fun flagBetweenCityAndNumberKeepsBothPartsAndMatchesCountry() {
        assertEquals("🇸🇪" to "Стокгольм 21", splitFlag("Стокгольм 🇸🇪 21"))
        assertEquals(true, countryMatcher("Швец")("Стокгольм 🇸🇪 21"))
        assertEquals(null to "Без флага", splitFlag("Без флага"))
    }

    @Test fun englishTrafficUsesEnglishUnitsAndDecimalPoint() {
        assertEquals("1.5 MB/s", formatSpeed(1536 * 1024, java.util.Locale.ENGLISH))
        assertEquals("0 B", formatBytes(-1, java.util.Locale.US))
        assertEquals("1,0 КБ", formatBytes(1024, java.util.Locale.forLanguageTag("ru-RU")))
    }

    @Test fun countryFilterKeepsBothFlagPositionsAndInvisibleMarks() {
        for (term in listOf("DE", "Герм", "Japan", "FI", "zz")) {
            val matches = countryMatcher(term)
            for (name in listOf("🇩🇪 DE", "Test 🇯🇵", "\uFEFF🇫🇮 8", "Test", "🇩🇪")) {
                assertEquals(matchesCountry(name, term), matches(name))
            }
        }
    }
}

package com.limcore.vpn.ui

import org.junit.Assert.*
import org.junit.Test

class CountryFilterTest {
    @Test fun flagCanAppearAtEitherEnd() {
        assertTrue(matchesCountry("🇩🇪 Frankfurt", "Герман"))
        assertTrue(matchesCountry("Frankfurt 🇩🇪", "Germany"))
        assertTrue(matchesCountry("🇫🇮 Helsinki", "FI"))
        assertFalse(matchesCountry("Frankfurt", "Germany"))
    }
}

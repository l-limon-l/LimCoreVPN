package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateSourcesTest {
    @Test
    fun releasesComeFromTheSiteOnly() {
        // GitHub keeps only the bridge release; new versions are on limcore.org.
        assertEquals(listOf("https://limcore.org/updates/android/"), AppUpdater.BASES)
        assertEquals(listOf("https://limcore.org/updates/android-beta/"), AppUpdater.BETA_BASES)
        assertEquals(listOf("https://limcore.org/updates/promo/"), Promo.BASES)
    }
}

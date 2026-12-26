package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateSourcesTest {
    @Test
    fun releasesComeFromTheSiteOnly() {
        // GitHub keeps only the bridge release; new versions are on limcore.cc.
        assertEquals(listOf("https://limcore.cc/updates/android/"), AppUpdater.BASES)
        assertEquals(listOf("https://limcore.cc/updates/android-beta/"), AppUpdater.BETA_BASES)
        assertEquals(listOf("https://limcore.cc/updates/promo/"), Promo.BASES)
    }
}

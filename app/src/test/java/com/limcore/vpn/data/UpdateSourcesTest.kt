package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSourcesTest {
    @Test
    fun theSiteComesFirstAndGitHubStaysTheFallback() {
        assertEquals("https://limcore.org/updates/android/", AppUpdater.BASES.first())
        assertEquals("https://limcore.org/updates/promo/", Promo.BASES.first())
        assertTrue(AppUpdater.BASES.drop(1).all { "github" in it && AppUpdater.REPOSITORY in it })
        assertTrue(Promo.BASES.drop(1).all { "github" in it && Promo.REPOSITORY in it })
        // Paths are appended to each base as they are: every base ends with a slash.
        assertTrue((AppUpdater.BASES + Promo.BASES).all { it.startsWith("https://") && it.endsWith("/") })
    }
}

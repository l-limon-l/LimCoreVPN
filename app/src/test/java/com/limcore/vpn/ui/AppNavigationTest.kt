package com.limcore.vpn.ui

import com.limcore.vpn.ui.settings.SettingsRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class AppNavigationTest {
    @Test fun `opening settings from servers enters from below and returning enters from above`() {
        assertEquals(NavigationMotion.UP, navigationMotion(AppSection.SERVERS, AppSection.SETTINGS, 0, 1))
        assertEquals(NavigationMotion.DOWN, navigationMotion(AppSection.SETTINGS, AppSection.SERVERS, 1, 0))
    }

    @Test fun `rail order controls direction even when both pages have the same depth`() {
        assertEquals(NavigationMotion.UP, navigationMotion(AppSection.STATISTICS, AppSection.LOGS, 2, 2))
        assertEquals(NavigationMotion.DOWN, navigationMotion(AppSection.LOGS, AppSection.STATISTICS, 2, 2))
    }

    @Test fun `nested settings retain horizontal forward and back navigation`() {
        assertEquals(AppSection.SETTINGS, mainSection(SettingsRoute.INTERFACE))
        assertEquals(NavigationMotion.FORWARD, navigationMotion(mainSection(SettingsRoute.MAIN), mainSection(SettingsRoute.INTERFACE), 1, 2))
        assertEquals(NavigationMotion.BACKWARD, navigationMotion(mainSection(SettingsRoute.INTERFACE), mainSection(SettingsRoute.MAIN), 2, 1))
    }

    @Test fun `every rail item opens the section that is highlighted`() {
        AppSection.entries.forEach { section -> assertEquals(section, mainSection(section.settingsRoute())) }
    }
}

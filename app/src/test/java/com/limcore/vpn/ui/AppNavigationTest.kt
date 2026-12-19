package com.limcore.vpn.ui

import com.limcore.vpn.ui.settings.SettingsRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class AppNavigationTest {
    @Test fun `opening settings from servers enters from below and returning enters from above`() {
        assertEquals(NavigationMotion.UP, navigationMotion(AppSection.SERVERS, AppSection.SETTINGS, 0, 1, useRailTransitions = true))
        assertEquals(NavigationMotion.DOWN, navigationMotion(AppSection.SETTINGS, AppSection.SERVERS, 1, 0, useRailTransitions = true))
    }

    @Test fun `rail order controls direction even when both pages have the same depth`() {
        assertEquals(NavigationMotion.UP, navigationMotion(AppSection.STATISTICS, AppSection.ABOUT, 2, 2, useRailTransitions = true))
        assertEquals(NavigationMotion.DOWN, navigationMotion(AppSection.ABOUT, AppSection.STATISTICS, 2, 2, useRailTransitions = true))
    }

    @Test fun `nested settings retain horizontal forward and back navigation`() {
        assertEquals(AppSection.SETTINGS, mainSection(SettingsRoute.INTERFACE))
        assertEquals(NavigationMotion.FORWARD, navigationMotion(mainSection(SettingsRoute.MAIN), mainSection(SettingsRoute.INTERFACE), 1, 2, useRailTransitions = true))
        assertEquals(NavigationMotion.BACKWARD, navigationMotion(mainSection(SettingsRoute.INTERFACE), mainSection(SettingsRoute.MAIN), 2, 1, useRailTransitions = true))
    }

    @Test fun `every rail item opens the section that is highlighted`() {
        AppSection.entries.forEach { section -> assertEquals(section, mainSection(section.settingsRoute())) }
    }

    @Test fun `portrait keeps the original horizontal settings and return transitions`() {
        assertEquals(NavigationMotion.FORWARD,
            navigationMotion(AppSection.SERVERS, AppSection.SETTINGS, 0, 1, useRailTransitions = false))
        assertEquals(NavigationMotion.BACKWARD,
            navigationMotion(AppSection.SETTINGS, AppSection.SERVERS, 1, 0, useRailTransitions = false))
    }

    @Test fun `portrait ignores rail order and retains the original same depth direction`() {
        assertEquals(NavigationMotion.BACKWARD,
            navigationMotion(AppSection.STATISTICS, AppSection.ABOUT, 2, 2, useRailTransitions = false))
        assertEquals(NavigationMotion.BACKWARD,
            navigationMotion(AppSection.ABOUT, AppSection.STATISTICS, 2, 2, useRailTransitions = false))
    }
    @Test fun `landscape retains its existing same section transition rule`() {
        assertEquals(NavigationMotion.FORWARD,
            navigationMotion(AppSection.SETTINGS, AppSection.SETTINGS, 2, 2, useRailTransitions = true))
    }

}

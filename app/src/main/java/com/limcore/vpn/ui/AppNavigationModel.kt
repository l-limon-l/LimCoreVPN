package com.limcore.vpn.ui

import com.limcore.vpn.ui.settings.SettingsRoute

/** The visible order in the navigation rail, independently of nested page depth. */
enum class AppSection { SERVERS, SETTINGS, STATISTICS, LOGS, ABOUT }
enum class NavigationMotion { UP, DOWN, FORWARD, BACKWARD }
enum class AppAddAction { SUBSCRIPTION, CLIPBOARD, QR, MANUAL, CONFIG, FILE, RECEIVE, GROUP }

fun mainSection(route: SettingsRoute?): AppSection = when (route) {
    null, SettingsRoute.APP_TRAFFIC -> AppSection.SERVERS
    SettingsRoute.STATISTICS -> AppSection.STATISTICS
    SettingsRoute.LOGS -> AppSection.LOGS
    SettingsRoute.ABOUT -> AppSection.ABOUT
    else -> AppSection.SETTINGS
}

fun AppSection.settingsRoute(): SettingsRoute? = when (this) {
    AppSection.SERVERS -> null
    AppSection.SETTINGS -> SettingsRoute.MAIN
    AppSection.STATISTICS -> SettingsRoute.STATISTICS
    AppSection.LOGS -> SettingsRoute.LOGS
    AppSection.ABOUT -> SettingsRoute.ABOUT
}

fun navigationMotion(
    from: AppSection, to: AppSection, fromDepth: Int, toDepth: Int, useRailTransitions: Boolean,
): NavigationMotion {
    // Preserve the original phone transition rule, including equal-depth navigation.
    if (!useRailTransitions) {
        return if (toDepth > fromDepth) NavigationMotion.FORWARD else NavigationMotion.BACKWARD
    }
    return when {
        to.ordinal > from.ordinal -> NavigationMotion.UP
        to.ordinal < from.ordinal -> NavigationMotion.DOWN
        toDepth >= fromDepth -> NavigationMotion.FORWARD
        else -> NavigationMotion.BACKWARD
    }
}

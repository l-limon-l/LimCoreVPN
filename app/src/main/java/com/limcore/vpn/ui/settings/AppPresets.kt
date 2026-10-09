package com.limcore.vpn.ui.settings

/** Package groups for quick selection in the per-app proxy list (Russian apps: [com.limcore.vpn.data.RussianApps]). */
object AppPresets {
    fun isGoogle(packageName: String) =
        packageName.startsWith("com.google.") || packageName == "com.android.vending" ||
            packageName == "com.android.chrome"
}

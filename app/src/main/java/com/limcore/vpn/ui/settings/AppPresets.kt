package com.limcore.vpn.ui.settings

/** Package groups for quick selection in the per-app proxy list. */
object AppPresets {
    fun isGoogle(packageName: String) =
        packageName.startsWith("com.google.") || packageName == "com.android.vending" ||
            packageName == "com.android.chrome"

    /**
     * Russian apps (banks, government services, VK, Yandex, marketplaces, carriers, MAX…)
     * that are known to check for VPNs or report the device's network; usually bypassed.
     */
    fun isRussianTracking(packageName: String) =
        RU_PREFIXES.any { packageName.startsWith(it) } || packageName in RU_PACKAGES

    private val RU_PREFIXES = listOf(
        "ru.sberbank", "ru.sberbankmobile", "ru.vtb24.", "ru.vtb.", "ru.alfabank.", "com.idamob.tinkoff.",
        "ru.tinkoff.", "ru.tbank.", "ru.raiffeisen", "ru.gazprombank.", "ru.psbank.", "ru.rosbank.",
        "ru.mkb.", "ru.pochta.", "ru.gosuslugi.", "ru.rostel", "ru.mos.", "ru.mosreg.", "ru.nalog.",
        "ru.fns.", "ru.pfr.", "ru.sfr.", "com.vkontakte.", "com.vk.", "ru.vk.", "ru.ok.", "ru.mail.",
        "ru.yandex.", "com.yandex.", "ru.kinopoisk", "ru.ozon.", "com.wildberries.", "com.avito.",
        "ru.dublgis.", "ru.mts.", "ru.megafon.", "ru.beeline.", "ru.tele2.", "ru.rutube.",
        "ru.oneme.", "ru.max.", "ru.hh.", "ru.lenta.", "ru.magnit.", "ru.pyaterochka", "ru.x5.",
        "ru.kfc.", "ru.burgerking.", "ru.cian.", "ru.rzd.", "ru.aeroflot.", "ru.mvideo.", "ru.dns_shop.",
        "ru.sbermarket.", "ru.samokat.", "ru.delivery.", "ru.foodfox.", "ru.infolink.", "ru.tii.",
    )

    private val RU_PACKAGES = setOf(
        "com.mts.mymts", "com.megafon.mlk", "ru.rustore.app",
    )
}

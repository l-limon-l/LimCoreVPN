package com.limcore.vpn.data

import android.content.Context
import com.limcore.vpn.vpn.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** presets/ru-apps.json beside the app's releases on limcore.org: extends the built-in list without a release. */
@Serializable
data class RussianAppList(val prefixes: List<String> = emptyList(), val packages: List<String> = emptyList())

/** An installed app that looks Russian but isn't on the list yet. */
/**
 * Russian apps (banks, government services, VK, Yandex, marketplaces, carriers, MAX…) that
 * check for VPNs and may report what they see. Bypassed, they see the home IP instead of the
 * server's exit IP, so they have no server address to report.
 *
 * The list is built in and extended by presets/ru-apps.json on limcore.org; nothing leaves the
 * device (the suggestions once sent to a Google Form were removed in 2.3.44).
 */
class RussianApps(private val context: Context, private val settings: AppSettings, private val updater: AppUpdater) {
    private val cache = File(context.filesDir, "ru-apps.json")
    private val _remote = MutableStateFlow(load())
    val remote: StateFlow<RussianAppList> = _remote.asStateFlow()

    /**
     * The default: per-app proxy in "bypass" with the Russian apps on the device, so they see the home
     * IP from the first connection. Set once (on an untouched per-app setting); afterwards Russian apps
     * installed later join while the mode is "bypass". An app the user took off the list stays off.
     */
    suspend fun applyDefaults() = withContext(Dispatchers.IO) {
        val installed = runCatching { context.packageManager.getInstalledApplications(0).map { it.packageName } }.getOrDefault(emptyList())
        val russian = installed.filter { isRussian(it) }.toSet()
        if (!settings.ruAppsDefaultApplied.value) {
            if (settings.perAppMode.value == PerAppMode.OFF && settings.perAppPackages.value.isEmpty() && russian.isNotEmpty()) {
                settings.perAppMode.set(PerAppMode.BYPASS)
            }
            settings.ruAppsDefaultApplied.set(true)
        }
        val known = settings.ruAppsAutoAdded.value
        val fresh = russian - known
        if (fresh.isNotEmpty() && settings.perAppMode.value == PerAppMode.BYPASS) {
            settings.perAppPackages.set(settings.perAppPackages.value + fresh)
            AppLog.i("per-app bypass: added ${fresh.size} Russian app(s)")
        }
        settings.ruAppsAutoAdded.set(known + russian)
    }

    fun isRussian(packageName: String, list: RussianAppList = _remote.value) =
        BUILT_IN_PREFIXES.any { matches(packageName, it) } || packageName in BUILT_IN_PACKAGES ||
            list.prefixes.any { matches(packageName, it) } || packageName in list.packages

    /** "ru.burgerking." covers ru.burgerking.app and ru.burgerking itself. */
    private fun matches(packageName: String, prefix: String) =
        packageName.startsWith(prefix) || packageName == prefix.removeSuffix(".")

    /**
     * Fetches the current list from the releases repository; keeps the cached one on failure.
     * Off the main thread: callers are screens, and Android forbids network I/O there.
     */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, "ru-apps.json")
        runCatching {
            updater.fetch(REMOTE_PATH, file, TIMEOUT_MS) {}
            val list = json.decodeFromString(RussianAppList.serializer(), file.readText())
            file.copyTo(cache, overwrite = true)
            _remote.value = list
            AppLog.i("russian apps list: ${list.prefixes.size} prefixes, ${list.packages.size} packages")
        }.onFailure { AppLog.e("russian apps list not updated", it) }
    }

    private fun load(): RussianAppList =
        runCatching { json.decodeFromString(RussianAppList.serializer(), cache.readText()) }.getOrDefault(RussianAppList())

    companion object {
        private const val REMOTE_PATH = "presets/ru-apps.json"
        private const val TIMEOUT_MS = 20_000
        private val json = Json { ignoreUnknownKeys = true }

        private val BUILT_IN_PREFIXES = listOf(
            // Banks and payments
            "ru.sberbank", "ru.sberbankmobile", "ru.sber.", "ru.vtb24.", "ru.vtb.", "ru.alfabank.",
            "com.idamob.tinkoff.", "ru.tinkoff.", "ru.tbank.", "ru.raiffeisen", "ru.gazprombank.", "ru.psbank.",
            "ru.rosbank.", "ru.mkb.", "ru.pochtabank.", "ru.sovcombank.", "ru.sovcomcard.", "ru.rshb.",
            "ru.uralsib.", "ru.akbars.", "com.openbank", "ru.nspk.", "ru.yoo.", "ru.yoomoney.", "ru.mw.",
            "ru.ozon.fintech", "ru.mtsbank.", "ru.domclick.",
            // Government and city services
            "ru.gosuslugi.", "ru.rostel", "ru.mos.", "ru.mosreg.", "ru.nalog.", "ru.fns.", "ru.pfr.", "ru.sfr.",
            "ru.pochta.", "com.octopod.russianpost.", "ru.emias.", "ru.gibdd.",
            // VK, Mail.ru, Yandex, MAX
            "com.vkontakte.", "com.vk.", "ru.vk.", "ru.ok.", "ru.mail.", "ru.yandex.", "com.yandex.",
            "ru.kinopoisk", "ru.zen.", "ru.oneme.", "ru.max.", "ru.rutube.", "com.zvooq.", "ru.more.play",
            "ru.ivi.", "ru.start.", "ru.wink.", "ru.rt.",
            // Marketplaces, delivery, services
            "ru.ozon.", "com.wildberries.", "com.avito.", "ru.avito.", "ru.sbermegamarket", "ru.megamarket.",
            "ru.lamoda.", "com.lamoda.", "ru.instamart", "ru.sbermarket.", "ru.samokat.", "ru.delivery.",
            "ru.foodfox.", "ru.lenta.", "ru.magnit.", "ru.pyaterochka", "ru.x5.", "ru.perekrestok.", "ru.vkusvill.",
            "ru.mvideo.", "ru.dns_shop.", "ru.eldorado.", "ru.citilink.", "ru.dublgis.", "ru.hh.", "ru.cian.",
            "ru.rzd.", "ru.aeroflot.", "ru.tutu.", "ru.kfc.", "ru.burgerking.", "ru.infolink.", "ru.tii.",
            // Carriers
            "ru.mts.", "ru.megafon.", "ru.beeline.", "ru.tele2.", "ru.t2.", "com.yota.",
        )

        private val BUILT_IN_PACKAGES = setOf("com.mts.mymts", "com.megafon.mlk", "ru.rustore.app")
    }
}

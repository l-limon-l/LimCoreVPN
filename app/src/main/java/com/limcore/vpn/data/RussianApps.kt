package com.limcore.vpn.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import com.limcore.vpn.BuildConfig
import com.limcore.vpn.vpn.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import libcore.Libcore
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/** presets/ru-apps.json beside the app's releases (limcore.org, then GitHub): extends the built-in list without a release. */
@Serializable
data class RussianAppList(val prefixes: List<String> = emptyList(), val packages: List<String> = emptyList())

/** An installed app that looks Russian but isn't on the list yet. */
data class AppSuggestion(val packageName: String, val label: String, val installer: String)

/**
 * Russian apps (banks, government services, VK, Yandex, marketplaces, carriers, MAX…) that
 * check for VPNs and may report what they see. Bypassed, they see the home IP instead of the
 * server's exit IP, so they have no server address to report.
 *
 * The list is built in, extended by presets/ru-apps.json from the releases repository, and
 * grown from suggestions: apps that look Russian on the device (installed from RuStore,
 * Cyrillic name, ru.* package) are offered to the user, and only with their consent their
 * package, name and installer go to a Google Form. Nothing else leaves the device.
 */
class RussianApps(private val context: Context, private val settings: AppSettings, private val updater: AppUpdater) {
    private val cache = File(context.filesDir, "ru-apps.json")
    private val _remote = MutableStateFlow(load())
    val remote: StateFlow<RussianAppList> = _remote.asStateFlow()

    init {
        // After an update (new list, better matching) apps that weren't sent are offered again.
        if (settings.ruAppsSuggestedVersion.value != BuildConfig.VERSION_CODE) {
            settings.ruAppsSuggested.set(emptySet())
            settings.ruAppsSuggestedVersion.set(BuildConfig.VERSION_CODE)
        }
    }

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

    /**
     * Installed user apps that look Russian, aren't on the list and weren't suggested before.
     * The name is read in English: a phone set to Russian shows "Календарь" for Google's
     * calendar too, while an app with no English name is most likely Russian.
     */
    suspend fun suggestions(): List<AppSuggestion> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val done = settings.ruAppsSuggested.value
        pm.getInstalledApplications(0)
            .asSequence()
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != context.packageName }
            .filter { it.packageName !in done && it.packageName !in NEVER_SUGGESTED && !isRussian(it.packageName) }
            .filter { info -> VENDOR_PREFIXES.none { info.packageName.startsWith(it) } }
            .map { AppSuggestion(it.packageName, englishLabel(pm, it), installerOf(pm, it.packageName)) }
            .filter { it.installer in RU_STORES || CYRILLIC.containsMatchIn(it.label) || it.packageName.startsWith("ru.") }
            .sortedBy { it.label.lowercase() }
            .take(MAX_SUGGESTIONS)
            .toList()
    }

    /** Sends [apps] to the form (through the VPN when it's on); returns how many were sent. */
    suspend fun send(apps: List<AppSuggestion>): Int = withContext(Dispatchers.IO) {
        var sent = 0
        for (app in apps) {
            val body = listOf(
                FIELD_PACKAGE to app.packageName,
                FIELD_LABEL to app.label,
                FIELD_INSTALLER to app.installer,
            ).joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
            val ok = runCatching {
                if (Libcore.isRunning()) {
                    runInterruptible { Libcore.postForm(FORM_URL, body, TIMEOUT_MS) } in 200..399
                } else {
                    runInterruptible { postDirect(body) }
                }
            }.getOrDefault(false)
            if (ok) sent++
        }
        markSuggested(apps)
        sent
    }

    /** Not offered again, whether sent or declined. */
    fun markSuggested(apps: List<AppSuggestion>) {
        settings.ruAppsSuggested.set(settings.ruAppsSuggested.value + apps.map { it.packageName })
    }

    private fun postDirect(body: String): Boolean {
        val connection = URI(FORM_URL).toURL().openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.outputStream.use { it.write(body.toByteArray()) }
            connection.responseCode in 200..399
        } finally {
            connection.disconnect()
        }
    }

    private fun load(): RussianAppList =
        runCatching { json.decodeFromString(RussianAppList.serializer(), cache.readText()) }.getOrDefault(RussianAppList())

    private fun englishLabel(pm: PackageManager, info: ApplicationInfo): String = runCatching {
        if (info.labelRes == 0) return@runCatching null
        val config = Configuration().apply { setLocale(Locale.ENGLISH) }
        context.createPackageContext(info.packageName, 0).createConfigurationContext(config)
            .resources.getText(info.labelRes).toString()
    }.getOrNull() ?: info.loadLabel(pm).toString()

    private fun installerOf(pm: PackageManager, packageName: String): String = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pm.getInstallSourceInfo(packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            pm.getInstallerPackageName(packageName)
        }
    }.getOrNull().orEmpty()

    companion object {
        private const val REMOTE_PATH = "presets/ru-apps.json"
        private const val TIMEOUT_MS = 20_000
        private const val MAX_SUGGESTIONS = 200
        private const val FORM_URL =
            "https://docs.google.com/forms/d/e/1FAIpQLSc6Dx0NRcfeKlE1cAlwSu_a00YJcyMjtYdKYrQS_mWg6L9G6Q/formResponse"
        private const val FIELD_PACKAGE = "entry.1238776278"
        private const val FIELD_LABEL = "entry.677429354"
        private const val FIELD_INSTALLER = "entry.1531734849"
        private val CYRILLIC = Regex("\\p{IsCyrillic}")

        /** Phone makers' and Google's own apps: never Russian, whatever the name. */
        private val VENDOR_PREFIXES = listOf(
            "com.google.", "com.android.", "android.", "com.samsung.", "com.sec.", "com.miui.", "com.xiaomi.",
            "com.mi.", "com.huawei.", "com.hihonor.", "com.honor.", "com.oneplus.", "com.oppo.", "com.coloros.",
            "com.heytap.", "com.realme.", "com.vivo.", "com.motorola.", "com.sonymobile.", "com.asus.",
            "com.nothing.", "com.microsoft.", "com.facebook.", "com.whatsapp", "com.instagram.",
        )

        /**
         * Russian-looking apps that must stay in the tunnel: they don't leak the IP, and
         * bypassed they break under mobile whitelists.
         */
        private val NEVER_SUGGESTED = setOf("com.tsybulskiy.sinarai.domofon")

        /** RuStore. */
        private val RU_STORES = setOf("ru.vk.store")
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

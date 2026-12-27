package com.limcore.vpn

import android.app.Application
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AppTelemetry
import com.limcore.vpn.data.AppUpdater
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.ErrorReports
import com.limcore.vpn.data.GeoFiles
import com.limcore.vpn.data.Platform
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.Promo
import com.limcore.vpn.data.RoutingManager
import com.limcore.vpn.data.RussianApps
import com.limcore.vpn.data.SharedPreferencesStore
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.data.TrafficStats
import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.telemetry.Delivery
import com.limcore.vpn.telemetry.Telemetry
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.Ipv4Routes
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.ToggleWidget
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.xray.LocalInbound
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

class LimCoreApp : Application() {

    /** Subscriptions whose provider sent subscriptions-expand-now: the home screen opens them. */
    val expandRequests = MutableSharedFlow<String>(extraBufferCapacity = 8)

    val profilesReady = MutableStateFlow(false)
    lateinit var repository: ProfileRepository
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var stats: TrafficStats
        private set

    lateinit var updater: AppUpdater
        private set
    lateinit var russianApps: RussianApps
        private set
    lateinit var promo: Promo
        private set
    lateinit var telemetry: Telemetry
        private set

    /** A crash report from the last run waiting for the user's answer (error reports set to "Ask"). */
    val pendingCrash = MutableStateFlow<String?>(null)

    /** How Settings shape server configs (shared with the desktop app). */
    lateinit var options: ConnectionOptions

    /** Routing profiles per owner (Settings → Routing rules, each subscription's «Маршрутизация»). */
    lateinit var routing: RoutingManager
        internal set

    /** Minutes the system clock is off from subscription servers' time; 0 while it's right. */
    val clockSkewMinutes = MutableStateFlow(0)

    /** Work that outlives screens (geo file downloads). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // The crash screen's process shows a report and nothing else.
        if (CrashReporter.isCrashProcess()) return
        CrashReporter.install(this)
        Platform.appVersion = BuildConfig.VERSION_NAME
        AppLog.init(this)
        settings = AppSettings(this)
        stats = TrafficStats(File(filesDir, "traffic.json"))
        updater = AppUpdater(this, settings)
        russianApps = RussianApps(this, settings, updater)
        promo = Promo(this, updater)
        repository = ProfileRepository(File(filesDir, "profiles.json"), SubscriptionFetcher(this).also { fetcher ->
            // Over 3 minutes off: VMess and REALITY refuse the client; the main screen says so.
            fetcher.onServerClock = { skew -> clockSkewMinutes.value = if (abs(skew) > 180) (abs(skew) / 60).toInt() else 0 }
        }, selection = SharedPreferencesStore(getSharedPreferences("profile_selection", MODE_PRIVATE)),
            dispatchWrite = { write ->
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                    scope.launch {
                        runCatching { write() }.onFailure { AppLog.e("save profiles", it) }
                    }
                } else write()
            })
        repository.onProviderHeaders = ::applyProviderHeaders
        scope.launch {
            val profiles = repository.data
            profilesReady.value = true
            profiles.collectLatest {
                withContext(Dispatchers.Main) { ToggleWidget.refresh(this@LimCoreApp) }
            }
        }
        options = ConnectionOptions(settings, repository)
        setUpRouting()
        observePresetNetworks()
        repository.defaults = options::subscriptionDefaults
        migrateBypassLan()
        // A provider's subscriptions-collapse: 0 could turn collapsing off; it's the user's choice now.
        if (!settings.collapseReset.value) {
            settings.subscriptionsCollapse.set(true)
            settings.collapseReset.set(true)
        }
        settings.migratePingResult()
        settings.migrateAdvancedSettings()
        telemetry = AppTelemetry(this, settings)
        scope.launch {
            settings.telemetryErrors.state.collect {
                runCatching { telemetry.discardUnapproved() }.onFailure { AppLog.e("updating report queue", it) }
            }
        }
        scope.launch {
            handleCrash()
            pingTelemetry()
        }
        SubscriptionUpdater.schedule(this)
    }

    /** The daily usage ping (if due) and reports that waited for the network. */
    fun pingTelemetry() {
        val mode = when {
            proxyMode -> "proxy"
            settings.xrayTun.value -> "xray-tun"
            else -> "vpn"
        }
        runCatching { telemetry.pingIfDue(mode) }.onFailure { AppLog.e("telemetry", it) }
    }

    /** A crash of the last run: sent, dropped or offered to the user, as Settings say. */
    private fun handleCrash() {
        if (!telemetry.enabled) return
        val file = CrashReporter.pending(this)
        val report = runCatching { file.readText() }.getOrNull() ?: return
        when (settings.telemetryErrors.value) {
            ErrorReports.ALWAYS -> sendCrash(report, userChose = false)
            ErrorReports.NEVER -> file.delete()
            ErrorReports.ASK -> pendingCrash.value = report
        }
    }

    /** Sends [report] (the user agreed or always does) with the end of the app log. */
    fun sendCrash(report: String, userChose: Boolean = true) {
        if (userChose && !pendingCrash.compareAndSet(report, null)) return
        val delivery = runCatching {
            telemetry.reportCrash(report, log = AppLog.tail(AppLog.appLog, 32 * 1024), userChose = userChose)
        }.getOrDefault(Delivery.FAILED)
        if (delivery == Delivery.SENT || delivery == Delivery.QUEUED) CrashReporter.clearPending(this, report)
        if (userChose) scope.launch(Dispatchers.Main) {
            android.widget.Toast.makeText(withAppLanguage(), delivery.messageResource(), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun declineCrash() {
        CrashReporter.pending(this).delete()
        pendingCrash.value = null
    }
}

/**
 * routing.json (moving the older global profiles of settings "routing" into the owners once),
 * geo downloads into each profile's folder, toasts for failed downloads, and owners dropped
 * with their subscriptions.
 */
private fun LimCoreApp.setUpRouting() {
    routing = RoutingManager(File(filesDir, "routing.json"), repository, scope) { GeoFiles.dir(this, it) }.apply {
        downloader = { profile, dir, progress -> GeoFiles.download(this@setUpRouting, profile, dir, settings.geoUserAgent.value, progress) }
        log = { AppLog.i(it) }
        load(settings.routing.value)
    }
    options.routing = routing
    scope.launch {
        routing.events.collect { event ->
            if (event is RoutingManager.Event.GeoFailed) {
                val text = withAppLanguage().getString(R.string.rt_geo_failed, event.profileName)
                withContext(Dispatchers.Main) { android.widget.Toast.makeText(this@setUpRouting, text, android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
    }
    scope.launch {
        routing.checkGeoFiles()
        repository.data.map { it.subscriptions }.distinctUntilChanged().collectLatest { routing.prune() }
    }
}

/** "Bypass LAN" became Happ's "Add private" of the excluded routes: move its networks there. */
private fun LimCoreApp.migrateBypassLan() {
    if (!settings.bypassLan.value) return
    val current = settings.excludedRoutes.value.lines().map { it.trim() }.filter { it.isNotEmpty() }
    settings.excludedRoutes.set((current + Ipv4Routes.LAN.map { it.toString() }).distinct().joinToString("\n"))
    settings.bypassLan.set(false)
}

/** App-wide settings and the routing profile a provider sends with a subscription. */
private fun LimCoreApp.applyProviderHeaders(subscription: Subscription, meta: SubscriptionMeta, firstDownload: Boolean) {
    val tunnelChanged = options.applyProviderHeaders(subscription, meta, firstDownload)
    if (meta.expandNow) expandRequests.tryEmit(subscription.id)
    if (tunnelChanged && VpnController.statusFlow.value.state == VpnState.CONNECTED) {
        AppLog.i("provider settings changed, reconnecting")
        // Can be refused while the app is in the background; the change then applies on the next connect.
        runCatching { LimVpnService.start(this) }.onFailure { AppLog.e("reconnect", it) }
    }
}

/** Options from Settings applied on top of every server config (see [ConnectionOptions.configTweaks]). */
fun LimCoreApp.configTweaks(profile: Profile? = null, forDelayTest: Boolean = false) =
    options.configTweaks(profile, forDelayTest)

val LimCoreApp.proxyMode: Boolean get() = options.proxyMode

/** The main inbound in proxy-only mode: the SOCKS port and authorization from Settings → Inbounds. */
fun LimCoreApp.proxyModeInbound(profile: Profile?): LocalInbound.Proxy = options.proxyModeInbound(profile)

/** Whether connecting still needs the user's VPN consent (never in proxy-only mode). */
fun android.content.Context.needsVpnConsent(): Boolean = !app.proxyMode && android.net.VpnService.prepare(this) != null

/** Credentials of the "auto" authorization mode, generated on first use and kept. */
fun LimCoreApp.autoProxyCredentials(): Pair<String, String> = options.autoProxyCredentials()

val android.content.Context.app: LimCoreApp
    get() = applicationContext as LimCoreApp

package com.limcore.vpn

import android.app.Application
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AppUpdater
import com.limcore.vpn.data.RussianApps
import com.limcore.vpn.data.DeviceIdentity
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.GeoFiles
import com.limcore.vpn.data.ProviderHeaders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.limcore.vpn.data.RoutingProfile
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionDefaults
import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.vpn.Ipv4Routes
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.data.TrafficStats
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.LocalInbound
import com.limcore.vpn.xray.LocalProxy
import com.limcore.vpn.data.ConnectionMode
import com.limcore.vpn.xray.ProxyInbound
import com.limcore.vpn.xray.XrayConfigBuilder
import com.limcore.vpn.data.InboundAuth
import java.io.File

class LimCoreApp : Application() {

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

    /** Work that outlives screens (geo file downloads). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        settings = AppSettings(this)
        stats = TrafficStats(File(filesDir, "traffic.json"))
        updater = AppUpdater(this, settings)
        russianApps = RussianApps(this, settings, updater)
        scope.launch { russianApps.refresh() }
        repository = ProfileRepository(File(filesDir, "profiles.json"), SubscriptionFetcher(this))
        repository.onProviderHeaders = ::applyProviderHeaders
        repository.defaults = {
            SubscriptionDefaults(
                sendHwid = settings.subscriptionSendHwid.value,
                device = DeviceIdentity(
                    settings.deviceHwid.value,
                    settings.deviceOs.value,
                    settings.deviceOsVersion.value,
                    settings.deviceModel.value,
                ),
                timeoutSeconds = settings.subscriptionTimeoutSeconds.value,
                sort = settings.subscriptionSort.value,
                rejectDuplicates = settings.rejectDuplicates.value,
            )
        }
        migrateBypassLan()
        // A provider's subscriptions-collapse: 0 could turn collapsing off; it's the user's choice now.
        if (!settings.collapseReset.value) {
            settings.subscriptionsCollapse.set(true)
            settings.collapseReset.set(true)
        }
        // Earlier builds applied a provider's ping-result on every update; "Time" is the default.
        if (!settings.pingResultReset.value) {
            settings.pingResult.set(com.limcore.vpn.data.PingResult.TIME)
            settings.pingResultReset.set(true)
        }
        SubscriptionUpdater.schedule(this)
    }
}

/**
 * Imports a routing profile (Happ's routing/add payload, base64 or JSON); a profile with
 * the same name is replaced. [activate] makes it the active one. Null if unreadable.
 */
fun LimCoreApp.addRoutingProfile(payload: String, activate: Boolean): RoutingProfile? {
    val imported = RoutingProfile.import(payload) ?: return null
    val state = settings.routing.value
    val same = state.profiles.firstOrNull { it.name == imported.name }
    val profile = if (same != null) imported.copy(id = same.id) else imported
    settings.routing.set(
        state.copy(
            profiles = state.profiles.filterNot { it.id == profile.id } + profile,
            activeId = if (activate) profile.id else state.activeId,
        ),
    )
    fetchGeoFiles(profile)
    return profile
}

/** Downloads a routing profile's own geo files in the background (if it has any). */
fun LimCoreApp.fetchGeoFiles(profile: RoutingProfile) {
    if (!profile.hasGeoFiles) return
    scope.launch {
        runCatching { GeoFiles.download(this@fetchGeoFiles, profile, settings.geoUserAgent.value) }
            .onFailure { AppLog.e("geo files of ${profile.name}", it) }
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
    // Like Happ, app-wide settings from a provider are taken when the subscription is added;
    // later updates don't override what the user changed since.
    var tunnelChanged = firstDownload && ProviderHeaders.applyAppSettings(settings, meta.headers)
    val routing = meta.routing?.let { RoutingProfile.import(it.substringAfter("routing/onadd/", it)) }
    if (routing != null) {
        val state = settings.routing.value
        val same = state.profiles.firstOrNull { it.name == routing.name }
        val profile = if (same != null) routing.copy(id = same.id) else routing
        if (same != profile) {
            settings.routing.set(state.copy(profiles = state.profiles.filterNot { it.id == profile.id } + profile))
            fetchGeoFiles(profile)
            tunnelChanged = true
        }
        if (subscription.routingProfileId != profile.id) {
            repository.updateSubscription(subscription.id) { it.copy(routingProfileId = profile.id) }
            tunnelChanged = true
        }
    }
    if (tunnelChanged && VpnController.statusFlow.value.state == VpnState.CONNECTED) {
        AppLog.i("provider settings changed, reconnecting")
        // Can be refused while the app is in the background; the change then applies on the next connect.
        runCatching { LimVpnService.start(this) }.onFailure { AppLog.e("reconnect", it) }
    }
}

/**
 * Options from Settings applied on top of every server config. Delay tests run a second
 * core next to the connection, so they get no local proxy (its ports are taken) and no
 * routing profile (they measure the server itself). A subscription can turn routing off
 * or pick its own profile for its servers.
 */
fun LimCoreApp.configTweaks(profile: Profile? = null, forDelayTest: Boolean = false) = ConfigTweaks(
    fragment = settings.fragment.value,
    mux = settings.mux.value,
    sniffing = forDelayTest || settings.sniffing.value,
    localDnsPort = if (!forDelayTest && settings.localDns.value) settings.localDnsPort.value else null,
    routing = if (forDelayTest) null else routingFor(profile)?.forServer(profile),
    localProxy = if (forDelayTest) {
        null
    } else {
        // In proxy-only mode the SOCKS inbound is the core's main inbound (see proxyModeInbound).
        localProxy(profile)?.let { proxy -> if (proxyMode) proxy.copy(socks = null).takeIf { it.http != null } else proxy }
    },
)

val LimCoreApp.proxyMode: Boolean get() = settings.connectionMode.value == ConnectionMode.PROXY

/** The main inbound in proxy-only mode: the SOCKS port and authorization from Settings → Inbounds. */
fun LimCoreApp.proxyModeInbound(profile: Profile?): LocalInbound.Proxy {
    val s = settings
    val (user, password) = when (s.socksAuth.value) {
        InboundAuth.DISABLED -> "" to ""
        InboundAuth.MANUAL -> s.socksUser.value to s.socksPassword.value
        InboundAuth.AUTO -> autoProxyCredentials()
        InboundAuth.FROM_JSON -> profile?.xrayJson?.let { XrayConfigBuilder.jsonInboundAccount(it, "socks") } ?: ("" to "")
    }
    return LocalInbound.Proxy(s.localSocksPort.value, s.allowLan.value, user, password)
}

/** Whether connecting still needs the user's VPN consent (never in proxy-only mode). */
fun android.content.Context.needsVpnConsent(): Boolean = !app.proxyMode && android.net.VpnService.prepare(this) != null

/** The SOCKS/HTTP inbounds from Settings → Inbounds with their authorization resolved. */
private fun LimCoreApp.localProxy(profile: Profile?): LocalProxy? {
    fun inbound(enabled: Boolean, port: Int, auth: InboundAuth, user: String, password: String, protocol: String): ProxyInbound? {
        if (!enabled) return null
        return when (auth) {
            InboundAuth.DISABLED -> ProxyInbound(port)
            InboundAuth.MANUAL -> ProxyInbound(port, user, password)
            InboundAuth.AUTO -> autoProxyCredentials().let { (u, p) -> ProxyInbound(port, u, p) }
            InboundAuth.FROM_JSON -> profile?.xrayJson?.let { XrayConfigBuilder.jsonInboundAccount(it, protocol) }
                ?.let { (u, p) -> ProxyInbound(port, u, p) } ?: ProxyInbound(port)
        }
    }
    val s = settings
    val socks = inbound(s.localSocks.value, s.localSocksPort.value, s.socksAuth.value, s.socksUser.value, s.socksPassword.value, "socks")
    val http = inbound(s.localHttp.value, s.localHttpPort.value, s.httpAuth.value, s.httpUser.value, s.httpPassword.value, "http")
    if (socks == null && http == null) return null
    return LocalProxy(socks, http, allowLan = s.allowLan.value)
}

/** Credentials of the "auto" authorization mode, generated on first use and kept. */
fun LimCoreApp.autoProxyCredentials(): Pair<String, String> {
    if (settings.autoProxyUser.value.isEmpty()) {
        val random = java.security.SecureRandom()
        fun token(length: Int) = (1..length).map { ALPHANUMERIC[random.nextInt(ALPHANUMERIC.length)] }.joinToString("")
        settings.autoProxyUser.set("limcore_" + token(6))
        settings.autoProxyPassword.set(token(20))
    }
    return settings.autoProxyUser.value to settings.autoProxyPassword.value
}

private const val ALPHANUMERIC = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

private fun LimCoreApp.routingFor(profile: Profile?): RoutingProfile? {
    val routing = settings.routing.value
    val subscription = profile?.subscriptionId?.let { id -> repository.data.value.subscriptions.firstOrNull { it.id == id } }
        ?: return routing.active
    if (!subscription.routingEnabled) return null
    return subscription.routingProfileId?.let { id -> routing.all.firstOrNull { it.id == id } } ?: routing.active
}

/** As in Happ, a JSON config keeps its own DNS; a routing profile's DNS applies to share links. */
private fun RoutingProfile.forServer(profile: Profile?): RoutingProfile =
    if (profile?.xrayJson == null) {
        this
    } else {
        copy(remoteDnsDomain = "", remoteDnsIp = "", domesticDnsDomain = "", domesticDnsIp = "", dnsHosts = emptyMap())
    }

val android.content.Context.app: LimCoreApp
    get() = applicationContext as LimCoreApp

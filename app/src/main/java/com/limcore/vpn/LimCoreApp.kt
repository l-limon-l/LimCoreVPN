package com.limcore.vpn

import android.app.Application
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.ProviderHeaders
import com.limcore.vpn.data.RoutingProfile
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.data.TrafficStats
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.LocalProxy
import java.io.File

class LimCoreApp : Application() {

    lateinit var repository: ProfileRepository
        private set
    lateinit var settings: AppSettings
        private set
    lateinit var stats: TrafficStats
        private set

    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        settings = AppSettings(this)
        stats = TrafficStats(File(filesDir, "traffic.json"))
        repository = ProfileRepository(File(filesDir, "profiles.json"), SubscriptionFetcher(this))
        repository.onProviderHeaders = ::applyProviderHeaders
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
    return profile
}

/** App-wide settings and the routing profile a provider sends with a subscription. */
private fun LimCoreApp.applyProviderHeaders(subscription: Subscription, meta: SubscriptionMeta) {
    var tunnelChanged = ProviderHeaders.applyAppSettings(settings, meta.headers)
    val routing = meta.routing?.let { RoutingProfile.import(it.substringAfter("routing/onadd/", it)) }
    if (routing != null) {
        val state = settings.routing.value
        val same = state.profiles.firstOrNull { it.name == routing.name }
        val profile = if (same != null) routing.copy(id = same.id) else routing
        if (same != profile) {
            settings.routing.set(state.copy(profiles = state.profiles.filterNot { it.id == profile.id } + profile))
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
    routing = if (forDelayTest) null else routingFor(profile),
    localProxy = if (forDelayTest || !settings.localProxy.value) {
        null
    } else {
        LocalProxy(
            socksPort = settings.localSocksPort.value,
            httpPort = settings.localHttpPort.value,
            allowLan = settings.allowLan.value,
            username = settings.localProxyUser.value,
            password = settings.localProxyPassword.value,
        )
    },
)

private fun LimCoreApp.routingFor(profile: Profile?): RoutingProfile? {
    val routing = settings.routing.value
    val subscription = profile?.subscriptionId?.let { id -> repository.data.value.subscriptions.firstOrNull { it.id == id } }
        ?: return routing.active
    if (!subscription.routingEnabled) return null
    return subscription.routingProfileId?.let { id -> routing.all.firstOrNull { it.id == id } } ?: routing.active
}

val android.content.Context.app: LimCoreApp
    get() = applicationContext as LimCoreApp

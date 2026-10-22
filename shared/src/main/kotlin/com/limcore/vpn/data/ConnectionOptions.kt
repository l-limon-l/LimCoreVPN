package com.limcore.vpn.data

import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.LocalInbound
import com.limcore.vpn.xray.LocalProxy
import com.limcore.vpn.xray.ProxyInbound
import com.limcore.vpn.xray.XrayConfigBuilder
import java.security.SecureRandom

/**
 * How Settings shape the config a server runs with, and what providers may change in
 * them; the same on every platform.
 */
class ConnectionOptions(private val settings: AppSettings, private val repository: ProfileRepository) {

    /** A routing profile was added or changed: its own geo files (if any) should be downloaded. */
    var onRoutingProfileChanged: (RoutingProfile) -> Unit = {}

    /** Torrent clients' process names that go direct with "Bypass torrents" (set by the desktop apps). */
    var torrentProcesses: List<String> = emptyList()

    val proxyMode: Boolean get() = settings.connectionMode.value == ConnectionMode.PROXY

    /**
     * Options from Settings applied on top of every server config. Delay tests run a second
     * core next to the connection, so they get no local proxy (its ports are taken) and no
     * routing profile (they measure the server itself). A subscription can turn routing off
     * or pick its own profile for its servers.
     */
    fun configTweaks(profile: Profile? = null, forDelayTest: Boolean = false) = ConfigTweaks(
        fragment = settings.fragment.value,
        mux = settings.mux.value,
        sniffing = forDelayTest || settings.sniffing.value,
        torrentBypass = !forDelayTest && settings.torrentBypass.value,
        torrentProcesses = torrentProcesses,
        localDnsPort = if (!forDelayTest && settings.localDns.value) settings.localDnsPort.value else null,
        dnsThroughVpn = !forDelayTest && settings.dnsThroughVpn.value,
        routing = if (forDelayTest) null else routingFor(profile)?.forServer(profile),
        localProxy = if (forDelayTest) {
            null
        } else {
            // In proxy-only mode the SOCKS inbound is the core's main inbound (see proxyModeInbound).
            localProxy(profile)?.let { proxy -> if (proxyMode) proxy.copy(socks = null).takeIf { it.http != null } else proxy }
        },
    )

    /** The main inbound in proxy-only mode: the SOCKS port and authorization from Settings → Inbounds. */
    fun proxyModeInbound(profile: Profile?): LocalInbound.Proxy {
        val s = settings
        val (user, password) = when (s.socksAuth.value) {
            InboundAuth.DISABLED -> "" to ""
            InboundAuth.MANUAL -> s.socksUser.value to s.socksPassword.value
            InboundAuth.AUTO -> autoProxyCredentials()
            InboundAuth.FROM_JSON -> profile?.xrayJson?.let { XrayConfigBuilder.jsonInboundAccount(it, "socks") } ?: ("" to "")
        }
        return LocalInbound.Proxy(s.localSocksPort.value, s.allowLan.value, user, password)
    }

    /** The SOCKS/HTTP inbounds from Settings → Inbounds with their authorization resolved. */
    fun localProxy(profile: Profile?): LocalProxy? {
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
    fun autoProxyCredentials(): Pair<String, String> {
        if (settings.autoProxyUser.value.isEmpty()) {
            val random = SecureRandom()
            fun token(length: Int) = (1..length).map { ALPHANUMERIC[random.nextInt(ALPHANUMERIC.length)] }.joinToString("")
            settings.autoProxyUser.set("limcore_" + token(6))
            settings.autoProxyPassword.set(token(20))
        }
        return settings.autoProxyUser.value to settings.autoProxyPassword.value
    }

    /** The routing profile a server runs with: its subscription's, else the active one; null when its subscription turns routing off. */
    fun routingFor(profile: Profile?): RoutingProfile? {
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

    /**
     * Imports a routing profile (Happ's routing/add payload, base64 or JSON); a profile with
     * the same name is replaced. [activate] makes it the active one. Null if unreadable.
     */
    fun addRoutingProfile(payload: String, activate: Boolean): RoutingProfile? {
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
        onRoutingProfileChanged(profile)
        return profile
    }

    /**
     * App-wide settings and the routing profile a provider sends with a subscription.
     * Returns true if a running connection should restart to pick them up.
     */
    fun applyProviderHeaders(subscription: Subscription, meta: SubscriptionMeta, firstDownload: Boolean): Boolean {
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
                onRoutingProfileChanged(profile)
                tunnelChanged = true
            }
            if (subscription.routingProfileId != profile.id) {
                repository.updateSubscription(subscription.id) { it.copy(routingProfileId = profile.id) }
                tunnelChanged = true
            }
        }
        return tunnelChanged
    }

    /** Settings → Subscriptions, for options a subscription leaves to the global ones. */
    fun subscriptionDefaults() = SubscriptionDefaults(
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

    private companion object {
        const val ALPHANUMERIC = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    }
}

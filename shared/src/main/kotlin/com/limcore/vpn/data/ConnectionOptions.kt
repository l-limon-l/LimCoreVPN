package com.limcore.vpn.data

import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.xray.ConfigTweaks
import com.limcore.vpn.xray.LocalInbound
import com.limcore.vpn.xray.LocalProxy
import com.limcore.vpn.xray.ProxyInbound
import com.limcore.vpn.xray.XrayConfigBuilder
import java.io.File
import java.security.SecureRandom

/** The routing profile a connection uses, and whose it is. */
data class ActiveRouting(
    val entry: RoutingEntry,
    val ownerId: String,
    /** A JSON config keeps its own routing: only the profile's geo files and Tunnel DNS are used. */
    val restricted: Boolean,
)

/**
 * How Settings shape the config a server runs with, and what providers may change in
 * them; the same on every platform.
 */
class ConnectionOptions(private val settings: AppSettings, private val repository: ProfileRepository) {

    /** A routing profile was added or changed: its own geo files (if any) should be downloaded (older global profiles). */
    var onRoutingProfileChanged: (RoutingProfile) -> Unit = {}

    /** The owners' routing profiles (docs/happ-spec/routing.md); null: the older global profiles of settings "routing". */
    var routing: RoutingManager? = null

    /** "Запустить" in the geo error dialog: connections leave the routing profile out until the user disconnects. */
    @Volatile
    var withoutRouting = false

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
        routing = if (forDelayTest) null else connectionRouting(profile),
        geoipTags = if (forDelayTest) null else activeTags(profile, RoutingManager.GEOIP),
        geositeTags = if (forDelayTest) null else activeTags(profile, RoutingManager.GEOSITE),
        dnsQueryStrategy = if (forDelayTest || routing?.let { routingFor(profile) } == null) {
            null
        } else if (settings.ipMode.value == IpMode.IPV4) {
            "UseIPv4"
        } else {
            "UseIP"
        },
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

    /**
     * The routing profile [profile]'s connection uses: the selected one of its owner (its
     * subscription, or the server list) while routing is on there and the profile's geo files
     * have arrived. A JSON subscription's routing is on unless its provider turned it off.
     */
    fun routingFor(profile: Profile?): ActiveRouting? {
        val manager = routing ?: return null
        if (profile == null || withoutRouting) return null
        val ownerId = ownerOf(profile)
        val owner = manager.store.value.owner(ownerId) ?: return null
        if (owner.providerDisabled) return null
        if (!owner.enabled && !manager.isJsonOwner(ownerId)) return null
        val entry = owner.selectedEntry ?: return null
        // A new profile waits for its geo files: until then the connection goes without it.
        if (entry.notAvailable) return null
        return ActiveRouting(entry, ownerId, restricted = profile.xrayJson != null)
    }

    /** The folder whose geo files the connection of [profile] loads; null: the bundled ones. */
    fun geoDirFor(profile: Profile?): File? {
        val manager = routing
        if (manager == null) return null
        val active = routingFor(profile) ?: return null
        return manager.geoDir(active.entry.profile.id).takeIf { manager.filesComplete(active.entry.profile.id) }
    }

    /** As in Happ, a routing profile's rules don't apply to a JSON config (it routes on its own). */
    private fun connectionRouting(profile: Profile?): RoutingProfile? {
        if (routing == null) return legacyRoutingFor(profile)?.forServer(profile)
        return routingFor(profile)?.takeUnless { it.restricted }?.entry?.profile
    }

    private fun activeTags(profile: Profile?, file: String): Set<String>? {
        val manager = routing ?: return null
        val active = routingFor(profile)?.takeUnless { it.restricted } ?: return null
        return GeoData.tagSet(File(manager.geoDir(active.entry.profile.id), file))
    }

    /** The older global profiles: the subscription's, else the active one; null when its subscription turns routing off. */
    fun legacyRoutingFor(profile: Profile?): RoutingProfile? {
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
        routing?.let { manager ->
            // Routing changes apply on the next connect, as the user's own.
            val links = listOfNotNull(meta.routing?.trim()?.takeIf { it.isNotEmpty() }) + meta.routingLinks
            manager.applyProvider(subscription.id, links, meta.routingEnabled)
            return tunnelChanged
        }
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

    companion object {
        /** The owner of a server's routing: its subscription, or the server list. */
        fun ownerOf(profile: Profile): String = profile.subscriptionId ?: RoutingStore.SERVER_LIST

        private const val ALPHANUMERIC = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    }
}

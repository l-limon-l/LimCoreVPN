package com.limcore.vpn.data

import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.parser.SubscriptionParser

/**
 * Applies what a provider sends in subscription response headers, the way Happ does:
 * per-subscription options here, app-wide settings in [applyAppSettings]. A header
 * that isn't sent leaves the current value alone.
 */
object ProviderHeaders {

    fun apply(subscription: Subscription, meta: SubscriptionMeta, now: Long = System.currentTimeMillis()): Subscription =
        subscription.copy(
            name = meta.title?.takeIf { it.isNotBlank() } ?: subscription.name,
            url = movedUrl(subscription.url, meta),
            updatedAt = now,
            upload = meta.upload,
            download = meta.download,
            total = meta.total,
            expire = meta.expire,
            updateIntervalHours = meta.updateIntervalHours,
            supportUrl = meta.supportUrl,
            webPageUrl = meta.webPageUrl,
            announce = meta.announce,
            pingOnOpen = meta.pingOnOpen ?: subscription.pingOnOpen,
            pingResult = meta.pingResult ?: subscription.pingResult,
            pingColor = meta.pingColor ?: subscription.pingColor,
            // hide-settings / hide-url: the provider hides the servers' configs or the URL until the user
            // switches them in «Edit»; from then on the user's choice wins over every later update.
            hideSettings = subscription.hideSettingsByUser ?: meta.hideSettings ?: subscription.hideSettings,
            encrypted = subscription.encryptedByUser ?: (subscription.encrypted || meta.hideUrl == true),
            pinned = meta.pinned ?: subscription.pinned,
            sort = if (subscription.sortByUser) subscription.sort else meta.sort ?: subscription.sort,
            updateOnOpen = meta.updateOnOpen ?: subscription.updateOnOpen,
            autoUpdate = meta.autoUpdate ?: subscription.autoUpdate,
            requestTimeoutSeconds = meta.requestTimeoutSeconds ?: subscription.requestTimeoutSeconds,
            routingEnabled = meta.routingEnabled ?: subscription.routingEnabled,
            autoConnect = meta.autoConnect ?: subscription.autoConnect,
            autoConnectType = meta.autoConnectType ?: subscription.autoConnectType,
            expireNotify = meta.expireNotify ?: subscription.expireNotify,
            expireBanner = meta.expireBanner ?: subscription.expireBanner,
            renewUrl = meta.renewUrl ?: subscription.renewUrl,
            info = meta.info,
            fallbackUrl = meta.fallbackUrl ?: subscription.fallbackUrl,
            userAgent = meta.userAgent ?: subscription.userAgent,
            hwidRequired = meta.hwidRequired ?: subscription.hwidRequired,
            sendHwid = if (meta.hwidRequired == true) true else subscription.sendHwid,
        )

    /** new-url replaces the address; new-domain keeps the path and swaps the host. */
    fun movedUrl(url: String, meta: SubscriptionMeta): String {
        meta.newUrl?.let { return it }
        val domain = meta.newDomain ?: return url
        val scheme = url.substringBefore("://", "")
        if (scheme.isEmpty()) return url
        val rest = url.substringAfter("://")
        // Preserve the raw query (including escaped bytes) even if the URL has no slash.
        val boundary = rest.indexOfAny(charArrayOf('/', '?', '#'))
        val suffix = if (boundary < 0) "" else rest.substring(boundary)
        return "$scheme://$domain$suffix"
    }

    /**
     * App-wide settings a provider may set (ping display and type, fragmentation, noise,
     * mux, tunnel, autostart, per-app proxy, excluded routes, auto update, inbound authorization).
     * Returns true if something changed that a running tunnel should pick up.
     */
    fun applyAppSettings(settings: AppSettings, headers: Map<String, String>): Boolean {
        fun text(name: String) = headers[name]?.trim()?.takeIf { it.isNotEmpty() }
        fun bool(name: String) = headers[name]?.let(SubscriptionParser::flag)
        var tunnelChanged = false
        fun <T> AppSettings.Pref<T>.update(value: T?, affectsTunnel: Boolean = false) {
            if (value == null || value == this.value) return
            set(value)
            if (affectsTunnel) tunnelChanged = true
        }

        // subscriptions-collapse is ignored (also per subscription): how subscriptions fold is the user's choice. ping-result
        // is the subscription's own (Subscription.pingResult), below the user's choice in Settings.
        settings.pingType.update(
            when (text("ping-type")) {
                "proxy" -> PingType.PROXY_GET
                "proxy-head" -> PingType.PROXY_HEAD
                "tcp" -> PingType.TCP
                "icmp" -> PingType.ICMP
                else -> null
            },
        )
        settings.pingMode.update(
            when (text("proxy-ping-mode")) {
                "default" -> PingMode.SINGLE
                "double" -> PingMode.DOUBLE
                "keepalive" -> PingMode.KEEP_ALIVE
                else -> null
            },
        )
        settings.pingUrl.update(text("check-url-via-proxy")?.takeIf(SubscriptionLinks::validAddress))
        settings.pingTimeoutSeconds.update(text("proxy-ping-timeout")?.toIntOrNull()?.coerceIn(5, 15))
        // Android's VPN interface (Xray TUN or hev); below 1280 Android refuses it.
        settings.vpnMtu.update(text("xray-tun-mtu")?.toIntOrNull()?.coerceIn(1280, 9000), affectsTunnel = true)
        settings.subscriptionAutoUpdate.update(bool("subscription-auto-update-enable"))
        settings.autostart.update(bool("app-auto-start"))
        settings.xrayTun.update(bool("xray-tun-enable"), affectsTunnel = true)
        // Happ names Firefox "firefox-win".
        settings.geoUserAgent.update(text("user-agent-geo-files")?.let { if (it == "firefox-win") "firefox" else it }?.takeIf { it in GeoUserAgents.all })
        fun auth(name: String) = when (text(name)?.lowercase()) {
            "auto" -> InboundAuth.AUTO
            "manual" -> InboundAuth.MANUAL
            "from-json" -> InboundAuth.FROM_JSON
            "disable" -> InboundAuth.DISABLED
            else -> null
        }
        settings.socksAuth.update(auth("socks-auth-mode"), affectsTunnel = true)
        settings.socksUser.update(text("socks-auth-user"), affectsTunnel = true)
        settings.socksPassword.update(text("socks-auth-password"), affectsTunnel = true)
        settings.httpAuth.update(auth("http-auth-mode"), affectsTunnel = true)
        settings.httpUser.update(text("http-auth-user"), affectsTunnel = true)
        settings.httpPassword.update(text("http-auth-password"), affectsTunnel = true)
        settings.localHttp.update(bool("inbound-http-enable"), affectsTunnel = true)
        settings.dnsFromJson.update(bool("dns-from-json-enable"), affectsTunnel = true)
        settings.sniffing.update(bool("sniffing-enable"), affectsTunnel = true)
        settings.resolveServer.update(bool("server-address-resolve-enable"), affectsTunnel = true)
        settings.resolveDnsDomain.update(text("server-address-resolve-dns-domain")?.takeIf(SettingValues::resolver))
        settings.resolveDnsIp.update(text("server-address-resolve-dns-ip")?.takeIf(SettingValues::ipv4))
        val mux = settings.mux.value
        settings.mux.update(
            mux.copy(
                enabled = bool("mux-enable") ?: mux.enabled,
                concurrency = text("mux-tcp-connections")?.toIntOrNull()?.coerceIn(-1, 1024) ?: mux.concurrency,
                xudpConcurrency = text("mux-xudp-connections")?.toIntOrNull()?.coerceIn(-1, 1024) ?: mux.xudpConcurrency,
                xudpProxyUDP443 = text("mux-quic")?.lowercase()?.takeIf { it in MuxSettings.QUIC_MODES } ?: mux.xudpProxyUDP443,
            ),
            affectsTunnel = true,
        )

        fun range(name: String) = text(name)?.takeIf { SettingValues.rangeError(it) == null }
        val fragment = settings.fragment.value
        val newFragment = fragment.copy(
            enabled = bool("fragmentation-enable") ?: fragment.enabled,
            packets = text("fragmentation-packets") ?: fragment.packets,
            length = range("fragmentation-length") ?: fragment.length,
            interval = range("fragmentation-interval") ?: fragment.interval,
            maxSplit = range("fragmentation-maxsplit") ?: fragment.maxSplit,
            noises = bool("noises-enable") ?: fragment.noises,
            noiseType = text("noises-packet-type")?.lowercase()?.takeIf { it in FragmentSettings.NOISE_TYPES } ?: fragment.noiseType,
            noisePacket = text("noises-packet") ?: text("noises-rand") ?: fragment.noisePacket,
            noiseDelay = range("noises-delay") ?: fragment.noiseDelay,
        )
        settings.fragment.update(newFragment, affectsTunnel = true)

        settings.perAppMode.update(
            when (text("per-app-proxy-mode")) {
                "off" -> PerAppMode.OFF
                "on" -> PerAppMode.ON
                "bypass" -> PerAppMode.BYPASS
                else -> null
            },
            affectsTunnel = true,
        )
        fun packages(name: String) = text(name)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        val packages = packages("per-app-proxy-list-set") ?: packages("per-app-proxy-list")?.let { settings.perAppPackages.value + it }
        settings.perAppPackages.update(packages, affectsTunnel = true)

        fun routes(name: String) = text(name)?.split(',', ' ', '\n')?.map { it.trim() }?.filter { it.isNotEmpty() }
        val current = settings.excludedRoutes.value.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val excluded = routes("exclude-routes-set") ?: routes("exclude-routes")?.let { (current + it).distinct() }
        settings.excludedRoutes.update(excluded?.joinToString("\n"), affectsTunnel = true)
        return tunnelChanged
    }
}

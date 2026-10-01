package com.limcore.desktop.core

import com.limcore.desktop.AppPaths
import com.limcore.desktop.data.DesktopSettings
import com.limcore.desktop.data.TunnelMode
import com.limcore.desktop.system.SystemProxy
import com.limcore.desktop.system.WindowsSystem
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.IpMode
import com.limcore.vpn.data.PerAppMode
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.TrafficAmount
import com.limcore.vpn.data.TrafficStats
import com.limcore.vpn.vpn.Cidr
import com.limcore.vpn.vpn.Ipv4Routes
import com.limcore.vpn.xray.LocalInbound
import com.limcore.vpn.xray.LocalProxy
import com.limcore.vpn.xray.ProxyInbound
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File

enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING }

data class ConnectionStatus(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val profileName: String? = null,
    val mode: TunnelMode? = null,
    /** System.currentTimeMillis() when the connection came up. */
    val since: Long = 0,
    val error: String? = null,
)

/** Current speeds (bytes/s) and totals of this connection, split into proxied and direct traffic. */
data class LiveTraffic(
    val proxySpeed: TrafficAmount = TrafficAmount(),
    val directSpeed: TrafficAmount = TrafficAmount(),
    val proxyTotal: TrafficAmount = TrafficAmount(),
    val directTotal: TrafficAmount = TrafficAmount(),
)

/**
 * Connects the selected server: builds its Xray config the way the Android app does
 * (shared XrayConfigBuilder + ConnectionOptions), runs it in the core, and points Windows
 * at it (system proxy or Xray's TUN with system routes).
 */
class ConnectionManager(
    private val scope: CoroutineScope,
    private val settings: AppSettings,
    private val desktop: DesktopSettings,
    private val repository: ProfileRepository,
    private val options: ConnectionOptions,
    private val trafficStats: TrafficStats,
) {
    private val _status = MutableStateFlow(ConnectionStatus())
    val status: StateFlow<ConnectionStatus> = _status.asStateFlow()

    private val _traffic = MutableStateFlow(LiveTraffic())
    val traffic: StateFlow<LiveTraffic> = _traffic.asStateFlow()

    /** The installed LimCore service runs an older core than this app ships. */
    var serviceOutdated: () -> Boolean = { false }

    private val mutex = Mutex()
    private var statsJob: Job? = null
    private var systemProxySet = false

    val isUp: Boolean get() = _status.value.state == ConnectionState.CONNECTED || _status.value.state == ConnectionState.CONNECTING

    fun toggle() { if (isUp) disconnect() else connect() }

    /** Connects to the selected server, or reconnects if already connected (server or settings changed). */
    fun connect() = scope.launch {
        mutex.withLock { connectLocked() }
    }

    fun disconnect() = scope.launch {
        mutex.withLock { disconnectLocked() }
    }

    /** Applies changed settings or another server if a connection is up. */
    fun reconnectIfActive() {
        if (isUp) connect()
    }

    private suspend fun connectLocked() {
        val profile = repository.selectedProfile
        if (profile == null) {
            _status.value = ConnectionStatus(error = "Нет выбранного сервера")
            return
        }
        val mode = desktop.tunnelMode.value
        // A TUN needs administrator rights: the LimCore service has them; without it only an
        // elevated app can run one itself.
        if (mode.usesTun && !CoreClient.viaService && !WindowsSystem.isAdmin) {
            AppLog.i("TUN needs the LimCore service (not installed, app not elevated)", AppLog.Tag.TUN)
            _status.value = ConnectionStatus(error = ERROR_NEEDS_SERVICE)
            return
        }
        // An old service may not understand what this app sends; it's updated with one UAC prompt.
        if (CoreClient.viaService && serviceOutdated()) {
            AppLog.i("the installed service is older than the app's core", AppLog.Tag.SERVICE)
            _status.value = ConnectionStatus(error = ERROR_SERVICE_OUTDATED)
            return
        }
        stopStats()
        if (systemProxySet) {
            SystemProxy.restore()
            systemProxySet = false
        }
        _status.value = ConnectionStatus(ConnectionState.CONNECTING, profile.name, mode)
        try {
            var config = buildConfig(profile, mode)
            if (settings.resolveServer.value) config = resolveServers(config)
            File(AppPaths.logsDir, "last-config.json").writeText(config)
            CoreClient.start(config)
            if (mode.setsSystemProxy) {
                SystemProxy.enable(settings.localHttpPort.value, desktop.bypassLocal.value, desktop.proxyExceptions.value)
                systemProxySet = true
            }
            settings.wasConnected.set(true)
            _status.value = ConnectionStatus(ConnectionState.CONNECTED, profile.name, mode, since = System.currentTimeMillis())
            AppLog.i("connected to ${profile.name}: $mode via ${if (CoreClient.viaService) "service" else "child process"}", AppLog.Tag.CORE)
            if (mode.usesTun) {
                val routes = settings.excludedRoutes.value.lines().count { it.isNotBlank() }
                AppLog.i(
                    "adapter $TUN_NAME, DNS ${if (desktop.tunDns.value) tunDnsServer() else "off"}, MTU ${settings.vpnMtu.value.takeIf { it > 0 } ?: XrayConfigBuilder.TUN_MTU}, " +
                        "${settings.ipMode.value}, excluded routes: $routes",
                    AppLog.Tag.TUN,
                )
            }
            startStats(config)
        } catch (e: Exception) {
            AppLog.e("connect ${profile.name} ($mode)", e, if (mode.usesTun) AppLog.Tag.TUN else AppLog.Tag.CORE)
            runCatching { CoreClient.stop() }
            val message = e.message ?: e.toString()
            _status.value = ConnectionStatus(
                error = if (mode.usesTun && "unable to set ips" in message) {
                    // Windows' "The object already exists": another VPN's adapter holds the address.
                    "Не удалось создать адаптер TUN: его адрес занят другим VPN (например, Happ в режиме TUN). Отключите его и подключитесь снова."
                } else {
                    message
                },
            )
        }
    }

    private suspend fun disconnectLocked() {
        if (_status.value.state == ConnectionState.DISCONNECTED) return
        _status.value = _status.value.copy(state = ConnectionState.DISCONNECTING)
        stopStats()
        if (systemProxySet) {
            SystemProxy.restore()
            systemProxySet = false
        }
        runCatching { CoreClient.stop() }.onFailure { AppLog.e("stop core", it, AppLog.Tag.CORE) }
        settings.wasConnected.set(false)
        trafficStats.flush()
        _status.value = ConnectionStatus()
        _traffic.value = LiveTraffic()
        AppLog.i("disconnected", AppLog.Tag.CORE)
    }

    /** On app exit: the system proxy must not keep pointing at a core that is gone. */
    fun shutdown() {
        if (systemProxySet || SystemProxy.hasStaleBackup) SystemProxy.restore()
        systemProxySet = false
    }

    fun clearError() {
        if (_status.value.error != null) _status.value = _status.value.copy(error = null)
    }

    /**
     * Happ's "Включить резолвинг сервера": server domains are replaced by IPs looked up over
     * DoH (the URL and its IP from settings), against a poisoned system DNS. Names that fail
     * stay as they are.
     */
    private suspend fun resolveServers(config: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val ips = com.limcore.vpn.xray.ServerResolver.serverDomains(config).mapNotNull { domain ->
            com.limcore.vpn.xray.ServerResolver.resolve(domain, settings.resolveDnsDomain.value.trim(), settings.resolveDnsIp.value.trim())
                ?.let { domain to it }
        }.toMap()
        AppLog.i("resolved servers: ${ips.entries.joinToString { "${it.key} → ${it.value}" }.ifEmpty { "none" }}", AppLog.Tag.CORE)
        com.limcore.vpn.xray.ServerResolver.apply(config, ips)
    }

    /** The config the core runs for [profile] in [mode]. */
    fun buildConfig(profile: Profile, mode: TunnelMode): String {
        val inbound = if (mode.usesTun) LocalInbound.Tun else options.proxyModeInbound(profile)
        var tweaks = options.configTweaks(profile)
        if (mode.setsSystemProxy) {
            // WinINet can't authenticate to a proxy: while the system proxy is on, the HTTP
            // inbound it points at runs without authorization (as in Happ).
            val proxy = tweaks.localProxy ?: LocalProxy(socks = null, http = null, allowLan = settings.allowLan.value)
            tweaks = tweaks.copy(localProxy = proxy.copy(http = ProxyInbound(settings.localHttpPort.value)))
        }
        var config = XrayConfigBuilder.applyTweaks(XrayConfigBuilder.build(profile, inbound), tweaks)
        if (mode.usesTun) config = withWindowsTun(config)
        if (settings.ipMode.value == IpMode.IPV6) config = XrayConfigBuilder.preferIpv6(config)
        config = withPerApp(config)
        return XrayConfigBuilder.withLogs(
            config,
            errorLog = File(AppPaths.logsDir, "xray-error.log").absolutePath,
            accessLog = File(AppPaths.logsDir, "xray-access.log").absolutePath,
            level = settings.coreLogLevel.value,
        )
    }

    /**
     * Xray's tun inbound on Windows (Wintun): it gives the adapter an address, DNS and
     * system routes, and binds outbounds to the physical interface so the core's own
     * connections don't loop back into the tunnel. IPv6 is routed in too and dropped
     * unless IPv6 is enabled, so it can't leak around the tunnel.
     */
    private fun withWindowsTun(configJson: String): String {
        val config = Json.parseToJsonElement(configJson).jsonObject
        val excluded = settings.excludedRoutes.value.lines().mapNotNull { Cidr.parse(it.trim()) }
        val routes4 = Ipv4Routes.complement(excluded).map { it.toString() }
        val mtu = settings.vpnMtu.value.takeIf { it > 0 } ?: XrayConfigBuilder.TUN_MTU
        val dns = tunDnsServer()
        val inbounds = (config["inbounds"] as? JsonArray).orEmpty().map { inbound ->
            val obj = inbound as? JsonObject ?: return@map inbound
            if ((obj["protocol"] as? JsonPrimitive)?.contentOrNull != "tun") return@map obj
            JsonObject(
                obj + ("settings" to buildJsonObject {
                    put("name", TUN_NAME)
                    put("mtu", mtu)
                    putJsonArray("gateway") {
                        add(TUN_ADDRESS4)
                        add(TUN_ADDRESS6)
                    }
                    if (desktop.tunDns.value) putJsonArray("dns") { add(dns) }
                    putJsonArray("autoSystemRoutingTable") {
                        routes4.forEach { add(it) }
                        add("::/0")
                    }
                    put("autoOutboundsInterface", "auto")
                }),
            )
        }
        var result = JsonObject(config + ("inbounds" to JsonArray(inbounds)))
        if (settings.ipMode.value == IpMode.IPV4) result = withIpv6Blocked(result)
        return result.toString()
    }

    /**
     * The DNS server the TUN adapter announces: the active routing profile's remote DNS (it is
     * asked through the tunnel like everything else), else 1.1.1.1.
     */
    private fun tunDnsServer(): String {
        fun ipv4(value: String?) = value?.trim()?.takeIf { Cidr.parse("$it/32") != null }
        return ipv4(settings.routing.value.active?.remoteDnsIp) ?: ipv4(settings.vpnDns.value) ?: "1.1.1.1"
    }

    /**
     * Per-app proxy (Happ's "Настройки прокси для приложений") with Xray's `process` rules:
     * the chosen programs go direct, or only they go through the proxy and everything else
     * goes direct. Placed after the config's DNS rules, before its own routing.
     */
    private fun withPerApp(configJson: String): String {
        val mode = settings.perAppMode.value
        val apps = settings.perAppPackages.value.map { it.trim() }.filter { it.isNotEmpty() }
        if (mode == PerAppMode.OFF || apps.isEmpty()) return configJson
        val config = Json.parseToJsonElement(configJson).jsonObject
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val routing = config["routing"] as? JsonObject ?: JsonObject(emptyMap())
        val rules = (routing["rules"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        // "Proxy" means wherever the config sends everything else: its catch-all balancer or first proxy.
        val catchAll = rules.lastOrNull { r -> "balancerTag" in r && r.keys.all { it in setOf("balancerTag", "network", "type", "ruleTag") } }
        val proxyTarget = catchAll?.str("balancerTag")?.let { "balancerTag" to it }
            ?: outbounds.firstOrNull { it.str("protocol") !in setOf("freedom", "blackhole", "dns") }?.str("tag")?.let { "outboundTag" to it }
            ?: return configJson
        val added = buildList {
            add(
                buildJsonObject {
                    putJsonArray("process") { apps.forEach { add(it) } }
                    if (mode == PerAppMode.BYPASS) put("outboundTag", PER_APP_DIRECT) else put(proxyTarget.first, proxyTarget.second)
                },
            )
            // Only the chosen apps use the proxy: whatever else reaches the core goes direct.
            if (mode == PerAppMode.ON) add(buildJsonObject {
                put("network", "tcp,udp")
                put("outboundTag", PER_APP_DIRECT)
            })
        }
        return withDirectRules(config, added, replaceRest = mode == PerAppMode.ON).toString()
    }

    /**
     * Puts [added] after the config's leading DNS rules (or in place of everything after them
     * when [replaceRest]) and adds the [PER_APP_DIRECT] freedom outbound the rules may point at.
     */
    private fun withDirectRules(config: JsonObject, added: List<JsonObject>, replaceRest: Boolean): JsonObject {
        fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val routing = config["routing"] as? JsonObject ?: JsonObject(emptyMap())
        val rules = (routing["rules"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val dnsTags = outbounds.filter { it.str("protocol") == "dns" }.mapNotNull { it.str("tag") }.toSet()
        val leading = rules.takeWhile { it.str("outboundTag") in dnsTags }
        val newRules = if (replaceRest) leading + added else leading + added + rules.drop(leading.size)
        val extra = if (outbounds.none { it.str("tag") == PER_APP_DIRECT }) {
            listOf(buildJsonObject {
                put("tag", PER_APP_DIRECT)
                put("protocol", "freedom")
            })
        } else {
            emptyList()
        }
        return JsonObject(
            config + mapOf(
                "routing" to JsonObject(routing + ("rules" to JsonArray(newRules))),
                "outbounds" to JsonArray(outbounds + extra),
            ),
        )
    }

    private fun withIpv6Blocked(config: JsonObject): JsonObject {
        val routing = config["routing"] as? JsonObject ?: JsonObject(emptyMap())
        val rules = (routing["rules"] as? JsonArray).orEmpty()
        val rule = buildJsonObject {
            putJsonArray("inboundTag") { add(XrayConfigBuilder.TUN_TAG) }
            putJsonArray("ip") { add("::/0") }
            put("outboundTag", BLOCK6_TAG)
        }
        val outbounds = (config["outbounds"] as? JsonArray).orEmpty() + buildJsonObject {
            put("tag", BLOCK6_TAG)
            put("protocol", "blackhole")
        }
        return JsonObject(
            config + mapOf(
                "routing" to JsonObject(routing + ("rules" to JsonArray(listOf(rule) + rules))),
                "outbounds" to JsonArray(outbounds),
            ),
        )
    }

    private fun startStats(config: String) {
        val outbounds = (Json.parseToJsonElement(config).jsonObject["outbounds"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }
        fun tagsOf(protocols: Set<String>, include: Boolean) = outbounds.filter {
            val protocol = (it["protocol"] as? JsonPrimitive)?.contentOrNull
            (protocol in protocols) == include
        }.mapNotNull { (it["tag"] as? JsonPrimitive)?.contentOrNull }
        val directTags = XrayConfigBuilder.directOutboundTags(config).toSet()
        // Proxied: everything that isn't direct, blocked or DNS; the fragment helper only carries proxy traffic again.
        val proxyTags = tagsOf(setOf("freedom", "blackhole", "dns"), include = false).toSet()
        val all = directTags + proxyTags
        statsJob = scope.launch {
            var last: CoreStats? = null
            var lastTime = System.nanoTime()
            var ticks = 0
            while (isActive) {
                if (++ticks % 60 == 0) trafficStats.flush()
                delay(1000)
                val stats = runCatching { CoreClient.stats(all) }.getOrNull() ?: continue
                val now = System.nanoTime()
                val seconds = ((now - lastTime) / 1e9).coerceAtLeast(0.2)
                fun sum(s: CoreStats?, tags: Set<String>) = tags.sumOf { s?.outbounds?.get(it) ?: 0L }
                val proxyNow = sum(stats, proxyTags)
                val directNow = sum(stats, directTags)
                val proxyDelta = (proxyNow - sum(last, proxyTags)).coerceAtLeast(0)
                val directDelta = (directNow - sum(last, directTags)).coerceAtLeast(0)
                // Outbound counters don't tell directions apart; the inbound's do (for the TUN/SOCKS inbound).
                val upShare = if (stats.uplink + stats.downlink > 0) stats.uplink.toDouble() / (stats.uplink + stats.downlink) else 0.1
                fun split(bytes: Long) = TrafficAmount(upload = (bytes * upShare).toLong(), download = bytes - (bytes * upShare).toLong())
                _traffic.value = LiveTraffic(
                    proxySpeed = split((proxyDelta / seconds).toLong()),
                    directSpeed = split((directDelta / seconds).toLong()),
                    proxyTotal = split(proxyNow),
                    directTotal = split(directNow),
                )
                if (last != null) trafficStats.add(split(proxyDelta + directDelta).upload, split(proxyDelta + directDelta).download)
                last = stats
                lastTime = now
                if (!stats.running) {
                    AppLog.e("core stopped unexpectedly", tag = AppLog.Tag.CORE)
                    disconnect()
                    break
                }
            }
        }
    }

    private fun stopStats() {
        statsJob?.cancel()
        statsJob = null
    }

    companion object {
        const val ERROR_NEEDS_SERVICE = "needs-service"
        const val ERROR_SERVICE_OUTDATED = "service-outdated"
        const val TUN_NAME = "LimCore"
        // Our own subnet: 172.19.0.1 and fdfe:dcba:9876::1 are the Xray/sing-box defaults, which
        // Happ and other clients already hold, and Windows refuses an address twice.
        private const val TUN_ADDRESS4 = "10.199.36.1/30"
        private const val TUN_ADDRESS6 = "fd6c:696d:636f::1/126"
        private const val BLOCK6_TAG = "limcore-block6"
        private const val PER_APP_DIRECT = "limcore-app-direct"
    }
}

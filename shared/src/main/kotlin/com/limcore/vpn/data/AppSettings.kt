package com.limcore.vpn.data

import kotlinx.serialization.json.Json
import com.limcore.vpn.meme.MemeColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Meme settings are off while they are reworked (owner, 2026-12-03): their page is hidden and the
 * emoji are never drawn, but the stored choices stay, so turning this back on restores them.
 */
const val MEMES_ENABLED = false

enum class AppLanguage(val tag: String?) { AUTO(null), ENGLISH("en"), RUSSIAN("ru") }

enum class ThemeMode { SYSTEM, DARK, LIGHT }

/** Where app updates come from: STABLE (updates/<platform>) or BETA (updates/<platform>-beta, new versions first). */
enum class UpdateChannel { STABLE, BETA }

/** Colour of the meme emoji: as drawn, toned in the theme's accent, or toned in a colour of the user's. */
enum class MemeFaceColor { ORIGINAL, THEME, CUSTOM }

enum class FontSize(val scale: Float) { SMALL(0.9f), NORMAL(1f), LARGE(1.15f) }

/** VPN: a tunnel for all (or chosen) apps. PROXY: only local SOCKS/HTTP inbounds, no VPN (Happ's proxy mode). */
enum class ConnectionMode { VPN, PROXY }

/** Which apps go through the tunnel. */
enum class PerAppMode {
    /** All apps. */
    OFF,

    /** Only the selected apps. */
    ON,

    /** All apps except the selected ones. */
    BYPASS,
}

enum class PingType {
    /** HTTP GET through the server (default, like Happ). */
    PROXY_GET,
    PROXY_HEAD,
    /** TCP handshake with the server itself (not through it). */
    TCP,
    ICMP,
}

/** How many requests a proxy delay test makes; see libcore.DelayMode*. */
enum class PingMode(val libcoreMode: Int) { SINGLE(0), DOUBLE(1), KEEP_ALIVE(2) }

/** Address families carried by the tunnel. */
enum class IpMode {
    /** IPv6 is blocked so apps fall back to IPv4 at once (servers often lack IPv6). */
    IPV4,

    /** Happ's "IPv6": IPv6 goes through the tunnel and is preferred for direct connections. */
    IPV6,

    /** Happ's "Auto": both, as the network gives them. */
    IPV4_IPV6,
}

/** Authorization of a local inbound, as in Happ. */
enum class InboundAuth {
    /** Generated credentials (shown so they can be copied). */
    AUTO,
    MANUAL,

    /** The credentials of the server JSON's own inbound of that protocol; none if it has none. */
    FROM_JSON,
    DISABLED,
}

/** Whether crash and error reports (with a log excerpt) are sent. */
enum class ErrorReports { ASK, ALWAYS, NEVER }

/** Show delays as numbers or as a colored mark only. */
enum class PingResult { TIME, ICON }

/** Settings → Ping → Result: the user's own choice, or what each subscription's provider asks for. */
enum class PingResultChoice { PROVIDER, TIME, ICON }

/** What a delay's color says: how fast the server answered, or only whether it did. */
enum class PingColor { LATENCY, AVAILABILITY }

/** Settings → Ping → Color: the user's own choice, or each subscription's provider (ping-color). */
enum class PingColorChoice { PROVIDER, LATENCY, AVAILABILITY }

/** What a swipe on a server does (Settings → Interface → Gestures). */
enum class SwipeAction { PING, DELETE, EDIT, MENU, NONE }

/** Order of the App traffic screen (Android): current speed, bytes this connection, name. */
enum class AppTrafficSort { SPEED, TOTAL, NAME }

/** Xray "fragment" of the TLS ClientHello (and optional UDP noise) against DPI. */
@kotlinx.serialization.Serializable
data class FragmentSettings(
    val enabled: Boolean = false,
    /** "tlshello" or a packet range such as "1-3". */
    val packets: String = "tlshello",
    val length: String = "50-100",
    val interval: String = "10-20",
    val maxSplit: String = "100-200",
    /** UDP noise before connections (Xray freedom "noises"), independent of fragmentation. */
    val noises: Boolean = false,
    /** rand (packet = length range), str, hex or base64. */
    val noiseType: String = "rand",
    val noisePacket: String = "10-20",
    val noiseDelay: String = "10-16",
) {
    /** Whether the "fragment" freedom outbound is needed at all. */
    val active: Boolean get() = enabled || noises

    companion object {
        val NOISE_TYPES = listOf("rand", "str", "hex", "base64")
    }
}

/** Xray mux options (Happ: TCP connections, XUDP connections, QUIC handling). */
@kotlinx.serialization.Serializable
data class MuxSettings(
    val enabled: Boolean = false,
    /** -1…1024; -1 turns TCP multiplexing off. */
    val concurrency: Int = 8,
    val xudpConcurrency: Int = 16,
    /** reject, allow or skip. */
    val xudpProxyUDP443: String = "reject",
) {
    companion object {
        val QUIC_MODES = listOf("reject", "allow", "skip")
    }
}

/**
 * User preferences, persisted in [prefs] (SharedPreferences on Android, a file on the
 * desktop) and observable as StateFlows. [geoUserAgentDefault] differs per platform.
 */
class AppSettings(private val prefs: KeyValueStore, geoUserAgentDefault: String = GeoUserAgents.DEFAULT) {
    private val all = mutableListOf<Pref<*>>()
    private val json = Json { ignoreUnknownKeys = true }

    val language = enumPref("language", AppLanguage.AUTO)
    val theme = enumPref("theme", ThemeMode.SYSTEM)
    val fontSize = enumPref("font_size", FontSize.NORMAL)

    /** Palette base and the user's colors for both themes. */
    val themeColors = Pref(
        read = {
            prefs.getString("theme_colors", null)
                ?.let { runCatching { json.decodeFromString<ThemeColors>(it) }.getOrNull() } ?: ThemeColors()
        },
        write = { putString("theme_colors", json.encodeToString(ThemeColors.serializer(), it)) },
    )

    /** Show current speed in the VPN notification. */
    val speedInNotification = boolPref("speed_in_notification", false)

    /** Download and upload speed under the power button while connected. */
    val reduceHomeEffects = boolPref("reduce_home_effects", false)
    val speedOnHome = boolPref("speed_on_home", true)

    /** App traffic screen (Android): its order, and whether system apps and services are hidden. */
    val appTrafficSort = enumPref("app_traffic_sort", AppTrafficSort.SPEED)
    val appTrafficHideSystem = boolPref("app_traffic_hide_system", true)

    // Meme settings (Android): the thinking emoji instead of the orb, the "hmm" face instead of the shield.
    /** Delay tests show the thinking emoji (a GIF) instead of the orb. */
    val memePingFace = boolPref("meme_ping_face", false)
    /** The Quick Settings tile shows the "hmm" face instead of the shield. */
    val memeTileFace = boolPref("meme_tile_face", false)
    /** Animate the connected VPN button instead of showing the shield. */
    val memeConnectedFace = boolPref("meme_connected_face", false)
    /** Colours of both animated emoji; [memeColors] (one per part) are used with CUSTOM. */
    val memeFaceColor = enumPref("meme_face_color", MemeFaceColor.ORIGINAL)
    val memeColors = Pref(
        read = { prefs.getString("meme_colors", null)?.let { MemeColors.decode(it) } ?: MemeColors.ORIGINAL },
        write = { putString("meme_colors", it.encode()) },
    )

    /**
     * true: Xray's own tun inbound (gVisor) reads the VPN interface.
     * false (default, like Happ): hev-socks5-tunnel feeds Xray's local SOCKS inbound.
     */
    val xrayTun = boolPref("xray_tun", false)

    val connectionMode = enumPref("connection_mode", ConnectionMode.VPN)

    /** Local DNS: Xray takes the tunnel's DNS queries and also listens on [localDnsPort]. */
    val localDns = boolPref("local_dns", false)
    val localDnsPort = intPref("local_dns_port", 10853)

    /** Override subscription DNS at runtime; never fall back to a direct resolver. Off unless turned on. */
    val dnsThroughVpn = boolPref("dns_through_vpn", false)

    /** The VPN interface announces the first DNS server of a JSON config instead of [vpnDns]. */
    val dnsFromJson = boolPref("dns_from_json", false)

    /** Sniffing of the tunnel inbound (domains from TLS/HTTP for routing). */
    val sniffing = boolPref("sniffing", true)

    /** BitTorrent goes direct, not through the server (providers warn about or limit torrents). */
    val autoSwitch = boolPref("auto_switch", false)
    val torrentBypass = boolPref("torrent_bypass", true)

    /** Resolve server domains over DoH before connecting (against poisoned system DNS). */
    val resolveServer = boolPref("resolve_server", false)
    val resolveDnsDomain = stringPref("resolve_dns_domain", "https://cloudflare-dns.com/dns-query")
    val resolveDnsIp = stringPref("resolve_dns_ip", "1.1.1.1")

    /** Android 16 Live Updates: the connection notification is promoted to the status bar chip. */
    val liveUpdates = boolPref("live_updates", false)

    /** Swipes on a server row; Happ's defaults: right measures the delay, left deletes. */
    val swipeRight = enumPref("swipe_right", SwipeAction.PING)
    val swipeLeft = enumPref("swipe_left", SwipeAction.DELETE)

    /**
     * Xray log level for saved diagnostics (one of [LOG_LEVELS]).
     * Debug includes connection and DNS events and can increase CPU and battery use.
     */
    val coreLogLevel = stringPref("core_log_level", "debug")

    /** Server groups the user folded on the home screen (subscription ids, "manual"); kept across runs. */
    val collapsedGroups = Pref(
        read = { prefs.getStringSet("collapsed_groups", null).orEmpty().toSet() },
        write = { putStringSet("collapsed_groups", it) },
    )

    val perAppMode = enumPref("per_app_mode", PerAppMode.OFF)
    val presets = Pref(
        read = { prefs.getString("connection_presets", null)?.let {
            runCatching { json.decodeFromString<List<ConnectionPreset>>(it) }.getOrNull()
        }.orEmpty() },
        write = { putString("connection_presets", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ConnectionPreset.serializer()), it)) },
    )
    val networkRules = Pref(
        read = { prefs.getString("preset_rules", null)?.let {
            runCatching { json.decodeFromString<NetworkRules>(it) }.getOrNull()
        } ?: NetworkRules() },
        write = { putString("preset_rules", json.encodeToString(NetworkRules.serializer(), it)) },
    )

    val favorites = Pref(
        read = { prefs.getStringSet("favorite_servers", null).orEmpty().toSet() },
        write = { putStringSet("favorite_servers", it) },
    )

    val perAppPackages = Pref(
        read = { prefs.getStringSet("per_app_packages", null).orEmpty().toSet() },
        write = { putStringSet("per_app_packages", it) },
    )

    /** Russian apps once put in the per-app list by default: removed by the user, they aren't added again. */
    val ruAppsAutoAdded = Pref(
        read = { prefs.getStringSet("ru_apps_auto_added", null).orEmpty().toSet() },
        write = { putStringSet("ru_apps_auto_added", it) },
    )

    /** The per-app "bypass with the Russian apps" default was applied (once; switching it off stays off). */
    val ruAppsDefaultApplied = boolPref("ru_apps_default_applied", false)

    val fragment = Pref(
        read = {
            val d = FragmentSettings()
            FragmentSettings(
                enabled = prefs.getBoolean("fragment_enabled", d.enabled),
                packets = prefs.getString("fragment_packets", null) ?: d.packets,
                length = prefs.getString("fragment_length", null) ?: d.length,
                interval = prefs.getString("fragment_interval", null) ?: d.interval,
                maxSplit = prefs.getString("fragment_max_split", null) ?: d.maxSplit,
                noises = prefs.getBoolean("fragment_noises", d.noises),
                noiseType = prefs.getString("noise_type", null) ?: d.noiseType,
                noisePacket = prefs.getString("noise_packet", null) ?: d.noisePacket,
                noiseDelay = prefs.getString("noise_delay", null) ?: d.noiseDelay,
            )
        },
        write = {
            putBoolean("fragment_enabled", it.enabled)
            putString("fragment_packets", it.packets)
            putString("fragment_length", it.length)
            putString("fragment_interval", it.interval)
            putString("fragment_max_split", it.maxSplit)
            putBoolean("fragment_noises", it.noises)
            putString("noise_type", it.noiseType)
            putString("noise_packet", it.noisePacket)
            putString("noise_delay", it.noiseDelay)
        },
    )

    /** Multiplex connections to servers that support it (not with XTLS Vision). */
    val mux = Pref(
        read = {
            val d = MuxSettings()
            MuxSettings(
                enabled = prefs.getBoolean("mux", d.enabled),
                concurrency = prefs.getInt("mux_concurrency", d.concurrency),
                xudpConcurrency = prefs.getInt("mux_xudp", d.xudpConcurrency),
                xudpProxyUDP443 = prefs.getString("mux_quic", null) ?: d.xudpProxyUDP443,
            )
        },
        write = {
            putBoolean("mux", it.enabled)
            putInt("mux_concurrency", it.concurrency)
            putInt("mux_xudp", it.xudpConcurrency)
            putString("mux_quic", it.xudpProxyUDP443)
        },
    )

    val pingType = enumPref("ping_type", PingType.PROXY_GET)
    val pingMode = enumPref("ping_mode", PingMode.SINGLE)
    /** Before [pingResultChoice]: one value shared by the user and providers. Read once, by [migratePingResult]. */
    private val pingResult = enumPref("ping_result", PingResult.TIME)
    val pingResultChoice = enumPref("ping_result_user", PingResultChoice.PROVIDER)
    val pingColorChoice = enumPref("ping_color_user", PingColorChoice.PROVIDER)
    private val pingResultMigrated = boolPref("ping_result_user_v1", false)

    /** Set once earlier builds had reset a provider's ping-result to "Time". */
    private val pingResultReset = boolPref("ping_result_reset_v2", false)

    /**
     * A saved "Icon" after that reset can only be the user's (providers' ping-result was ignored
     * since); "Time" was everyone's default, so those users follow their providers from now on.
     */
    fun migratePingResult() {
        if (pingResultMigrated.value) return
        if (pingResultReset.value && pingResult.value == PingResult.ICON) pingResultChoice.set(PingResultChoice.ICON)
        pingResultMigrated.set(true)
    }
    val collapseReset = boolPref("collapse_reset_v1", false)
    val pingUrl = stringPref("ping_url", DEFAULT_PING_URL)
    val pingTimeoutSeconds = intPref("ping_timeout", 7)

    val ipMode = enumPref("ip_mode", IpMode.IPV4)

    /** Local SOCKS5 inbound for other apps (and LAN devices with [allowLan]). */
    val localSocks = boolPref("local_proxy", false)
    val localSocksPort = intPref("local_socks_port", 10808)
    val socksAuth = Pref(
        read = { authMode("socks_auth", "local_proxy_user") },
        write = { putString("socks_auth", it.name) },
    )
    val socksUser = stringPref("local_proxy_user", "")
    val socksPassword = stringPref("local_proxy_password", "")

    /** Local HTTP inbound; on by default where the old single "local proxy" switch was on. */
    val localHttp = Pref(
        read = { prefs.getBoolean("local_http", prefs.getBoolean("local_proxy", false)) },
        write = { putBoolean("local_http", it) },
    )
    val localHttpPort = intPref("local_http_port", 10809)
    val httpAuth = Pref(
        read = { authMode("http_auth", "local_proxy_user") },
        write = { putString("http_auth", it.name) },
    )
    val httpUser = Pref({ prefs.getString("http_user", null) ?: prefs.getString("local_proxy_user", null) ?: "" }) {
        putString("http_user", it)
    }
    val httpPassword = Pref({ prefs.getString("http_password", null) ?: prefs.getString("local_proxy_password", null) ?: "" }) {
        putString("http_password", it)
    }

    /** Credentials of the "auto" authorization mode, generated once. */
    val autoProxyUser = stringPref("auto_proxy_user", "")
    val autoProxyPassword = stringPref("auto_proxy_password", "")

    /** The saved mode, or "manual" where credentials were set before modes existed. */
    private fun authMode(key: String, legacyUserKey: String): InboundAuth =
        prefs.getString(key, null)?.let { runCatching { InboundAuth.valueOf(it) }.getOrNull() }
            ?: if (prefs.getString(legacyUserKey, null).isNullOrEmpty()) InboundAuth.DISABLED else InboundAuth.MANUAL

    /** Listen on all interfaces so devices in the local network can use the proxy. */
    val allowLan = boolPref("allow_lan", false)

    /** VPN interface MTU; 0 = automatic (8500 with hev, 1500 with Xray TUN). */
    val vpnMtu = intPref("vpn_mtu", 0)

    /** DNS server announced on the VPN interface (queries are handled by Xray's routing). */
    val vpnDns = stringPref("vpn_dns", "1.1.1.1")

    /** Keep private networks (home router, printers…) outside the tunnel. */
    val bypassLan = boolPref("bypass_lan", false)

    /** IPv4 networks kept outside the tunnel, one CIDR per line. */
    val excludedRoutes = stringPref("excluded_routes", "")

    /** Update subscriptions in the background. */
    val subscriptionAutoUpdate = boolPref("sub_auto_update", true)

    /** Hours between background updates; 0 = the provider's profile-update-interval. */
    val subscriptionIntervalHours = intPref("sub_interval_hours", 0)

    /** Update subscriptions whenever the app is opened. */
    val subscriptionUpdateOnStart = boolPref("sub_update_on_start", true)

    /** Notify when a background update changed a subscription. */
    val subscriptionUpdateNotifications = boolPref("sub_update_notifications", false)

    /** "Subscription … updated" at the bottom of the home screen after updates the user sees. */
    val subscriptionUpdateMessages = boolPref("sub_update_messages", true)

    /** Measure delays of all subscriptions when the app is opened. */
    val pingOnOpen = boolPref("ping_on_open", false)

    /** Connect when the app is opened, to the server picked by [connectTo]. */
    val connectOnOpen = boolPref("connect_on_open", false)
    val connectTo = enumPref("connect_to", AutoConnectType.LAST_USED)

    /** Don't add a subscription or server that is already there. */
    val rejectDuplicates = boolPref("reject_duplicates", true)

    /** Subscriptions can be collapsed on the home screen. */
    val subscriptionsCollapse = boolPref("subscriptions_collapse", true)

    val subscriptionSendHwid = boolPref("sub_send_hwid", true)
    // Device data sent with subscription requests instead of the real ones; empty = real.
    val deviceHwid = stringPref("device_hwid", "")
    val deviceOs = stringPref("device_os", "")
    val deviceOsVersion = stringPref("device_os_version", "")
    val deviceModel = stringPref("device_model", "")

    /**
     * «Расширенные настройки»: the device data above and each subscription's own. Hidden until
     * opened by tapping the Xray version 7 times in About; not mentioned in release notes.
     */
    val advancedSettings = boolPref("advanced_settings", false)
    private val advancedSettingsMigrated = boolPref("advanced_settings_v1", false)

    /** Users who had already replaced device data keep seeing it once it moves behind the switch. */
    fun migrateAdvancedSettings() {
        if (advancedSettingsMigrated.value) return
        val replaced = listOf(deviceHwid, deviceOs, deviceOsVersion, deviceModel).any { it.value.isNotBlank() }
        if (replaced) advancedSettings.set(true)
        advancedSettingsMigrated.set(true)
    }
    val subscriptionTimeoutSeconds = intPref("sub_timeout", Subscription.DEFAULT_REQUEST_TIMEOUT)
    val subscriptionSort = enumPref("sub_sort", ServerSort.NONE)

    /** Routing profiles and the active one (null = server config's routing only). */
    val routing = Pref(
        read = {
            prefs.getString("routing", null)
                ?.let { runCatching { json.decodeFromString<RoutingState>(it) }.getOrNull() } ?: RoutingState()
        },
        write = { putString("routing", json.encodeToString(RoutingState.serializer(), it)) },
    )

    /** User-Agent for downloading geo files of routing profiles (a [GeoUserAgents.all] key). */
    val geoUserAgent = stringPref("geo_user_agent", geoUserAgentDefault)

    /** Warn when subscription servers' time shows the system clock is wrong. */
    val clockWarning = boolPref("clock_warning", true)

    /** Reconnect after the device boots or the app updates if the VPN was on. */
    val autostart = boolPref("autostart", false)

    /** Whether the VPN was on when last changed; used by autostart. */
    val wasConnected = boolPref("was_connected", false)

    /** An update is being installed over a running connection: reconnect once it's in. */
    val reconnectAfterUpdate = boolPref("update_reconnect", false)

    /** About → Update channel; the same key and values as the Windows/Linux app. */
    val updateChannel = enumPref("update_channel", UpdateChannel.STABLE)

    // Telemetry (see telemetry/Telemetry): an anonymous daily "in use" ping, and error reports.
    val telemetryErrors = enumPref("telemetry_errors", ErrorReports.ASK)
    /** Random id of this installation (32 hex digits); kept through a settings reset. */
    val telemetryId = stringPref("telemetry_id", "")
    /** UTC day (yyyy-MM-dd) of the last ping the server took. */
    val telemetryLastPing = stringPref("telemetry_last_ping", "")
    /** Connection error classes since the last ping, {"timeout": 2}: sent with it, then cleared. */
    val telemetryErrorCounts = stringPref("telemetry_error_counts", "")

    /** Options the running connection is built from: changing one restarts it (see LimVpnService). */
    val connectionOptions: List<Pref<*>> = listOf(
        xrayTun, connectionMode, localDns, localDnsPort, dnsThroughVpn, dnsFromJson, sniffing, torrentBypass,
        resolveServer, resolveDnsDomain, resolveDnsIp, liveUpdates, coreLogLevel,
        perAppMode, perAppPackages, fragment, mux, ipMode,
        localSocks, localSocksPort, socksAuth, socksUser, socksPassword,
        localHttp, localHttpPort, httpAuth, httpUser, httpPassword, allowLan,
        vpnMtu, vpnDns, excludedRoutes, routing,
    )

    fun reset() {
        val id = telemetryId.value
        prefs.edit { clear() }
        all.forEach { it.reload() }
        if (id.isNotEmpty()) telemetryId.set(id)
    }

    inner class Pref<T>(
        private val read: () -> T,
        private val write: KeyValueStore.Editor.(T) -> Unit,
    ) {
        private val flow = MutableStateFlow(read())
        val state: StateFlow<T> = flow.asStateFlow()
        val value: T get() = flow.value

        init {
            all += this
        }

        fun set(value: T) {
            prefs.edit { write(value) }
            flow.value = value
        }

        fun reload() {
            flow.value = read()
        }
    }

    private fun boolPref(key: String, default: Boolean) =
        Pref({ prefs.getBoolean(key, default) }) { putBoolean(key, it) }

    private fun intPref(key: String, default: Int) =
        Pref({ prefs.getInt(key, default) }) { putInt(key, it) }

    private fun stringPref(key: String, default: String) =
        Pref({ prefs.getString(key, null) ?: default }) { putString(key, it) }

    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E) = Pref(
        read = { prefs.getString(key, null)?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: default },
        write = { putString(key, it.name) },
    )

    companion object {
        const val DEFAULT_PING_URL = "https://www.gstatic.com/generate_204"
        val LOG_LEVELS = listOf("none", "error", "warning", "info", "debug")
    }
}

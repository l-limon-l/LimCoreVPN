package com.limcore.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import com.limcore.vpn.MainActivity
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.configTweaks
import com.limcore.vpn.data.IpMode
import com.limcore.vpn.data.PerAppMode
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.RoutingManager
import com.limcore.vpn.data.TrafficAmount
import com.limcore.vpn.proxyMode
import com.limcore.vpn.proxyModeInbound
import com.limcore.vpn.tunnel.HevTunnel
import com.limcore.vpn.ui.formatSpeed
import com.limcore.vpn.withAppLanguage
import com.limcore.vpn.xray.LocalInbound
import com.limcore.vpn.xray.ServerResolver
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom

class LimVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectJob: Job? = null
    private val switches = SwitchHistory()
    private var trafficJob: Job? = null
    private var watchJob: Job? = null
    // Command state is confined to the main looper. Native resources belong to the gate.
    private var generation = 0L
    private var stopping = false
    private var freshSession = true
    private var tun: ParcelFileDescriptor? = null

    /** Everything [tun] was set up with (mode, MTU, DNS, routes, apps): a change needs a new interface. */
    private var tunKey = ""

    /** Freedom outbounds of the running config, counted as direct traffic in the statistics. */
    private var directTags: List<String> = emptyList()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            disconnect()
            return START_NOT_STICKY
        }
        // The repository may still be loading a large subscription on a cold start.
        startForegroundCompat(null)
        connect()
        return START_NOT_STICKY
    }

    private fun connect(requested: Profile? = null) {
        val resetTraffic = freshSession
        generation++
        stopping = false
        watchJob?.cancel()
        val previousTraffic = trafficJob?.also { it.cancel() }
        connectJob?.cancel()
        VpnController.status.value = VpnStatus(VpnState.CONNECTING, requested?.id, requested?.name)
        VpnController.traffic.value = Traffic()
        VpnController.session.value = TrafficAmount()
        VpnController.direct.value = 0
        connectJob = scope.launch {
            val profile = requested ?: app.repository.selectedProfile
                ?: app.repository.data.value.profiles.firstOrNull()?.also { app.repository.select(it.id) }
            if (profile == null) {
                withContext(Dispatchers.Main.immediate) { finishConnection(getString(R.string.error_no_profile)) }
                return@launch
            }
            try {
                withContext(Dispatchers.Main.immediate) {
                    VpnController.status.value = VpnStatus(VpnState.CONNECTING, profile.id, profile.name)
                }
                CoreEnvironment.prepare(this@LimVpnService)
                AppLog.i("connecting: ${profile.outbound?.protocol ?: "JSON"}, Xray ${Libcore.xrayVersion()}")
                val proxyOnly = app.proxyMode
                val xrayTun = app.settings.xrayTun.value
                val inbound = when {
                    proxyOnly -> app.proxyModeInbound(profile)
                    xrayTun -> LocalInbound.Tun
                    else -> newSocksInbound()
                }
                // The routing profile's own geo files must be there before its rules are built.
                val routing = app.options.routingFor(profile)
                routing?.entry?.profile?.id?.let { id ->
                    if (!app.routing.filesComplete(id) && !app.routing.ensureFiles(id)) AppLog.e("routing geo files are missing")
                }
                val tweaks = app.configTweaks(profile)
                ensureActive()
                if (routing != null) AppLog.i("routing: ${if (routing.restricted) "geo files and Tunnel DNS" else "full"}")
                var built = XrayConfigBuilder.applyTweaks(XrayConfigBuilder.build(profile, inbound), tweaks)
                // Protected mode has a scoped, IP-addressed DoH bootstrap in the core.
                if (app.settings.resolveServer.value && !app.settings.dnsThroughVpn.value) built = resolveServers(built)
                if (app.settings.ipMode.value == IpMode.IPV6) built = XrayConfigBuilder.preferIpv6(built)
                if (app.settings.ipMode.value == IpMode.IPV4) built = XrayConfigBuilder.ipv4Only(built)
                val config = XrayConfigBuilder.withLogs(
                    built,
                    errorLog = AppLog.xrayErrorLog.absolutePath,
                    accessLog = AppLog.xrayAccessLog.absolutePath,
                    level = app.settings.coreLogLevel.value,
                )
                previousTraffic?.join()
                gate.start {
                    AppLog.resetXrayLogs()
                    CoreEnvironment.useAssets(this@LimVpnService, app.options.geoDirFor(profile))
                    ensureActive()
                    if (resetTraffic) AppTraffic.newConnection()
                    directTags = XrayConfigBuilder.directOutboundTags(built)
                    if (proxyOnly) {
                        // Happ's proxy mode: no VPN interface, apps connect to the local inbounds.
                        closeTunnel()
                        AppTraffic.unavailable(AppTraffic.Availability.PROXY_ONLY)
                        ensureActive()
                        Libcore.start(config, -1)
                        AppLog.i("proxy only: socks ${(inbound as LocalInbound.Proxy).port}")
                        withContext(Dispatchers.Main.immediate) { onConnected(profile) }
                        return@start
                    }
                    // "Use DNS from JSON": the interface announces the config's own DNS server.
                    // The routing profile's remote DNS (a JSON subscription's Tunnel DNS) comes first.
                    val routingDns = routing?.entry?.profile?.remoteDnsIp?.trim()?.takeIf { '/' !in it && Cidr.parse(it) != null }
                    val dns = if (app.settings.dnsThroughVpn.value) "1.1.1.1" else routingDns ?:
                        profile.xrayJson?.takeIf { app.settings.dnsFromJson.value }?.let(XrayConfigBuilder::jsonDnsServer)
                            ?: app.settings.vpnDns.value.trim().ifEmpty { "1.1.1.1" }
                    // As in Happ the MTU is a setting of Xray TUN; hev-socks5-tunnel always uses its large one.
                    val mtu = if (xrayTun) {
                        app.settings.vpnMtu.value.takeIf { it in 68..65535 } ?: XrayConfigBuilder.TUN_MTU
                    } else {
                        XrayConfigBuilder.HEV_MTU
                    }
                    // Reconnects (server switch) keep the interface only if nothing it was built from changed.
                    val key = tunKey(xrayTun, mtu, dns)
                    if (tun != null && tunKey != key) closeTunnel()
                    val fd = tun ?: establishTun(mtu, dns).also {
                        tun = it
                        tunKey = key
                    }
                    runCatching { HevTunnel.stop() }
                    ensureActive()
                    Libcore.start(config, fd.fd)
                    ensureActive()
                    if (inbound is LocalInbound.Socks) {
                        val hevConfig = File(cacheDir, "hev.yml").apply {
                            writeText(HevTunnel.config(mtu, inbound.port, inbound.username, inbound.password, AppLog.hevLog))
                        }
                        check(HevTunnel.start(hevConfig, fd.fd)) { "hev-socks5-tunnel failed to start" }
                        AppTraffic.start(this@LimVpnService)
                    } else {
                        AppTraffic.unavailable(AppTraffic.Availability.XRAY_TUN)
                    }
                    AppLog.i("tunnel: ${if (xrayTun) "Xray TUN" else "hev-socks5-tunnel"}, mtu $mtu")
                    withContext(Dispatchers.Main.immediate) { onConnected(profile) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Also native load failures (UnsatisfiedLinkError), which are Errors.
                // A failed native call from a superseded request cannot stop the new one.
                ensureActive()
                withContext(Dispatchers.Main.immediate) {
                    AppLog.e("connect failed", e)
                    reportFailure(e)
                    val geo = RoutingManager.geoError(e.message ?: e.toString())
                    val active = app.options.routingFor(profile)
                    if (geo != null && active != null) {
                        VpnController.geoFailure.value = GeoFailure(
                            active.ownerId, active.entry.profile.name, active.entry.profile.id, geo.message, geo.missingCode,
                        )
                    }
                    finishConnection(e.message ?: e.toString())
                }
            }
        }
    }

    private fun onConnected(profile: Profile) {
        freshSession = false
        AppLog.i("connected")
        app.settings.wasConnected.set(true)
        VpnController.status.value = VpnStatus(
            VpnState.CONNECTED, profile.id, profile.name, connectedSince = SystemClock.elapsedRealtime(),
            startedAt = System.currentTimeMillis(),
        )
        startTrafficMonitor(profile)
    }

    /** Loopback SOCKS inbound on a free port with one-off credentials. */
    private fun newSocksInbound(): LocalInbound.Socks {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        return LocalInbound.Socks(port, randomToken(), randomToken())
    }

    private fun randomToken(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** Server domains replaced by IPs resolved over DoH; names that fail stay as they are. */
    private suspend fun resolveServers(config: String): String {
        val settings = app.settings
        val ips = ServerResolver.serverDomains(config).mapNotNull { domain ->
            currentCoroutineContext().ensureActive()
            ServerResolver.resolve(domain, settings.resolveDnsDomain.value.trim(), settings.resolveDnsIp.value.trim())
                ?.let { domain to it }
        }.toMap()
        AppLog.i("resolved ${ips.size} server addresses")
        return ServerResolver.apply(config, ips)
    }

    private fun tunKey(xrayTun: Boolean, mtu: Int, dns: String): String {
        val s = app.settings
        return listOf(xrayTun, mtu, dns, s.ipMode.value, s.excludedRoutes.value, s.perAppMode.value, s.perAppPackages.value.sorted())
            .joinToString("|")
    }

    private fun establishTun(mtu: Int, dns: String): ParcelFileDescriptor {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(mtu)
            .addAddress("172.19.0.1", 30)
            .setConfigureIntent(openAppIntent())
        applyRoutes(builder, dns)
        applyPerAppRules(builder)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        return builder.establish() ?: error(getString(R.string.error_vpn_permission))
    }

    private fun applyRoutes(builder: Builder, dns: String) {
        val settings = app.settings
        val excluded = settings.excludedRoutes.value.lineSequence().mapNotNull(Cidr::parse).toList()
        val routes = Ipv4Routes.plan(excluded, dns, nativeExclusions = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        for (route in routes.included) builder.addRoute(route.inetAddress(), route.prefix)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            for (route in routes.excluded) builder.excludeRoute(IpPrefix(route.inetAddress(), route.prefix))
        }
        routes.dnsHost?.let { builder.addRoute(it.inetAddress(), it.prefix) }
        runCatching { builder.addDnsServer(dns) }.onFailure { builder.addDnsServer("1.1.1.1") }
        AppLog.i("routes: ${excluded.size} excluded, ${settings.ipMode.value}")
        if (settings.ipMode.value != IpMode.IPV4) {
            builder.addAddress("fdfe:dcba:9876::1", 126)
            builder.addRoute("::", 0)
        }
        // Otherwise no IPv6 address or route: Android then blocks IPv6 for tunneled apps and
        // they fall back to IPv4 at once instead of timing out on servers without IPv6.
    }

    private fun Cidr.inetAddress(): InetAddress =
        InetAddress.getByAddress(ByteArray(4) { (address ushr (24 - it * 8)).toByte() })

    /** The core's own connections must never loop back into the tunnel. */
    private fun applyPerAppRules(builder: Builder) {
        val settings = app.settings
        val selected = settings.perAppPackages.value - packageName
        val mode = if (selected.isEmpty()) PerAppMode.OFF else settings.perAppMode.value
        AppLog.i("per-app: $mode, ${selected.size} apps")
        fun each(action: (String) -> Unit) = selected.forEach { pkg ->
            try {
                action(pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                // Uninstalled since it was selected.
            }
        }
        when (mode) {
            // Allowed-list mode excludes everything else, including this app.
            PerAppMode.ON -> each { builder.addAllowedApplication(it) }
            PerAppMode.BYPASS -> {
                builder.addDisallowedApplication(packageName)
                each { builder.addDisallowedApplication(it) }
            }
            PerAppMode.OFF -> builder.addDisallowedApplication(packageName)
        }
    }

    private fun switchEnabled(profile: Profile) =
        app.repository.data.value.subscriptions.firstOrNull { it.id == profile.subscriptionId }?.autoSwitch
            ?: app.settings.autoSwitch.value

    private suspend fun watchServer(profile: Profile) {
        var up = Libcore.uplinkTotal()
        var failures = 0
        var warned = false
        while (true) {
            delay(15_000)
            val previous = up
            up = Libcore.uplinkTotal()
            if (up <= previous || !switches.allowed(SystemClock.elapsedRealtime())) continue
            val live = Libcore.probeActiveServer(app.settings.pingUrl.value)
            currentCoroutineContext().ensureActive()
            if (live > 0 || (live < 0 && Pinger.probe(this, profile) != Pinger.FAILED)) {
                failures = 0
                warned = false
                continue
            }
            if (++failures < 2) continue
            failures = 0
            val repo = app.repository
            val candidates = switches.candidates(profile, repo.data.value.profiles, SystemClock.elapsedRealtime())
            val best = coroutineScope {
                candidates.map { candidate ->
                    async { candidate to Pinger.probe(this@LimVpnService, candidate) }
                }.awaitAll().filter { it.second >= 0 }.minByOrNull { it.second }?.first
            }
            withContext(Dispatchers.Main) {
                val status = VpnController.status.value
                if (status.state != VpnState.CONNECTED || status.profileId != profile.id ||
                    !switchEnabled(profile) || repo.selectedProfile != profile) return@withContext
                if (best == null && warned) return@withContext
                if (best != null && best !in repo.data.value.profiles) return@withContext
                val message = if (best == null) {
                    warned = true
                    getString(R.string.auto_switch_none, profile.name)
                } else {
                    switches.record(profile.id, SystemClock.elapsedRealtime())
                    repo.select(best.id)
                    connect(best)
                    getString(R.string.auto_switch_to, profile.name, best.name)
                }
                android.widget.Toast.makeText(this@LimVpnService, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startTrafficMonitor(profile: Profile) {
        val profileName = profile.name
        watchJob = if (profile.isBalancer) null else scope.launch {
            combine(app.settings.autoSwitch.state, app.repository.data) { _, _ ->
                switchEnabled(profile)
            }.distinctUntilChanged().collectLatest { enabled ->
                if (enabled) watchServer(profile)
            }
        }
        trafficJob = scope.launch {
            // Counters belong to this core instance and start at zero.
            var lastUp = 0L
            var lastDown = 0L
            var lastTick = SystemClock.elapsedRealtime()
            var lastFlush = lastTick
            var ticks = 0
            val power = getSystemService(PowerManager::class.java)
            try {
                while (isActive) {
                    // With the screen off nobody sees the speed: wake up rarely and leave the
                    // notification alone (redrawing it every second kept the CPU busy).
                    val screenOn = power?.isInteractive != false
                    delay(if (screenOn) 1000 else 10_000)
                    ticks++
                    val now = SystemClock.elapsedRealtime()
                    val seconds = ((now - lastTick) / 1000.0).coerceAtLeast(1.0)
                    lastTick = now
                    if (now - lastFlush >= 30_000) {
                        lastFlush = now
                        AppLog.capXrayLogs()
                        flushStats()
                    }
                    val up = Libcore.uplinkTotal()
                    val down = Libcore.downlinkTotal()
                    app.stats.add(up - lastUp, down - lastDown)
                    val traffic = Traffic(
                        download = ((down - lastDown) / seconds).toLong(),
                        upload = ((up - lastUp) / seconds).toLong(),
                    )
                    lastUp = up
                    lastDown = down
                    ensureActive()
                    VpnController.traffic.value = traffic
                    VpnController.session.value = TrafficAmount(upload = up, download = down)
                    VpnController.direct.value = directTags.sumOf { Libcore.outboundTotal(it) }
                    if (!screenOn && ticks > 1) continue
                    if (app.settings.speedInNotification.value) {
                        notificationManager.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                profileName,
                                "↓ ${formatSpeed(traffic.download, resources.configuration.locales[0])}  ↑ ${formatSpeed(traffic.upload, resources.configuration.locales[0])}",
                                speed = traffic.download + traffic.upload,
                            ),
                        )
                    } else if (ticks == 1) {
                        notificationManager.notify(NOTIFICATION_ID, buildNotification(profileName, getString(R.string.status_connected)))
                    }
                }
            } finally {
                // Capture a short session or the last screen-off interval before replacement.
                runCatching { app.stats.add(Libcore.uplinkTotal() - lastUp, Libcore.downlinkTotal() - lastDown) }
                    .onFailure { AppLog.e("traffic counters", it) }
            }
        }
    }

    /** A failed connection, counted for the usage ping and reported if the user allows. */
    private fun reportFailure(error: Throwable) {
        val message = error.message ?: error.toString()
        app.scope.launch {
            app.telemetry.countError(message)
            val log = AppLog.tail(AppLog.appLog, 16 * 1024) + "\n== xray errors\n" + AppLog.tail(AppLog.xrayErrorLog, 32 * 1024)
            app.telemetry.reportError(message, log)
        }
    }

    private fun disconnect() {
        AppLog.i("disconnected")
        app.options.withoutRouting = false
        app.settings.wasConnected.set(false)
        finishConnection()
    }

    private fun flushStats() {
        runCatching { app.stats.flush() }.onFailure { AppLog.e("saving traffic statistics", it) }
    }

    private fun finishConnection(error: String? = null) {
        if (stopping) return
        stopping = true
        freshSession = true
        val command = ++generation
        connectJob?.cancel()
        watchJob?.cancel()
        val monitor = trafficJob?.also { it.cancel() }
        VpnController.status.value = VpnStatus(error = error)
        VpnController.traffic.value = Traffic()
        gate.stop(app.scope) {
            monitor?.join()
            closeTunnel()
            runCatching { AppTraffic.stop() }.onFailure { AppLog.e("stopping traffic monitor", it) }
            flushStats()
            withContext(Dispatchers.Main.immediate) {
                if (generation == command && running.value?.get() === this@LimVpnService) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun closeTunnel() {
        runCatching { HevTunnel.stop() }
        runCatching { Libcore.stop() }
        // Neither hev nor Xray owns the descriptor; close it only after both have stopped.
        runCatching { tun?.close() }.onFailure { AppLog.e("closing VPN interface", it) }
        tun = null
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withAppLanguage())
    }

    override fun onRevoke() {
        // Android can revoke consent on a binder thread.
        scope.launch(Dispatchers.Main.immediate) { disconnect() }
    }

    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        running.value = java.lang.ref.WeakReference(this)
        scope.launch(Dispatchers.Main) {
            VpnController.statusFlow.collect {
                VpnTileService.refresh(this@LimVpnService)
                ToggleWidget.refresh(this@LimVpnService)
            }
        }
        // Changed connection options restart the running connection; several changes in a row
        // (or an option plus an explicit request) give one reconnect.
        val optionChanges = combine(app.settings.connectionOptions.map { it.state }) { }.drop(1)
        scope.launch(Dispatchers.Main) {
            merge(optionChanges, VpnController.reconnects).debounce(RECONNECT_DELAY_MS).collect { reconnect() }
        }
    }

    private fun reconnect() {
        if (VpnController.status.value.state == VpnState.DISCONNECTED) return
        val profile = app.repository.selectedProfile ?: return
        AppLog.i("options changed, reconnecting")
        connect(profile)
    }

    override fun onDestroy() {
        if (running.value?.get() === this) running.value = null
        finishConnection()
        scope.cancel()
        super.onDestroy()
    }

    private val notificationManager get() = getSystemService(NotificationManager::class.java)

    private fun startForegroundCompat(profileName: String?) {
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val notification = buildNotification(profileName, getString(R.string.status_connecting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * [speed] (bytes/s) turns the status bar icon into the current speed, as in Happ.
     * With Live Updates (Android 16+) the notification is promoted to a status bar chip.
     */
    private fun buildNotification(title: String?, text: String, speed: Long? = null): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LimVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title ?: getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (speed != null) builder.setSmallIcon(SpeedIcon.create(speed)) else builder.setSmallIcon(R.drawable.ic_notification)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && app.settings.liveUpdates.value) {
            builder.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
            builder.setShortCriticalText(speed?.let { SpeedIcon.label(it).joinToString("") } ?: getString(R.string.app_name_short))
        }
        return builder.build()
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private val gate = TunnelGate()
        internal val running = kotlinx.coroutines.flow.MutableStateFlow<java.lang.ref.WeakReference<LimVpnService>?>(null)
        private const val ACTION_STOP = "com.limcore.vpn.STOP"

        /** Notification.EXTRA_REQUEST_PROMOTED_ONGOING (Android 16 Live Updates). */
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
        private const val CHANNEL_ID = "vpn"
        private const val NOTIFICATION_ID = 1
        private const val RECONNECT_DELAY_MS = 500L

        /** Connects to the selected profile, or switches to it if already connected. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, LimVpnService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, LimVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}

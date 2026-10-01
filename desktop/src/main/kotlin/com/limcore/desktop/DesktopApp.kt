package com.limcore.desktop

import com.limcore.desktop.core.AppLog
import com.limcore.desktop.core.ConnectionManager
import com.limcore.desktop.core.CoreClient
import com.limcore.desktop.core.Pinger
import com.limcore.desktop.core.ServiceManager
import com.limcore.desktop.core.ServicePipe
import com.limcore.desktop.data.DesktopSettings
import com.limcore.desktop.data.JsonFileStore
import com.limcore.desktop.data.TunnelMode
import com.limcore.desktop.system.SystemProxy
import com.limcore.desktop.system.WindowsSystem
import com.limcore.vpn.DeepLink
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.ConnectionMode
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.DeviceIdentity
import com.limcore.vpn.data.GeoUserAgents
import com.limcore.vpn.data.Platform
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ProfileRepository
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.data.TrafficStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Everything the desktop app is made of; the Windows counterpart of the Android LimCoreApp. */
class DesktopApp(val autostarted: Boolean) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val store = JsonFileStore(File(AppPaths.dataDir, "settings.json"))
    val settings = AppSettings(store, geoUserAgentDefault = GeoUserAgents.DEFAULT_DESKTOP)
    val desktop = DesktopSettings(store)
    val trafficStats = TrafficStats(File(AppPaths.dataDir, "traffic.json"))

    val realDevice: DeviceIdentity by lazy {
        DeviceIdentity(SubscriptionFetcher.hwidOf(WindowsSystem.machineId), "Windows", WindowsSystem.osVersion, WindowsSystem.model)
    }

    val repository = ProfileRepository(File(AppPaths.dataDir, "profiles.json"), SubscriptionFetcher { realDevice })
    val options = ConnectionOptions(settings, repository)
    val connection = ConnectionManager(scope, settings, desktop, repository, options, trafficStats)
    private val pinger = Pinger(settings, options)

    /** Delay per profile id: null while measuring, [Pinger.FAILED] on failure. */
    private val _pings = MutableStateFlow<Map<String, Long?>>(emptyMap())
    val pings: StateFlow<Map<String, Long?>> = _pings.asStateFlow()

    private val _refreshing = MutableStateFlow<Set<String>>(emptySet())
    val refreshing: StateFlow<Set<String>> = _refreshing.asStateFlow()

    /** A short message for the snackbar. */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Whether the LimCore service (TUN without administrator rights) is there and current. */
    private val _serviceState = MutableStateFlow(ServiceManager.State.NOT_INSTALLED)
    val serviceState: StateFlow<ServiceManager.State> = _serviceState.asStateFlow()

    private val _serviceBusy = MutableStateFlow(false)
    val serviceBusy: StateFlow<Boolean> = _serviceBusy.asStateFlow()

    /** Asks the window to come to the front (a second launch, a tray click). */
    val showRequests = MutableStateFlow(0)

    /** Shows a Windows notification from the tray icon (set by the tray). */
    @Volatile
    var notifier: (title: String, text: String) -> Unit = { _, _ -> }

    /** Set when the app should quit (tray "Exit", relaunch as administrator). */
    val exitRequested = MutableStateFlow(false)

    fun requestExit() {
        exitRequested.value = true
    }

    init {
        Platform.appVersion = APP_VERSION
        repository.defaults = options::subscriptionDefaults
        repository.onProviderHeaders = { subscription, meta, first ->
            val known = meta.headers.keys.map { it.lowercase() }.filter { it in PROVIDER_HEADERS_LOGGED }
            if (known.isNotEmpty()) AppLog.i("${subscription.title}: provider headers ${known.sorted().joinToString(", ")}", AppLog.Tag.SUBSCRIPTION)
            if (options.applyProviderHeaders(subscription, meta, first)) connection.reconnectIfActive()
        }
        options.onRoutingProfileChanged = { AppLog.i("routing profile ${it.name} updated", AppLog.Tag.SUBSCRIPTION) }
        connection.serviceOutdated = { _serviceState.value == ServiceManager.State.NEEDS_UPDATE }
        syncConnectionMode()
    }

    /** Called once the window is up. */
    fun start() {
        AppLog.i("LimCore $APP_VERSION, ${if (WindowsSystem.isAdmin) "administrator" else "user"}, Java ${System.getProperty("java.version")}", AppLog.Tag.INIT)
        AppLog.i("HWID: ${realDevice.hwid}", AppLog.Tag.INIT)
        AppLog.i("X_Device_OS: ${realDevice.os}", AppLog.Tag.INIT)
        AppLog.i("X_Ver_OS: ${realDevice.osVersion}", AppLog.Tag.INIT)
        AppLog.i("X_Device_model: ${realDevice.model}", AppLog.Tag.INIT)
        AppLog.i("X_Device_Locale: ${java.util.Locale.getDefault().country}", AppLog.Tag.INIT)
        AppLog.i("data folder: ${AppPaths.dataDir}", AppLog.Tag.INIT)
        repository.data.value.let { AppLog.i("loaded ${it.subscriptions.size} subscriptions, ${it.profiles.size} servers", AppLog.Tag.SUBSCRIPTION) }
        // Left over from a crash while connected: give the user their proxy settings back.
        if (SystemProxy.hasStaleBackup) SystemProxy.restore()
        scope.launch {
            val state = withContext(Dispatchers.IO) { ServiceManager.state() }
            _serviceState.value = state
            if (state == ServiceManager.State.RUNNING || state == ServiceManager.State.NEEDS_UPDATE) {
                CoreClient.useService(true)
                // A tunnel left by a previous run of the app (it crashed): start clean.
                runCatching { CoreClient.stop() }
            }
            runCatching { CoreClient.setup(AppPaths.coreDir.absolutePath) }
                .onSuccess { AppLog.i("Xray ${CoreClient.xrayVersion}, assets ${AppPaths.coreDir}", AppLog.Tag.CORE) }
                .onFailure { AppLog.e("core setup", it, AppLog.Tag.CORE) }
            updateOnStart()
            if (settings.pingOnOpen.value) pingAll()
            val reconnect = autostarted && settings.autostart.value && settings.wasConnected.value
            if (reconnect || settings.connectOnOpen.value) connection.connect()
        }
        scope.launch { backgroundUpdates() }
    }

    /**
     * Installs (or updates) the LimCore service: one UAC prompt, then TUN works without
     * running the app as administrator. [connectAfter] connects once it's up.
     */
    fun installService(connectAfter: Boolean = false) = scope.launch {
        if (_serviceBusy.value) return@launch
        _serviceBusy.value = true
        try {
            val wasUp = connection.isUp
            if (wasUp) connection.disconnect().join()
            val ok = withContext(Dispatchers.IO) { ServiceManager.install() }
            if (!ok) {
                showMessage("Служба не установлена")
                return@launch
            }
            // The service needs a moment to open its pipe.
            val reachable = withContext(Dispatchers.IO) {
                (1..50).any { Thread.sleep(200); ServicePipe.reachable() }
            }
            _serviceState.value = withContext(Dispatchers.IO) { ServiceManager.state() }
            if (!reachable) {
                showMessage("Служба установлена, но не отвечает")
                return@launch
            }
            CoreClient.useService(true)
            runCatching { CoreClient.setup(AppPaths.coreDir.absolutePath) }
            AppLog.i("service installed and reachable", AppLog.Tag.SERVICE)
            showMessage("Служба LimCore установлена")
            if (connectAfter || wasUp) connection.connect()
        } finally {
            _serviceBusy.value = false
        }
    }

    fun uninstallService() = scope.launch {
        if (_serviceBusy.value) return@launch
        _serviceBusy.value = true
        try {
            if (connection.isUp) connection.disconnect().join()
            val ok = withContext(Dispatchers.IO) { ServiceManager.uninstall() }
            if (ok) {
                CoreClient.useService(false)
                runCatching { CoreClient.setup(AppPaths.coreDir.absolutePath) }
                if (desktop.tunnelMode.value.usesTun && !WindowsSystem.isAdmin) setTunnelMode(TunnelMode.SYSTEM_PROXY)
            }
            _serviceState.value = withContext(Dispatchers.IO) { ServiceManager.state() }
        } finally {
            _serviceBusy.value = false
        }
    }

    /** Android's ConnectionMode drives ConnectionOptions: PROXY unless the desktop runs a TUN. */
    fun syncConnectionMode() {
        val mode = if (desktop.tunnelMode.value.usesTun) ConnectionMode.VPN else ConnectionMode.PROXY
        if (settings.connectionMode.value != mode) settings.connectionMode.set(mode)
    }

    fun setTunnelMode(mode: TunnelMode) {
        if (desktop.tunnelMode.value == mode) return
        desktop.tunnelMode.set(mode)
        syncConnectionMode()
        connection.reconnectIfActive()
    }

    fun select(profile: Profile) {
        repository.select(profile.id)
        connection.reconnectIfActive()
    }

    fun showMessage(text: String) {
        _message.value = text
    }

    fun consumeMessage() {
        _message.value = null
    }

    /** Pasted text: a subscription URL, share links, Xray JSON or a limcore:// / happ:// link. */
    fun import(text: String) = launchWithErrors {
        val trimmed = text.trim()
        if (handleDeepLink(trimmed)) return@launchWithErrors
        val before = repository.data.value.subscriptions.map { it.id }.toSet()
        val count = repository.import(trimmed)
        showMessage("Добавлено серверов: $count")
        repository.data.value.subscriptions.filter { it.id !in before }.forEach { pingGroup(it.id) }
    }

    /** limcore://, happ:// links (from the clipboard or a second launch); true if it was one. */
    fun handleDeepLink(text: String): Boolean {
        val link = DeepLink.parse(text) ?: return false
        when (link) {
            is DeepLink.Add -> launchWithErrors {
                val count = repository.import(link.payload)
                showMessage("Добавлено серверов: $count")
            }
            is DeepLink.Vpn -> when (link.action) {
                DeepLink.VpnAction.CONNECT -> connection.connect()
                DeepLink.VpnAction.DISCONNECT -> connection.disconnect()
                DeepLink.VpnAction.TOGGLE -> connection.toggle()
            }
            is DeepLink.AddRouting -> {
                val profile = options.addRoutingProfile(link.payload, activate = link.activate)
                showMessage(if (profile != null) "Профиль маршрутизации «${profile.name}» добавлен" else "Не удалось прочитать профиль маршрутизации")
                if (profile != null) connection.reconnectIfActive()
            }
            DeepLink.RoutingOff -> {
                settings.routing.set(settings.routing.value.copy(activeId = null))
                connection.reconnectIfActive()
            }
            DeepLink.Open, DeepLink.Scan -> showRequests.update { it + 1 }
            is DeepLink.Close -> connection.disconnect()
            DeepLink.Encrypted -> showMessage("Зашифрованные ссылки Happ может открыть только сам Happ")
        }
        return true
    }

    /** A subscription from the add window, with its options (name, hidden settings, insecure TLS). */
    fun addSubscription(url: String, options: Subscription) = launchWithErrors {
        AppLog.i("adding subscription ${hostOf(url)}", AppLog.Tag.SUBSCRIPTION)
        val subscription = repository.addSubscription(url, options)
        val count = repository.data.value.profiles.count { it.subscriptionId == subscription.id }
        AppLog.i("subscription ${subscription.title}: $count servers", AppLog.Tag.SUBSCRIPTION)
        showMessage("Добавлено серверов: $count")
        pingGroup(subscription.id)
    }

    private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/')

    private fun gb(bytes: Long) = "%.1f GB".format(java.util.Locale.ROOT, bytes / 1_073_741_824.0)

    fun refresh(subscriptionId: String, background: Boolean = false) = scope.launch {
        val before = repository.data.value.subscriptions.firstOrNull { it.id == subscriptionId } ?: return@launch
        _refreshing.update { it + subscriptionId }
        AppLog.i("updating ${before.title}", AppLog.Tag.SUBSCRIPTION)
        try {
            val updated = repository.refresh(subscriptionId)
            val count = repository.data.value.profiles.count { it.subscriptionId == subscriptionId }
            val traffic = if (updated.total > 0 || updated.upload + updated.download > 0) {
                ", traffic ${gb(updated.upload + updated.download)} of ${if (updated.total > 0) gb(updated.total) else "∞"}"
            } else {
                ""
            }
            if (background && settings.subscriptionUpdateNotifications.value) {
                notifier(updated.title, "Подписка обновлена: серверов $count")
            }
            AppLog.i("${updated.title}: $count servers$traffic, next update in ${updated.updateIntervalHours.takeIf { it > 0 } ?: "?"} h", AppLog.Tag.SUBSCRIPTION)
        } catch (e: Exception) {
            AppLog.e("${before.title} not updated", e, AppLog.Tag.SUBSCRIPTION)
            showMessage(e.message ?: e.toString())
        } finally {
            _refreshing.update { it - subscriptionId }
        }
    }

    fun refreshAll() = repository.data.value.subscriptions.forEach { refresh(it.id) }

    fun deleteSubscription(id: String) = repository.deleteSubscription(id)

    fun deleteProfile(id: String) = repository.deleteProfile(id)

    /** The server whose config is open in Happ's "Редактирование конфигурации сервера" window. */
    val editingProfile = MutableStateFlow<String?>(null)

    /** Saves an edited server once Xray accepts its config; returns an error message or null. */
    suspend fun saveProfileJson(profileId: String, name: String, configJson: String): String? = withContext(Dispatchers.IO) {
        try {
            val adapted = com.limcore.vpn.xray.XrayConfigBuilder.adaptJson(configJson, com.limcore.vpn.xray.LocalInbound.Socks(1, "check", "check"))
            CoreClient.check(adapted)
            repository.saveProfile(profileId, name, configJson)
            AppLog.i("server $name edited", AppLog.Tag.UI)
            if (repository.data.value.selectedProfileId == profileId) connection.reconnectIfActive()
            null
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    fun updateSubscription(id: String, change: (Subscription) -> Subscription) = repository.updateSubscription(id, change)

    private val testing = mutableSetOf<String>()

    fun pingProfiles(profiles: List<Profile>) {
        val fresh = synchronized(testing) { profiles.filter { testing.add(it.id) } }
        if (fresh.isEmpty()) return
        _pings.update { pings -> pings + fresh.associate { it.id to null } }
        fresh.forEach { profile ->
            scope.launch {
                val ms = try {
                    pinger.delay(profile)
                } finally {
                    synchronized(testing) { testing.remove(profile.id) }
                }
                _pings.update { it + (profile.id to ms) }
            }
        }
    }

    fun pingGroup(groupId: String) =
        pingProfiles(repository.data.value.profiles.filter { (it.subscriptionId ?: MANUAL_GROUP) == groupId })

    fun pingAll() = pingProfiles(repository.data.value.profiles)

    private suspend fun updateOnStart() {
        val everyOnOpen = settings.subscriptionUpdateOnStart.value
        repository.data.value.subscriptions.filter { everyOnOpen || it.updateOnOpen }.forEach { refresh(it.id).join() }
    }

    /** Hourly check; a subscription is updated when its interval (own, provider's or global) has passed. */
    private suspend fun backgroundUpdates() {
        while (true) {
            delay(60 * 60 * 1000L)
            if (!settings.subscriptionAutoUpdate.value) continue
            val now = System.currentTimeMillis()
            repository.data.value.subscriptions.filter { it.autoUpdate }.forEach { s ->
                val hours = s.autoUpdateHours.takeIf { it > 0 }
                    ?: settings.subscriptionIntervalHours.value.takeIf { it > 0 }
                    ?: s.updateIntervalHours.takeIf { it > 0 }
                    ?: 24
                if (now - s.updatedAt >= hours * 3_600_000L) refresh(s.id, background = true)
            }
        }
    }

    private fun launchWithErrors(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: Exception) {
            AppLog.e("action failed", e)
            showMessage(e.message ?: e.toString())
        }
    }

    /** Ctrl+R: logs and a summary in a zip in Downloads, shown in Explorer. */
    fun createReport() = launchWithErrors {
        val file = withContext(Dispatchers.IO) { com.limcore.desktop.core.Report.create(this@DesktopApp) }
        showMessage("Отчёт сохранён: ${file.name}")
        runCatching { ProcessBuilder("explorer.exe", "/select,", file.absolutePath).start() }
    }

    /** Before the process exits. */
    fun shutdown() {
        connection.shutdown()
        trafficStats.flush()
        CoreClient.shutdown()
    }

    companion object {
        /** From desktop/build.gradle.kts (appVersion), passed to the JVM by the launcher. */
        val APP_VERSION: String = System.getProperty("limcore.version") ?: "dev"
        const val MANUAL_GROUP = "manual"

        /** Response headers worth noting in the subscription log (their names, not values). */
        private val PROVIDER_HEADERS_LOGGED = setOf(
            "profile-title", "subscription-userinfo", "profile-update-interval", "support-url", "profile-web-page-url",
            "announce", "routing", "hide-settings", "ping-type", "fragmentation-enable", "mux-enable", "new-url", "fallback-url",
        )
    }
}

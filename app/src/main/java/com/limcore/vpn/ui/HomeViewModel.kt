package com.limcore.vpn.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.data.AutoConnectType
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ProfileException
import com.limcore.vpn.data.ProfileProblem
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionLinks
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.telemetry.ReportProblem
import com.limcore.vpn.telemetry.TelemetryException
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.CoreEnvironment
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.Pinger
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.withAppLanguage
import com.limcore.vpn.xray.LocalInbound
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import javax.net.ssl.SSLException

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = application.app.repository

    data class Report(
        val code: String? = null,
        val error: ReportProblem? = null,
        val status: Int? = null,
        val sent: Int = 0,
        val total: Int = 0,
    )
    private val _report = MutableStateFlow<Report?>(null)
    val report = _report.asStateFlow()
    private var reportJob: Job? = null

    fun sendReport(collect: () -> Map<String, String>) {
        if (!_report.compareAndSet(null, Report())) return
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val owner = this
            _report.value = try {
                val code = withContext(Dispatchers.IO) {
                    getApplication<Application>().app.telemetry.sendDiagnostic(collect(), checkActive = {
                        ensureActive()
                    }) { sent, total ->
                        owner.launch { _report.value = Report(sent = sent, total = total) }
                    }
                }
                Report(code = code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TelemetryException) {
                Report(error = e.problem, status = e.status)
            } catch (_: Exception) {
                Report(error = ReportProblem.INCOMPLETE)
            }
        }
        reportJob = job
        job.start()
    }

    fun closeReport() {
        reportJob?.cancel()
        reportJob = null
        _report.value = null
    }

    val data = repository.data
    val status = VpnController.statusFlow
    val traffic = VpnController.trafficFlow

    /** Latency per profile id: null while measuring, [Pinger.FAILED] on timeout. */
    private val scheduler = PingScheduler(viewModelScope, Pinger.PARALLELISM) { profile, interactive ->
        try {
            Pinger.delay(application, profile, interactive)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.e("delay test", e)
            Pinger.FAILED
        }
    }
    val pings = scheduler.pings

    private val _collapsed = MutableStateFlow(application.app.settings.collapsedGroups.value)
    val collapsed: StateFlow<Set<String>> = _collapsed.asStateFlow()

    private val _refreshing = MutableStateFlow<Set<String>>(emptySet())
    val refreshing: StateFlow<Set<String>> = _refreshing.asStateFlow()
    private val pingCancellations = mutableMapOf<String, Int>()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Set when a subscription asks to connect on open; the activity starts the VPN (it holds the permission flow). */
    private val _connectRequest = MutableStateFlow(false)
    val connectRequest: StateFlow<Boolean> = _connectRequest.asStateFlow()

    private var autoConnectAllowed = true

    fun userTookControl() {
        autoConnectAllowed = false
        _connectRequest.value = false
    }

    fun consumeConnectRequest() {
        _connectRequest.value = false
    }

    /** subscription-autoconnect: pick a server of that subscription and connect. */
    private suspend fun autoConnect() {
        if (!autoConnectAllowed || status.value.state != VpnState.DISCONNECTED) return
        val settings = getApplication<Application>().app.settings
        // The provider's subscription-autoconnect wins; else Settings → Subscriptions → Connect on open.
        val subscription = data.value.subscriptions.firstOrNull { it.autoConnect }
        if (subscription == null && !settings.connectOnOpen.value) return
        val snapshot = data.value
        val groupId = snapshot.autoConnectGroup() ?: return
        val profiles = snapshot.groupProfiles(groupId)
        val cancellations = pingCancellationCount(groupId)
        if (profiles.isEmpty()) return
        val type = subscription?.autoConnectType ?: settings.connectTo.value
        val chosen = when (type) {
            AutoConnectType.LAST_USED -> profiles.firstOrNull { it.id == data.value.selectedProfileId } ?: profiles.first()
            AutoConnectType.RANDOM -> profiles.random()
            AutoConnectType.LOWEST_DELAY -> {
                if (cancellations != 0) return
                scheduler.enqueue(profiles, onlyMissing = true).join()
                // Delays may already be measuring (ping on open); wait for those too.
                val pings = scheduler.pings.first { map -> profiles.none { map.containsKey(it.id) && map[it.id] == null } }
                profiles.filter { (pings[it.id] ?: -1) >= 0 }.minByOrNull { pings[it.id]!! } ?: profiles.first()
            }
        }
        // The user may have picked a server, stopped the sweep or edited this group while we waited.
        if (!autoConnectAllowed || status.value.state != VpnState.DISCONNECTED ||
            pingCancellationCount(groupId) != cancellations || chosen !in data.value.groupProfiles(groupId)) return
        repository.select(chosen.id)
        _connectRequest.value = true
    }

    fun showMessage(text: String) {
        _message.value = text
    }

    fun consumeMessage() {
        _message.value = null
        VpnController.clearError()
    }

    fun select(profile: Profile) {
        userTookControl()
        if (profile !in data.value.profiles) return
        if (profile.id == data.value.selectedProfileId && status.value.profileId == profile.id) return
        repository.select(profile.id)
        // Switch servers on the fly while connected.
        if (status.value.state != VpnState.DISCONNECTED) LimVpnService.start(getApplication())
    }

    fun toggleCollapsed(groupId: String) = _collapsed.update { if (groupId in it) it - groupId else it + groupId }

    fun setAllCollapsed(collapsed: Boolean) {
        _collapsed.value = if (collapsed) groupIds() else emptySet()
    }

    private fun groupIds() = buildSet {
        add(MANUAL_GROUP)
        data.value.subscriptions.forEach { add(it.id) }
        data.value.groups.forEach { add(it.id) }
    }

    /** A subscription whose server's certificate failed: offered again without the check (Happ asks the same). */
    private val _insecureOffer = MutableStateFlow<Pair<String, Subscription?>?>(null)
    val insecureOffer: StateFlow<Pair<String, Subscription?>?> = _insecureOffer.asStateFlow()

    /** B4: a link with reset-app=1 waits here (without the mark) for the user's answer. */
    private val _resetOffer = MutableStateFlow<Pair<String, Subscription?>?>(null)
    val resetOffer: StateFlow<Pair<String, Subscription?>?> = _resetOffer.asStateFlow()

    /** [options] are the choices of the add sheet (name, hide settings, insecure TLS…). */
    fun addSubscription(url: String, options: Subscription? = null) = launchWithErrors {
        SubscriptionLinks.resetDemand(SubscriptionLinks.decoded(url))?.let { clean ->
            _resetOffer.value = clean to options
            return@launchWithErrors
        }
        val subscription = try {
            repository.addSubscription(url.trim(), options)
        } catch (e: Exception) {
            if (options?.allowInsecure != true && generateSequence<Throwable>(e) { it.cause }.any { it is SSLException }) {
                AppLog.e("subscription TLS failed", e)
                _insecureOffer.value = url to options
                return@launchWithErrors
            }
            throw e
        }
        pingGroup(subscription.id)
    }

    /** The user agreed: the same subscription with "Allow insecure" on. */
    fun retryInsecure() {
        val (url, options) = _insecureOffer.value ?: return
        _insecureOffer.value = null
        addSubscription(url, (options ?: Subscription(id = "", url = url, name = "")).copy(allowInsecure = true))
    }

    /** B4 accepted: subscriptions, servers, routing and settings are wiped, then the link is added. */
    fun resetAndAdd() {
        val (url, options) = _resetOffer.value ?: return
        _resetOffer.value = null
        val app = getApplication<Application>().app
        AppLog.i("a subscription asked for a reset: everything is wiped")
        LimVpnService.stop(getApplication())
        app.routing.clearAll()
        repository.clearAll()
        app.settings.reset()
        addSubscription(url, options)
    }

    fun dismissReset() {
        _resetOffer.value = null
    }

    fun dismissInsecure() {
        _insecureOffer.value = null
    }

    fun updateSubscription(subscriptionId: String, change: (Subscription) -> Subscription) =
        repository.updateSubscription(subscriptionId, change)

    fun togglePin(subscriptionId: String) = repository.updateSubscription(subscriptionId) { it.copy(pinned = !it.pinned) }

    /** Saves an edited server; returns an error message or null. */
    suspend fun saveProfile(profileId: String, name: String, configJson: String): String? = withContext(Dispatchers.IO) {
        try {
            // Xray itself checks the config (as the tunnel will run it) before it's stored.
            CoreEnvironment.prepare(getApplication())
            val adapted = XrayConfigBuilder.adaptJson(configJson, LocalInbound.Socks(1, "check", "check"))
            Libcore.checkConfig(adapted)
            repository.saveProfile(profileId, name, configJson)
            null
        } catch (e: Exception) {
            errorText(e)
        }
    }

    /** Adds a server typed into the manual entry form once Xray accepts its config. */
    suspend fun addManualServer(configJson: String): String? = withContext(Dispatchers.IO) {
        try {
            CoreEnvironment.prepare(getApplication())
            Libcore.checkConfig(XrayConfigBuilder.adaptJson(configJson, LocalInbound.Socks(1, "check", "check")))
            repository.import(configJson)
            null
        } catch (e: Exception) {
            errorText(e)
        }
    }

    // Keep an external profile in memory while the user confirms the new endpoint.
    private val _wireGuardOffer = MutableStateFlow<ImportedServer.XrayJson?>(null)
    val wireGuardOffer = _wireGuardOffer.asStateFlow()

    fun offerWireGuard(server: ImportedServer.XrayJson?) {
        _wireGuardOffer.value = server
    }

    fun import(text: String) = launchWithErrors {
        SubscriptionLinks.resetDemand(SubscriptionLinks.decoded(text))?.let { clean ->
            _resetOffer.value = clean to null
            return@launchWithErrors
        }
        val count = repository.import(text)
        _message.value = getApplication<Application>().withAppLanguage().resources.getQuantityString(R.plurals.imported, count, count)
    }

    fun refresh(subscriptionId: String) = launchWithErrors {
        setRefreshing(_refreshing.value + subscriptionId)
        val updated = try {
            repository.refresh(subscriptionId)
        } finally {
            setRefreshing(_refreshing.value - subscriptionId)
        }
        announceUpdated(listOf(updated))
        _justUpdated.update { it + subscriptionId }
        delay(1500)
        _justUpdated.update { it - subscriptionId }
    }

    /** "Subscription … updated" at the top of the home screen (as in Happ), after updates the user sees. */
    private fun announceUpdated(updated: List<Subscription>) {
        if (updated.isEmpty() || !getApplication<Application>().app.settings.subscriptionUpdateMessages.value) return
        val res = getApplication<Application>().withAppLanguage().resources
        _message.value = if (updated.size == 1) {
            res.getString(R.string.subscription_updated, updated[0].title)
        } else {
            res.getQuantityString(R.plurals.subscriptions_updated, updated.size, updated.size)
        }
    }

    private val _justUpdated = MutableStateFlow<Set<String>>(emptySet())
    val justUpdated: StateFlow<Set<String>> = _justUpdated.asStateFlow()

    fun deleteSubscription(subscriptionId: String) = repository.deleteSubscription(subscriptionId)

    fun deleteProfiles(profiles: List<Profile>) = repository.deleteProfiles(profiles.mapTo(hashSetOf()) { it.id })

    fun deleteProfile(profileId: String) = repository.deleteProfile(profileId)

    fun createGroup(name: String) = repository.createGroup(name)

    fun renameGroup(groupId: String, name: String) = repository.renameGroup(groupId, name)

    fun deleteGroup(groupId: String) = repository.deleteGroup(groupId)

    fun moveToGroup(profileId: String, groupId: String?) = repository.moveToGroup(profileId, groupId)

    private fun setRefreshing(ids: Set<String>) {
        _refreshing.value = ids
        scheduler.discardObsolete(data.value.profiles, ids)
    }

    init {
        viewModelScope.launch {
            application.app.expandRequests.collect { id -> _collapsed.update { it - id } }
        }
        viewModelScope.launch {
            var previous: List<Profile>? = null
            data.collect { snapshot ->
                if (previous === snapshot.profiles) return@collect
                previous = snapshot.profiles
                scheduler.discardObsolete(snapshot.profiles, _refreshing.value)
            }
        }
        // Folded groups stay folded after the app is closed (only groups that still exist are kept).
        viewModelScope.launch {
            _collapsed.collect { folded ->
                application.app.settings.collapsedGroups.set(folded.intersect(groupIds()))
            }
        }
        viewModelScope.launch {
            val everyOnOpen = application.app.settings.subscriptionUpdateOnStart.value
            val onOpen = data.value.subscriptions.filter { everyOnOpen || it.updateOnOpen }.map { it.id }.toSet()
            if (onOpen.isNotEmpty()) {
                setRefreshing(_refreshing.value + onOpen)
                try {
                    announceUpdated(SubscriptionUpdater.updateDue(application) { it.id in onOpen })
                } finally {
                    setRefreshing(_refreshing.value - onOpen)
                }
            }
            // Providers can ask for fresh delays whenever the app is opened.
            val pingAll = application.app.settings.pingOnOpen.value
            val requested = data.value.pingsOnOpen(pingAll, pingCancellations.keys)
            if (requested.isNotEmpty()) scheduler.enqueue(requested, onlyMissing = true)
            autoConnect()
            SubscriptionUpdater.notifyExpiring(application)
        }
    }

    /** A swipe gets its own slot and replaces this row's pending background measurement. */
    fun pingProfile(profile: Profile) {
        scheduler.swipe(profile)
    }

    fun pingGroup(groupId: String) {
        scheduler.enqueue(data.value.groupProfiles(groupId))
    }

    // A group can also be cancelled from its menu while the header is visible.
    fun pingCancellationCount(groupId: String) = pingCancellations[groupId] ?: 0

    fun cancelPing(groupId: String) {
        pingCancellations[groupId] = pingCancellationCount(groupId) + 1
        scheduler.cancel(groupId, data.value.groupProfiles(groupId).map { it.id })
    }

    private fun errorText(error: Exception): String {
        val message = when (error) {
            is ProfileException -> when (error.problem) {
                ProfileProblem.INVALID_URL -> R.string.subscription_url_error
                ProfileProblem.MULTIPLE_URLS -> R.string.import_one_url
                ProfileProblem.ONE_CONFIG_REQUIRED -> R.string.import_one_config
                ProfileProblem.NO_CONFIGS -> R.string.import_no_configs
                ProfileProblem.EMPTY_SUBSCRIPTION -> R.string.import_empty_subscription
                ProfileProblem.INCOMPLETE_DOWNLOAD -> R.string.import_incomplete_subscription
                ProfileProblem.DUPLICATE -> R.string.import_duplicate
                ProfileProblem.DEVICE_LIMIT -> R.string.import_device_limit
                ProfileProblem.HWID_REQUIRED -> R.string.import_hwid_required
            }
            is java.net.UnknownHostException -> R.string.network_unknown_host
            is java.net.SocketTimeoutException -> R.string.network_timeout
            is java.net.ConnectException -> R.string.network_connect_error
            else -> return error.message ?: error.toString()
        }
        return getApplication<Application>().withAppLanguage().getString(message)
    }

    private fun launchWithErrors(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e("action failed", e)
                _message.value = errorText(e)
            }
        }
    }

    companion object {
        /** Group id for servers added by hand rather than from a subscription. */
        const val MANUAL_GROUP = "manual"
    }
}

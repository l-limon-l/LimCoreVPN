package com.limcore.vpn.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionLinks
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.Pinger
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import com.limcore.vpn.data.AutoConnectType
import com.limcore.vpn.vpn.CoreEnvironment
import com.limcore.vpn.xray.LocalInbound
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import libcore.Libcore
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.net.ssl.SSLException

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = application.app.repository

    data class Report(val code: String? = null, val error: String? = null)
    private val _report = MutableStateFlow<Report?>(null)
    val report = _report.asStateFlow()

    fun sendReport(collect: () -> Map<String, String>) {
        if (!_report.compareAndSet(null, Report())) return
        viewModelScope.launch {
            _report.value = try {
                val code = withContext(Dispatchers.IO) {
                    getApplication<Application>().app.telemetry.sendDiagnostic(collect())
                }
                Report(code = code)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Report(error = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun closeReport() {
        if (_report.value != Report()) _report.value = null
    }

    val data = repository.data
    val status = VpnController.statusFlow
    val traffic = VpnController.trafficFlow

    /** Latency per profile id: null while measuring, [Pinger.FAILED] on timeout. */
    private val _pings = MutableStateFlow<Map<String, Long?>>(emptyMap())
    val pings: StateFlow<Map<String, Long?>> = _pings.asStateFlow()

    private val _collapsed = MutableStateFlow(application.app.settings.collapsedGroups.value)
    val collapsed: StateFlow<Set<String>> = _collapsed.asStateFlow()

    private val _refreshing = MutableStateFlow<Set<String>>(emptySet())
    val refreshing: StateFlow<Set<String>> = _refreshing.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Set when a subscription asks to connect on open; the activity starts the VPN (it holds the permission flow). */
    private val _connectRequest = MutableStateFlow(false)
    val connectRequest: StateFlow<Boolean> = _connectRequest.asStateFlow()

    fun consumeConnectRequest() {
        _connectRequest.value = false
    }

    /** subscription-autoconnect: pick a server of that subscription and connect. */
    private suspend fun autoConnect() {
        if (status.value.state != VpnState.DISCONNECTED) return
        val settings = getApplication<Application>().app.settings
        // The provider's subscription-autoconnect wins; else Settings → Subscriptions → Connect on open.
        val subscription = data.value.subscriptions.firstOrNull { it.autoConnect }
        if (subscription == null && !settings.connectOnOpen.value) return
        val groupId = subscription?.id
            ?: data.value.profiles.firstOrNull { it.id == data.value.selectedProfileId }?.let { it.subscriptionId ?: MANUAL_GROUP }
            ?: data.value.subscriptions.firstOrNull()?.id
            ?: MANUAL_GROUP
        val profiles = data.value.profiles.filter { (it.subscriptionId ?: MANUAL_GROUP) == groupId }
        if (profiles.isEmpty()) return
        val type = subscription?.autoConnectType ?: settings.connectTo.value
        val chosen = when (type) {
            AutoConnectType.LAST_USED -> profiles.firstOrNull { it.id == data.value.selectedProfileId } ?: profiles.first()
            AutoConnectType.RANDOM -> profiles.random()
            AutoConnectType.LOWEST_DELAY -> {
                pingGroup(groupId)
                // Delays may already be measuring (ping on open); wait for those too.
                val pings = _pings.first { map -> profiles.none { map.containsKey(it.id) && map[it.id] == null } }
                profiles.filter { (pings[it.id] ?: -1) >= 0 }.minByOrNull { pings[it.id]!! } ?: profiles.first()
            }
        }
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
            e.message ?: e.toString()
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
            e.message ?: e.toString()
        }
    }

    fun import(text: String) = launchWithErrors {
        SubscriptionLinks.resetDemand(SubscriptionLinks.decoded(text))?.let { clean ->
            _resetOffer.value = clean to null
            return@launchWithErrors
        }
        val count = repository.import(text)
        _message.value = getApplication<Application>().resources.getQuantityString(R.plurals.imported, count, count)
    }

    fun refresh(subscriptionId: String) = launchWithErrors {
        _refreshing.update { it + subscriptionId }
        val updated = try {
            repository.refresh(subscriptionId)
        } finally {
            _refreshing.update { it - subscriptionId }
        }
        announceUpdated(listOf(updated))
        _justUpdated.update { it + subscriptionId }
        delay(1500)
        _justUpdated.update { it - subscriptionId }
    }

    /** "Subscription … updated" at the top of the home screen (as in Happ), after updates the user sees. */
    private fun announceUpdated(updated: List<Subscription>) {
        if (updated.isEmpty() || !getApplication<Application>().app.settings.subscriptionUpdateMessages.value) return
        val res = getApplication<Application>().resources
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

    /** Profiles whose delay test is running; a new request for them is ignored. */
    private val pingJobs = mutableMapOf<String, Job>()
    private val interactivePings = mutableSetOf<String>()
    private val queue = PingQueue()
    private var flushJob: Job? = null

    // After every property: viewModelScope runs on Main.immediate, so until its first suspension
    // this coroutine runs inside the constructor (with nothing to refresh, straight into pingGroup).
    init {
        viewModelScope.launch {
            application.app.expandRequests.collect { id -> _collapsed.update { it - id } }
        }
        // Folded groups stay folded after the app is closed (only groups that still exist are kept).
        viewModelScope.launch {
            _collapsed.collect { folded -> application.app.settings.collapsedGroups.set(folded.filter { it in groupIds() }.toSet()) }
        }
        viewModelScope.launch {
            val everyOnOpen = application.app.settings.subscriptionUpdateOnStart.value
            val onOpen = data.value.subscriptions.filter { everyOnOpen || it.updateOnOpen }.map { it.id }.toSet()
            if (onOpen.isNotEmpty()) {
                _refreshing.value = onOpen
                try {
                    announceUpdated(SubscriptionUpdater.updateDue(application) { it.id in onOpen })
                } finally {
                    _refreshing.value = emptySet()
                }
            }
            // Providers can ask for fresh delays whenever the app is opened.
            val pingAll = application.app.settings.pingOnOpen.value
            val onOpenIds = data.value.subscriptions.filter { it.pingOnOpen }.mapTo(hashSetOf()) { it.id }
            if (pingAll || onOpenIds.isNotEmpty()) {
                enqueue(data.value.profiles.filter { pingAll || it.subscriptionId in onOpenIds })
            }
            autoConnect()
            SubscriptionUpdater.notifyExpiring(application)
        }
    }

    /** A swipe gets its own slot and replaces this row's pending background measurement. */
    fun pingProfile(profile: Profile) {
        if (profile.id in interactivePings) return
        queue.remove(profile.id)
        pingJobs.remove(profile.id)?.cancel()
        startPing(profile, interactive = true)
        pump()
    }

    private fun groupProfiles(groupId: String): List<Profile> {
        val groupIds = data.value.groups.map { it.id }.toSet()
        return data.value.profiles.filter {
            (it.subscriptionId ?: it.groupId?.takeIf { id -> id in groupIds } ?: MANUAL_GROUP) == groupId
        }
    }

    fun pingGroup(groupId: String) = enqueue(groupProfiles(groupId))

    // A group can also be cancelled from its menu while the header is visible.
    private val pingCancellations = mutableMapOf<String, Int>()
    fun pingCancellationCount(groupId: String) = pingCancellations[groupId] ?: 0

    fun cancelPing(groupId: String) {
        pingCancellations[groupId] = pingCancellationCount(groupId) + 1
        val ids = groupProfiles(groupId).map { it.id }
        for (id in ids) {
            interactivePings.remove(id)
            // Detach before cancellation so late native replies cannot overwrite a retry.
            pingJobs.remove(id)?.cancel()
        }
        _pings.value = queue.cancel(ids, _pings.value)
        pump()
    }

    private fun enqueue(profiles: List<Profile>) {
        val pending = queue.add(profiles, pingJobs.keys)
        if (pending.isEmpty()) return
        _pings.value = queue.markPending(pending, _pings.value)
        pump()
    }

    // Only create as many background jobs as the probe pool can actually run.
    private fun pump() {
        while (viewModelScope.isActive && pingJobs.size - interactivePings.size < Pinger.PARALLELISM) {
            startPing(queue.next() ?: break, interactive = false)
        }
    }

    private fun publishResults() {
        flushJob = null
        _pings.value = queue.mergeInto(_pings.value)
    }

    private fun startPing(profile: Profile, interactive: Boolean) {
        if (interactive) {
            _pings.value = queue.markPending(listOf(profile.id), _pings.value)
            interactivePings.add(profile.id)
        }
        lateinit var task: Job
        // Register before starting: an older cancelled job must never overwrite this result.
        task = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val ms = withContext(Dispatchers.IO) {
                    try {
                        Pinger.delay(getApplication(), profile, interactive)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        runCatching { AppLog.e("delay ${profile.name}", e) }
                        Pinger.FAILED
                    }
                }
                if (pingJobs[profile.id] === task) {
                    queue.complete(profile.id, ms)
                    if (interactive || (pingJobs.size == 1 && queue.isEmpty)) {
                        flushJob?.cancel()
                        publishResults()
                    } else if (flushJob == null) {
                        flushJob = viewModelScope.launch {
                            delay(120)
                            publishResults()
                        }
                    }
                }
            } finally {
                if (pingJobs[profile.id] === task) {
                    pingJobs.remove(profile.id)
                    interactivePings.remove(profile.id)
                    pump()
                }
            }
        }
        pingJobs[profile.id] = task
        task.start()
    }

    private fun launchWithErrors(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                AppLog.e("action failed", e)
                _message.value = e.message ?: e.toString()
            }
        }
    }

    companion object {
        /** Group id for servers added by hand rather than from a subscription. */
        const val MANUAL_GROUP = "manual"
    }
}

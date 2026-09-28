package com.limcore.vpn.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.vpn.AppLog
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.Pinger
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class HomeViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = application.app.repository

    val data = repository.data
    val status = VpnController.statusFlow
    val traffic = VpnController.trafficFlow

    /** Latency per profile id: null while measuring, [Pinger.FAILED] on timeout. */
    private val _pings = MutableStateFlow<Map<String, Long?>>(emptyMap())
    val pings: StateFlow<Map<String, Long?>> = _pings.asStateFlow()

    private val _collapsed = MutableStateFlow<Set<String>>(emptySet())
    val collapsed: StateFlow<Set<String>> = _collapsed.asStateFlow()

    private val _refreshing = MutableStateFlow<Set<String>>(emptySet())
    val refreshing: StateFlow<Set<String>> = _refreshing.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        viewModelScope.launch {
            if (application.app.settings.subscriptionUpdateOnStart.value) {
                _refreshing.value = data.value.subscriptions.map { it.id }.toSet()
                SubscriptionUpdater.updateDue(application, force = true)
                _refreshing.value = emptySet()
            }
            // Providers can ask for fresh delays whenever the app is opened.
            data.value.subscriptions.filter { it.pingOnOpen }.forEach { pingGroup(it.id) }
        }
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

    private fun groupIds() = data.value.subscriptions.map { it.id }.toSet() + MANUAL_GROUP

    fun addSubscription(url: String) = launchWithErrors {
        val subscription = repository.addSubscription(url.trim())
        pingGroup(subscription.id)
    }

    fun import(text: String) = launchWithErrors {
        val count = repository.import(text)
        _message.value = getApplication<Application>().resources.getQuantityString(R.plurals.imported, count, count)
    }

    fun refresh(subscriptionId: String) = launchWithErrors {
        _refreshing.update { it + subscriptionId }
        try {
            repository.refresh(subscriptionId)
        } finally {
            _refreshing.update { it - subscriptionId }
        }
    }

    fun deleteSubscription(subscriptionId: String) = repository.deleteSubscription(subscriptionId)

    fun deleteProfile(profileId: String) = repository.deleteProfile(profileId)

    /** Measures latency of every server of a subscription (or of the manual group). */
    fun pingGroup(groupId: String) {
        val profiles = data.value.profiles.filter { (it.subscriptionId ?: MANUAL_GROUP) == groupId }
        _pings.update { pings -> pings + profiles.associate { it.id to null } }
        val limit = Semaphore(PING_PARALLELISM)
        viewModelScope.launch {
            profiles.map { profile ->
                async {
                    val ms = limit.withPermit { Pinger.delay(getApplication(), profile) }
                    _pings.update { it + (profile.id to ms) }
                }
            }.awaitAll()
        }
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
        /** Each test runs its own Xray instance, so keep memory in check. */
        private const val PING_PARALLELISM = 6
    }
}

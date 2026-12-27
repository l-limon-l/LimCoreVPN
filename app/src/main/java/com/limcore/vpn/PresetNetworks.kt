package com.limcore.vpn

import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.content.pm.PackageManager
import android.Manifest
import com.limcore.vpn.data.NetworkRules
import com.limcore.vpn.data.NetworkAction
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.VpnState
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.ConnectionPreset
import com.limcore.vpn.vpn.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun LimCoreApp.applyPreset(preset: ConnectionPreset): Boolean {
    val server = repository.data.value.profiles.firstOrNull { it.id == preset.server } ?: return false
    val owner = ConnectionOptions.ownerOf(server)
    val route = preset.route?.let { id ->
        routing.store.value.owner(owner)?.profiles?.firstOrNull { it.profile.id == id } ?: return false
    }
    if (preset.routingEnabled && route == null) return false
    if (route != null) routing.select(owner, route.profile.name)
    if (!routing.isJsonOwner(owner) && routing.store.value.owner(owner) != null) {
        routing.setEnabled(owner, preset.routingEnabled)
    }
    repository.select(server.id)
    preset.restore(settings)
    VpnController.reconnect()
    return true
}

@Suppress("DEPRECATION")
internal fun LimCoreApp.currentSsid(): String? {
    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
    val unknown = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) WifiManager.UNKNOWN_SSID else "<unknown ssid>"
    return runCatching { getSystemService(WifiManager::class.java)?.connectionInfo?.ssid }
        .getOrNull()?.removeSurrounding("\"")?.takeUnless { it.isBlank() || it == unknown }
}

private fun LimCoreApp.runNetworkChoice(kind: String, ssid: String?): Boolean {
    val rule = settings.networkRules.value.resolve(kind, ssid)
    val connected = VpnController.statusFlow.value.state != VpnState.DISCONNECTED
    return when (rule.action) {
        NetworkAction.KEEP -> false
        NetworkAction.APPLY -> settings.presets.value.firstOrNull { it.name == rule.profile }?.let { applyPreset(it) } == true
        NetworkAction.CONNECT -> !connected && repository.selectedProfile != null && !needsVpnConsent() &&
            runCatching { LimVpnService.start(this) }.isSuccess
        NetworkAction.DISCONNECT -> connected && runCatching { LimVpnService.stop(this) }.isSuccess
    }
}

internal fun LimCoreApp.observePresetNetworks() {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return
    // Android propagates underlying transports to VPN capabilities. Ignore VPN interface churn.
    val callback = object : ConnectivityManager.NetworkCallback() {
        private var previous: String? = null
        private var pending: Job? = null
        private var appliedAt = -10_000L

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val kind = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> return
                else -> "other"
            }
            scope.launch(Dispatchers.Main) {
                val rules = settings.networkRules.value
                if (rules.choices.isEmpty()) return@launch
                val ssid = if (kind == NetworkRules.WIFI && rules.choices.keys.any { it.startsWith(NetworkRules.SSID) })
                    currentSsid() else null
                val identity = ssid?.let { NetworkRules.SSID + it } ?: kind
                if (identity == previous) return@launch
                previous = identity
                pending?.cancel()
                pending = launch apply@{
                    delay(maxOf(1000L, appliedAt + 10_000L - SystemClock.elapsedRealtime()))
                    if (manager.activeNetwork == null) return@apply
                    if (runNetworkChoice(kind, ssid)) appliedAt = SystemClock.elapsedRealtime()
                }
            }
        }
    }
    runCatching { manager.registerDefaultNetworkCallback(callback) }
}

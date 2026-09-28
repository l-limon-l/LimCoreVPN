package com.limcore.vpn.vpn

import com.limcore.vpn.data.TrafficAmount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VpnState { DISCONNECTED, CONNECTING, CONNECTED }

data class VpnStatus(
    val state: VpnState = VpnState.DISCONNECTED,
    val profileId: String? = null,
    val profileName: String? = null,
    /** elapsedRealtime of the moment the connection came up. */
    val connectedSince: Long = 0,
    /** Wall-clock time the connection came up (ms). */
    val startedAt: Long = 0,
    val error: String? = null,
)

/** Bytes per second through the tunnel. */
data class Traffic(val download: Long = 0, val upload: Long = 0)

/** Connection state shared between the VPN service and the UI (same process). */
object VpnController {
    internal val status = MutableStateFlow(VpnStatus())

    val statusFlow: StateFlow<VpnStatus> = status.asStateFlow()

    internal val traffic = MutableStateFlow(Traffic())
    val trafficFlow: StateFlow<Traffic> = traffic.asStateFlow()

    /** Bytes of the current connection that went direct (freedom outbounds), not through the proxy. */
    internal val direct = MutableStateFlow(0L)
    val directFlow: StateFlow<Long> = direct.asStateFlow()

    /** Bytes through the tunnel since the current connection started. */
    internal val session = MutableStateFlow(TrafficAmount())
    val sessionFlow: StateFlow<TrafficAmount> = session.asStateFlow()

    fun clearError() {
        status.value = status.value.copy(error = null)
    }
}

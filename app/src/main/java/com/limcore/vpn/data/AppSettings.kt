package com.limcore.vpn.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User preferences. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _xrayTun = MutableStateFlow(prefs.getBoolean(KEY_XRAY_TUN, false))

    /**
     * true: Xray's own tun inbound (gVisor) reads the VPN interface.
     * false (default, like Happ): hev-socks5-tunnel feeds Xray's local SOCKS inbound.
     */
    val xrayTun: StateFlow<Boolean> = _xrayTun.asStateFlow()

    fun setXrayTun(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_XRAY_TUN, enabled).apply()
        _xrayTun.value = enabled
    }

    private companion object {
        const val KEY_XRAY_TUN = "xray_tun"
    }
}

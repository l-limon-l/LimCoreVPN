package com.limcore.vpn.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.limcore.vpn.app

/** Reconnects after boot or an app update when autostart is on and the VPN was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = context.app.settings
        if (!settings.autostart.value || !settings.wasConnected.value) return
        // The VPN permission can be revoked meanwhile; then the user has to open the app.
        if (VpnService.prepare(context) != null) return
        AppLog.i("autostart after ${intent.action}")
        LimVpnService.start(context)
    }
}

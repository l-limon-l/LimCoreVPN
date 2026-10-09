package com.limcore.vpn.vpn

import com.limcore.vpn.needsVpnConsent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.limcore.vpn.app

/**
 * Reconnects after boot or an app update when autostart is on and the VPN was on, and after an
 * update the app installed over a running connection whatever the autostart.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = context.app.settings
        val updated = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED && settings.reconnectAfterUpdate.value
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) settings.reconnectAfterUpdate.set(false)
        if (!(settings.autostart.value || updated) || !settings.wasConnected.value) return
        // The VPN permission can be revoked meanwhile; then the user has to open the app.
        if (context.needsVpnConsent()) return
        AppLog.i("autostart after ${intent.action}")
        LimVpnService.start(context)
    }
}

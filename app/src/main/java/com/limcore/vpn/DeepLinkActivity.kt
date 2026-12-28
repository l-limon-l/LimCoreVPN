package com.limcore.vpn

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState

/**
 * Entry point of provider commands and WireGuard / AmneziaWG links.
 * connect/disconnect/toggle "_without_ui" run here without opening the app (unless the
 * VPN permission still has to be granted); everything else goes to [MainActivity].
 */
class DeepLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.dataString?.let(DeepLink::parse)
        if (link is DeepLink.Vpn && !link.withUi && handleSilently(link.action)) {
            finish()
            return
        }
        if (link is DeepLink.Close && !link.withUi) {
            finish()
            return
        }
        val main = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // A profile URI contains a private key. Keep it out of the main task's data URI.
        val uri = (link as? DeepLink.Add)?.payload ?: intent?.dataString
        if (uri != null && isWireGuardLink(uri)) main.putExtra(EXTRA_WIREGUARD, uri)
        else main.data = intent?.data
        startActivity(main)
        finish()
    }

    /** False when the app has to be shown (to ask for the VPN permission). */
    private fun handleSilently(action: DeepLink.VpnAction): Boolean {
        val running = VpnController.statusFlow.value.state != VpnState.DISCONNECTED
        val connect = when (action) {
            DeepLink.VpnAction.CONNECT -> true
            DeepLink.VpnAction.DISCONNECT -> false
            DeepLink.VpnAction.TOGGLE -> !running
        }
        if (connect && running) return true
        if (!connect) {
            LimVpnService.stop(this)
            return true
        }
        if (needsVpnConsent() || app.repository.data.value.profiles.isEmpty()) return false
        LimVpnService.start(this)
        return true
    }
}

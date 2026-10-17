package com.limcore.vpn.vpn

import com.limcore.vpn.needsVpnConsent
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.limcore.vpn.DeepLinkActivity
import com.limcore.vpn.MainActivity
import com.limcore.vpn.R
import com.limcore.vpn.app
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Quick Settings tile that connects/disconnects the selected server. */
class VpnTileService : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        listening = CoroutineScope(Dispatchers.Main).launch {
            VpnController.statusFlow.collectLatest { update(it) }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
    }

    override fun onClick() {
        if (VpnController.statusFlow.value.state != VpnState.DISCONNECTED) {
            LimVpnService.stop(this)
        } else if (needsVpnConsent()) {
            // The system VPN consent dialog needs an activity.
            openApp()
        } else if (isLocked) {
            unlockAndRun { connect() }
        } else {
            connect()
        }
    }

    /**
     * Starts the VPN right from the tile, which keeps the shade open. Some firmware (OxygenOS 16
     * on a OnePlus 15) refuses or silently drops a foreground service started from a tile:
     * then the invisible [DeepLinkActivity] starts it, as an activity always may.
     */
    private fun connect() {
        val before = VpnController.statusFlow.value
        val started = runCatching { LimVpnService.start(this) }
            .onFailure { AppLog.e("tile: the VPN service didn't start, connecting through an activity", it) }
            .isSuccess
        if (!started) {
            connectThroughActivity()
            return
        }
        CoroutineScope(Dispatchers.Main).launch {
            val reacted = withTimeoutOrNull(START_TIMEOUT_MS) {
                VpnController.statusFlow.first { it != before }
            }
            if (reacted == null) {
                AppLog.i("tile: the VPN service didn't start in ${START_TIMEOUT_MS / 1000} s, connecting through an activity")
                connectThroughActivity()
            }
        }
    }

    private fun connectThroughActivity() {
        val intent = Intent(this, DeepLinkActivity::class.java)
            .setData(Uri.parse("limcore://connect_without_ui"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { launch(intent) }.onFailure { AppLog.e("tile: connecting through an activity", it) }
    }

    private fun openApp() = launch(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    // Before Android 14 the Intent overload is the only one available.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launch(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun update(status: VpnStatus) {
        val tile = qsTile ?: return
        // Refresh already-added tiles too: System UI can retain the previous icon on upgrade.
        val face = app.settings.memeTileFace.value
        tile.icon = Icon.createWithResource(this, if (face) R.drawable.ic_qs_smirk else R.drawable.ic_qs_shield)
        tile.state = when (status.state) {
            VpnState.CONNECTED -> Tile.STATE_ACTIVE
            VpnState.CONNECTING -> Tile.STATE_ACTIVE
            VpnState.DISCONNECTED -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = status.profileName
        tile.updateTile()
    }

    companion object {
        private const val START_TIMEOUT_MS = 2000L

        /** Asks the system to refresh the tile after the VPN state changed. */
        fun refresh(context: Context) {
            requestListeningState(context, ComponentName(context, VpnTileService::class.java))
        }
    }
}

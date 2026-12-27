package com.limcore.vpn.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.net.toUri
import com.limcore.vpn.MainActivity
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.data.MEMES_ENABLED
import com.limcore.vpn.needsVpnConsent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Quick Settings tile that connects/disconnects the selected server. */
class VpnTileService : TileService() {
    private var listening: Job? = null

    override fun onStartListening() {
        listening?.cancel()
        listening = CoroutineScope(Dispatchers.Main).launch {
            VpnController.statusFlow.collectLatest { update(it) }
        }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
    }

    override fun onDestroy() {
        listening?.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        if (VpnController.statusFlow.value.state != VpnState.DISCONNECTED) {
            LimVpnService.stop(this)
        } else if (app.repository.selectedProfile != null && !needsVpnConsent()) {
            LimVpnService.start(this)
        } else {
            // Permission and the empty state both need an activity.
            openApp()
        }
    }

    // Before Android 14 the Intent overload is the only one available.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (app.repository.selectedProfile != null) intent.data = "limcore://connect".toUri()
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
        val face = MEMES_ENABLED && app.settings.memeTileFace.value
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
        /** Asks the system to refresh the tile after the VPN state changed. */
        fun refresh(context: Context) {
            requestListeningState(context, ComponentName(context, VpnTileService::class.java))
        }
    }
}

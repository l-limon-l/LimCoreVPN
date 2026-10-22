package com.limcore.vpn

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import com.limcore.vpn.vpn.LimVpnService
import com.limcore.vpn.vpn.ToggleWidget
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState

/** A small, scrollable server picker opened directly from the home-screen widget. */
class WidgetServerActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withAppLanguage())
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyUp(keyCode, event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data = app.repository.data.value
        val profiles = data.profiles
        val dialog = AlertDialog.Builder(this).setTitle(R.string.my_servers)
        if (profiles.isEmpty()) {
            dialog.setMessage(R.string.empty_hint)
        } else {
            dialog.setSingleChoiceItems(
                profiles.map { it.name }.toTypedArray(),
                profiles.indexOfFirst { it.id == data.selectedProfileId },
            ) { _, index ->
                val profile = profiles[index]
                // The subscription may have refreshed while the picker was open.
                if (app.repository.data.value.profiles.any { it.id == profile.id } &&
                    app.repository.data.value.selectedProfileId != profile.id
                ) {
                    app.repository.select(profile.id)
                    if (VpnController.statusFlow.value.state != VpnState.DISCONNECTED) {
                        LimVpnService.start(this)
                    }
                    ToggleWidget.refresh(this)
                }
                finish()
            }
        }
        dialog.setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setOnDismissListener { finish() }
            .show()
    }
}

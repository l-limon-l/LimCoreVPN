package com.limcore.vpn.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.core.net.toUri
import com.limcore.vpn.DeepLinkActivity
import com.limcore.vpn.WidgetServerActivity
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.withAppLanguage

/** Home-screen widget: power toggles the VPN; the server label opens a picker. */
class ToggleWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
    }

    companion object {
        /** Redraws all widgets after the VPN state changed. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ToggleWidget::class.java))
            if (ids.isNotEmpty()) render(context, manager, ids)
        }

        private fun render(base: Context, manager: AppWidgetManager, ids: IntArray) {
            val context = base.withAppLanguage()
            val status = VpnController.statusFlow.value
            val views = RemoteViews(context.packageName, R.layout.widget_toggle)
            val on = status.state != VpnState.DISCONNECTED
            views.setInt(
                R.id.widget_button,
                "setBackgroundResource",
                if (on) R.drawable.widget_power_on else R.drawable.widget_power_off,
            )
            views.setInt(R.id.widget_icon, "setColorFilter", if (on) 0xFF202020.toInt() else 0xFFF2F2F2.toInt())
            views.setTextViewText(
                R.id.widget_state,
                context.getString(
                    when (status.state) {
                        VpnState.CONNECTED -> R.string.status_connected
                        VpnState.CONNECTING -> R.string.status_connecting
                        VpnState.DISCONNECTED -> R.string.status_disconnected
                    },
                ),
            )
            val profile = status.profileName ?: base.app.repository.selectedProfile?.name.orEmpty()
            views.setTextViewText(R.id.widget_profile, profile.ifEmpty { context.getString(R.string.error_no_profile) })
            val toggle = PendingIntent.getActivity(
                context,
                0,
                Intent(Intent.ACTION_VIEW, "limcore://toggle_without_ui".toUri(), context, DeepLinkActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_button, toggle)
            val picker = PendingIntent.getActivity(
                context, 1,
                Intent(context, WidgetServerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.widget_server_picker, picker)
            manager.updateAppWidget(ids, views)
        }
    }
}

package com.limcore.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.limcore.vpn.MainActivity
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.data.Profile
import com.limcore.vpn.ui.formatSpeed
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import libcore.Libcore

class LimVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectJob: Job? = null
    private var trafficJob: Job? = null
    private var tun: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            disconnect()
            return START_NOT_STICKY
        }
        // No action: started by the app or by the system (always-on VPN).
        val profile = app.repository.selectedProfile
        startForegroundCompat(profile?.name)
        if (profile == null) {
            fail(getString(R.string.error_no_profile))
        } else {
            connect(profile)
        }
        return START_NOT_STICKY
    }

    private fun connect(profile: Profile) {
        connectJob?.cancel()
        VpnController.status.value = VpnStatus(VpnState.CONNECTING, profile.id, profile.name)
        connectJob = scope.launch {
            try {
                CoreEnvironment.prepare(this@LimVpnService)
                AppLog.resetXrayLogs()
                AppLog.i("connecting: ${profile.name} (${profile.summary}), Xray ${Libcore.xrayVersion()}")
                val config = XrayConfigBuilder.withLogs(
                    XrayConfigBuilder.build(profile),
                    errorLog = AppLog.xrayErrorLog.absolutePath,
                    accessLog = AppLog.xrayAccessLog.absolutePath,
                )
                val fd = tun ?: establishTun().also { tun = it }
                Libcore.start(config, fd.fd)
                AppLog.i("connected: ${profile.name}")
                VpnController.status.value = VpnStatus(
                    VpnState.CONNECTED, profile.id, profile.name, connectedSince = SystemClock.elapsedRealtime(),
                )
                startTrafficMonitor(profile.name)
            } catch (e: Exception) {
                AppLog.e("connect ${profile.name}", e)
                fail(e.message ?: e.toString())
            }
        }
    }

    private fun establishTun(): ParcelFileDescriptor {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(XrayConfigBuilder.TUN_MTU)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)
            .addDnsServer("1.1.1.1")
            // The core's own connections to the servers must not loop back into the tunnel.
            .addDisallowedApplication(packageName)
            .setConfigureIntent(openAppIntent())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        return builder.establish() ?: error(getString(R.string.error_vpn_permission))
    }

    private fun startTrafficMonitor(profileName: String) {
        trafficJob?.cancel()
        trafficJob = scope.launch {
            var lastUp = Libcore.uplinkTotal()
            var lastDown = Libcore.downlinkTotal()
            var ticks = 0
            while (isActive) {
                delay(1000)
                if (++ticks % 30 == 0) AppLog.capXrayLogs()
                val up = Libcore.uplinkTotal()
                val down = Libcore.downlinkTotal()
                val traffic = Traffic(download = down - lastDown, upload = up - lastUp)
                lastUp = up
                lastDown = down
                VpnController.traffic.value = traffic
                notificationManager.notify(
                    NOTIFICATION_ID,
                    buildNotification(profileName, "↓ ${formatSpeed(traffic.download)}  ↑ ${formatSpeed(traffic.upload)}"),
                )
            }
        }
    }

    private fun fail(message: String) {
        stopCore()
        VpnController.status.value = VpnStatus(error = message)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun disconnect() {
        AppLog.i("disconnected")
        stopCore()
        VpnController.status.value = VpnStatus()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopCore() {
        connectJob?.cancel()
        trafficJob?.cancel()
        runCatching { Libcore.stop() }
        // Xray does not own the descriptor; close it only after the core has stopped.
        tun?.close()
        tun = null
        VpnController.traffic.value = Traffic()
    }

    override fun onRevoke() = disconnect()

    override fun onDestroy() {
        stopCore()
        if (VpnController.status.value.state != VpnState.DISCONNECTED) {
            VpnController.status.value = VpnStatus()
        }
        scope.cancel()
        super.onDestroy()
    }

    private val notificationManager get() = getSystemService(NotificationManager::class.java)

    private fun startForegroundCompat(profileName: String?) {
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val notification = buildNotification(profileName, getString(R.string.status_connecting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String?, text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, LimVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title ?: getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val ACTION_STOP = "com.limcore.vpn.STOP"
        private const val CHANNEL_ID = "vpn"
        private const val NOTIFICATION_ID = 1

        /** Connects to the selected profile, or switches to it if already connected. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, LimVpnService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, LimVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}

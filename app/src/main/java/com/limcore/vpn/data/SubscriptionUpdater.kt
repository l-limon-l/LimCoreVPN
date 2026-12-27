package com.limcore.vpn.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.limcore.vpn.MainActivity
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.vpn.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Keeps subscriptions fresh: periodic background checks plus updates on app start. */
object SubscriptionUpdater {
    private const val WORK_NAME = "subscription-update"

    /** Used when the provider doesn't send profile-update-interval. */
    const val DEFAULT_INTERVAL_HOURS = 12

    /**
     * The subscription's own interval if set, else the global one from Settings (> 0),
     * else the provider's, else the default.
     */
    fun intervalHours(customHours: Int, subscription: Subscription): Int =
        subscription.autoUpdateHours.takeIf { it > 0 }
            ?: customHours.takeIf { it > 0 }
            ?: subscription.updateIntervalHours.takeIf { it > 0 }
            ?: DEFAULT_INTERVAL_HOURS

    fun isDue(customHours: Int, subscription: Subscription, now: Long = System.currentTimeMillis()) =
        subscription.autoUpdate && now - subscription.updatedAt >= TimeUnit.HOURS.toMillis(intervalHours(customHours, subscription).toLong())

    /** Schedules or cancels the hourly check according to the settings. */
    fun schedule(context: Context) {
        val work = WorkManager.getInstance(context)
        if (!context.app.settings.subscriptionAutoUpdate.value) {
            work.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<Worker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Updates the subscriptions that are due, or those matching [only] regardless of time. */
    suspend fun updateDue(context: Context, only: ((Subscription) -> Boolean)? = null): List<Subscription> {
        val app = context.app
        return app.repository.data.value.subscriptions
            .filter { only?.invoke(it) ?: isDue(app.settings.subscriptionIntervalHours.value, it) }
            .mapNotNull { subscription ->
                try {
                    app.repository.refresh(subscription.id).also { AppLog.i("subscription updated") }
                } catch (e: CancellationException) {
                    // A removed or edited subscription should not abort the others.
                    currentCoroutineContext().ensureActive()
                    null
                } catch (e: Exception) {
                    AppLog.e("subscription update", e)
                    null
                }
            }
    }

    private const val UPDATE_CHANNEL = "subscription-updates"

    /** Settings → Subscriptions → Update notifications, after background updates. */
    private fun notifyUpdated(context: Context, updated: List<Subscription>) {
        if (updated.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(UPDATE_CHANNEL, context.getString(R.string.sub_update_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, UPDATE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.sub_update_channel))
            .setContentText(context.getString(R.string.sub_updated_notification, updated.joinToString { it.title }))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(UPDATE_NOTIFICATION_ID, notification)
    }

    private const val UPDATE_NOTIFICATION_ID = 7

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val updated = updateDue(applicationContext)
            if (applicationContext.app.settings.subscriptionUpdateNotifications.value) notifyUpdated(applicationContext, updated)
            notifyExpiring(applicationContext)
            // Counts users whose VPN runs from autostart without opening the app.
            applicationContext.app.pingTelemetry()
            return Result.success()
        }
    }

    private const val EXPIRY_CHANNEL = "expiry"

    /** notification-subs-expire: at most one reminder a day per subscription close to expiry. */
    fun notifyExpiring(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val prefs = context.getSharedPreferences("expiry_notified", Context.MODE_PRIVATE)
        val today = LocalDate.now().toEpochDay()
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(EXPIRY_CHANNEL, context.getString(R.string.expire_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        context.app.repository.data.value.subscriptions
            .filter { it.expireNotify && it.expiryWarningDays() != null && prefs.getLong(it.id, -1) != today }
            .forEach { subscription ->
                val open = PendingIntent.getActivity(
                    context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                )
                val notification = Notification.Builder(context, EXPIRY_CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(subscription.title)
                    .setContentText(context.getString(R.string.expire_notification, subscription.title))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                manager.notify(subscription.id.hashCode(), notification)
                prefs.edit { putLong(subscription.id, today) }
            }
    }
}

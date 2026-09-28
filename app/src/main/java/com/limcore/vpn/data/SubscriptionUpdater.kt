package com.limcore.vpn.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.limcore.vpn.app
import com.limcore.vpn.vpn.AppLog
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
    suspend fun updateDue(context: Context, only: ((Subscription) -> Boolean)? = null) {
        val app = context.app
        app.repository.data.value.subscriptions
            .filter { only?.invoke(it) ?: isDue(app.settings.subscriptionIntervalHours.value, it) }
            .forEach { subscription ->
                try {
                    app.repository.refresh(subscription.id)
                    AppLog.i("subscription updated: ${subscription.name}")
                } catch (e: Exception) {
                    AppLog.e("subscription update ${subscription.name}", e)
                }
            }
    }

    class Worker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            updateDue(applicationContext)
            return Result.success()
        }
    }
}

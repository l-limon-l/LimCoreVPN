package com.limcore.vpn.vpn

import android.content.Context
import com.limcore.vpn.app
import com.limcore.vpn.configTweaks
import com.limcore.vpn.data.Profile
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libcore.Libcore

object Pinger {
    const val FAILED = -1L

    /** Parallel test cores per balancer; each one is a full Xray instance. */
    private const val MEMBER_PARALLELISM = 4

    /**
     * Real delay: time of an HTTP request made through the profile's own config (routing
     * and DNS included), like Happ/v2rayNG. For a balancer ("Auto select") it is the best
     * delay among the servers the balancer chooses from. Returns ms or [FAILED].
     */
    suspend fun realDelay(context: Context, profile: Profile): Long = withContext(Dispatchers.IO) {
        CoreEnvironment.prepare(context)
        val members = runCatching { XrayConfigBuilder.balancerMembers(profile) }.getOrDefault(emptyList())
        if (members.isEmpty()) return@withContext measure(context, profile, null, profile.name)

        val limit = Semaphore(MEMBER_PARALLELISM)
        val results = coroutineScope {
            members.map { member ->
                async { limit.withPermit { measure(context, profile, member, "${profile.name} / $member") } }
            }.awaitAll()
        }
        results.filter { it != FAILED }.minOrNull() ?: FAILED
    }

    private fun measure(context: Context, profile: Profile, member: String?, label: String): Long = try {
        val app = context.app
        val config = XrayConfigBuilder.applyTweaks(XrayConfigBuilder.buildForDelayTest(profile, member), app.configTweaks())
        Libcore.measureDelay(config, app.settings.pingUrl.value, app.settings.pingTimeoutSeconds.value * 1000)
            .also { AppLog.i("delay $label: $it ms") }
    } catch (e: Exception) {
        AppLog.e("delay test $label", e)
        FAILED
    }
}

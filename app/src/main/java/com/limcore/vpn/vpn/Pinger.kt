package com.limcore.vpn.vpn

import android.content.Context
import com.limcore.vpn.app
import com.limcore.vpn.configTweaks
import com.limcore.vpn.data.Profile
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import libcore.Libcore

object Pinger {
    const val FAILED = -1L

    /**
     * Real delay: time of an HTTP request made through the profile's own config (proxy,
     * balancers and routing included), like Happ/v2rayNG. Returns ms or [FAILED].
     */
    suspend fun realDelay(context: Context, profile: Profile): Long = withContext(Dispatchers.IO) {
        try {
            CoreEnvironment.prepare(context)
            val app = context.app
            val config = XrayConfigBuilder.applyTweaks(XrayConfigBuilder.buildForDelayTest(profile), app.configTweaks())
            Libcore.measureDelay(config, app.settings.pingUrl.value, app.settings.pingTimeoutSeconds.value * 1000)
                .also { AppLog.i("delay ${profile.name}: $it ms") }
        } catch (e: Exception) {
            AppLog.e("delay test ${profile.name}", e)
            FAILED
        }
    }
}

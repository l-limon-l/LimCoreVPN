package com.limcore.vpn.vpn

import android.content.Context
import com.limcore.vpn.data.Profile
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import libcore.Libcore

object Pinger {
    const val FAILED = -1L
    private const val TEST_URL = "https://www.gstatic.com/generate_204"
    private const val TIMEOUT_MS = 10_000

    /**
     * Real delay: time of an HTTP request made through the profile's own config (proxy,
     * balancers and routing included), like Happ/v2rayNG. Returns ms or [FAILED].
     */
    suspend fun realDelay(context: Context, profile: Profile): Long = withContext(Dispatchers.IO) {
        try {
            CoreEnvironment.prepare(context)
            Libcore.measureDelay(XrayConfigBuilder.buildForDelayTest(profile), TEST_URL, TIMEOUT_MS)
                .also { AppLog.i("delay ${profile.name}: $it ms") }
        } catch (e: Exception) {
            AppLog.e("delay test ${profile.name}", e)
            FAILED
        }
    }
}

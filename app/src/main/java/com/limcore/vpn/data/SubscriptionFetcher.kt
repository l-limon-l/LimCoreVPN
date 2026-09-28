package com.limcore.vpn.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.limcore.vpn.BuildConfig
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

class FetchedSubscription(val body: String, val headers: Map<String, String>)

/** Downloads subscriptions, identifying the device the way panels such as Remnawave expect. */
class SubscriptionFetcher(private val context: Context) {

    /** Stable per-device id for panels that limit devices per subscription. */
    val hwid: String by lazy {
        @SuppressLint("HardwareIds")
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        MessageDigest.getInstance("SHA-256").digest(androidId.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
    }

    fun fetch(url: String): FetchedSubscription {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "*/*")
            connection.setRequestProperty("x-hwid", hwid)
            connection.setRequestProperty("x-device-os", "Android")
            connection.setRequestProperty("x-ver-os", Build.VERSION.RELEASE)
            connection.setRequestProperty("x-device-model", Build.MODEL)
            val code = connection.responseCode
            check(code in 200..299) { "HTTP $code" }
            val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            val headers = connection.headerFields
                .filterKeys { it != null }
                .mapValues { (_, values) -> values.joinToString(",") }
            return FetchedSubscription(body, headers)
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000

        /**
         * Panels (e.g. Remnawave) pick the response format by a User-Agent prefix and serve
         * full Xray JSON (balancers, routing) only to known clients such as Happ; any other
         * agent gets bare share links. So we present ourselves as Happ-compatible.
         */
        val USER_AGENT = "Happ/$HAPP_COMPAT_VERSION LimCore/${BuildConfig.VERSION_NAME}"
        const val HAPP_COMPAT_VERSION = "4.4.1"
    }
}

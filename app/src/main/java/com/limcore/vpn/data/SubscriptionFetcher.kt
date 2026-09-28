package com.limcore.vpn.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.limcore.vpn.BuildConfig
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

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

    /** The device as it really is. */
    val device: DeviceIdentity by lazy { DeviceIdentity(hwid, "Android", Build.VERSION.RELEASE, Build.MODEL) }

    /** Request options of one subscription. */
    data class Options(
        val sendHwid: Boolean = true,
        val hwidInCookie: Boolean = false,
        val allowInsecure: Boolean = false,
        val timeoutSeconds: Int = Subscription.DEFAULT_REQUEST_TIMEOUT,
        /** The provider's change-user-agent; empty = ours. */
        val userAgent: String = "",
        /** What the request says about the device; null = the real [device]. */
        val device: DeviceIdentity? = null,
    )

    fun fetch(url: String, options: Options = Options()): FetchedSubscription {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            val timeout = options.timeoutSeconds.coerceIn(5, 60) * 1000
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            if (options.allowInsecure && connection is HttpsURLConnection) Insecure.apply(connection)
            connection.setRequestProperty("User-Agent", options.userAgent.ifBlank { USER_AGENT })
            connection.setRequestProperty("Accept", "*/*")
            val device = options.device ?: device
            if (options.sendHwid) {
                connection.setRequestProperty("x-hwid", device.hwid)
                if (options.hwidInCookie) connection.setRequestProperty("Cookie", "hwid=${device.hwid}")
            }
            connection.setRequestProperty("x-device-os", device.os)
            connection.setRequestProperty("x-ver-os", device.osVersion)
            connection.setRequestProperty("x-device-model", device.model)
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

    /** "Allow insecure": the user explicitly trusts this subscription's server whatever its certificate. */
    private object Insecure {
        @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
        private val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        private val factory by lazy {
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }.socketFactory
        }

        @SuppressLint("BadHostnameVerifier")
        fun apply(connection: HttpsURLConnection) {
            connection.sslSocketFactory = factory
            connection.hostnameVerifier = HostnameVerifier { _, _ -> true }
        }
    }

    companion object {
        /**
         * Panels (e.g. Remnawave) pick the response format by a User-Agent prefix and serve
         * full Xray JSON (balancers, routing) only to known clients such as Happ; any other
         * agent gets bare share links. So we present ourselves as Happ-compatible.
         */
        val USER_AGENT = "Happ/$HAPP_COMPAT_VERSION LimCore/${BuildConfig.VERSION_NAME}"
        private const val HAPP_COMPAT_VERSION = "4.4.1"
    }
}

package com.limcore.vpn.data

import java.io.EOFException
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class FetchedSubscription(val body: String, val headers: Map<String, String>)

/**
 * Downloads subscriptions, identifying the device the way panels such as Remnawave expect.
 * [realDevice] describes the device as it really is (the platform knows how).
 */
class SubscriptionFetcher(realDevice: () -> DeviceIdentity) {

    /** The device as it really is. */
    val device: DeviceIdentity by lazy(realDevice)

    /** Every answer's Date header: how many seconds the local clock is ahead of the server's. */
    @Volatile var onServerClock: ((skewSeconds: Long) -> Unit)? = null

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
            // A wrong system clock breaks VMess and REALITY: any answer says what time it is.
            connection.getHeaderField("Date")?.let { clockSkewSeconds(it, System.currentTimeMillis()) }?.let { onServerClock?.invoke(it) }
            if (code !in 200..299) {
                hwidError(connection::getHeaderField)?.let { throw ProfileException(it) }
                error("HTTP $code")
            }
            // We never request a range. A complete first line in a prefix is not a new subscription.
            if (code == HttpURLConnection.HTTP_PARTIAL) throw ProfileException(ProfileProblem.INCOMPLETE_DOWNLOAD)
            val bytes = try {
                connection.inputStream.use { it.readBytes() }
            } catch (_: EOFException) {
                throw ProfileException(ProfileProblem.INCOMPLETE_DOWNLOAD)
            } catch (_: ProtocolException) {
                throw ProfileException(ProfileProblem.INCOMPLETE_DOWNLOAD)
            }
            // Some URLConnection implementations return a short body without throwing.
            // Compare wire lengths only for unencoded, fixed-length responses.
            val expected = connection.contentLengthLong
            if (expected >= 0 && connection.getHeaderField("Transfer-Encoding") == null &&
                (connection.contentEncoding.isNullOrBlank() || connection.contentEncoding.equals("identity", true)) &&
                bytes.size.toLong() != expected
            ) throw ProfileException(ProfileProblem.INCOMPLETE_DOWNLOAD)
            val body = bytes.toString(Charsets.UTF_8)
            val headers = connection.headerFields
                .filterKeys { it != null }
                .mapValues { (_, values) -> values.joinToString(",") }
            return FetchedSubscription(body, headers)
        } finally {
            connection.disconnect()
        }
    }

    /** What Remnawave's HWID answer headers mean, for a refused request; null if none says why. */
    internal fun hwidError(header: (String) -> String?): ProfileProblem? {
        fun set(name: String) = header(name)?.trim().equals("true", ignoreCase = true)
        return when {
            set("x-hwid-max-devices-reached") || set("x-hwid-limit") ->
                ProfileProblem.DEVICE_LIMIT
            set("x-hwid-not-supported") ->
                ProfileProblem.HWID_REQUIRED
            else -> null
        }
    }

    /** "Allow insecure": the user explicitly trusts this subscription's server whatever its certificate. */
    private object Insecure {
        @Suppress("CustomX509TrustManager", "TrustAllX509TrustManager")
        private val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        private val factory by lazy {
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }.socketFactory
        }

        @Suppress("BadHostnameVerifier")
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
        val USER_AGENT get() = "Happ/$HAPP_COMPAT_VERSION LimCore/${Platform.appVersion}"

        /** How far [nowMs] is ahead of an HTTP Date header ("Fri, 16 Oct 2026 15:00:00 GMT"), in seconds; null if unreadable. */
        fun clockSkewSeconds(dateHeader: String, nowMs: Long): Long? =
            runCatching { nowMs / 1000 - ZonedDateTime.parse(dateHeader.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull()

        /** A stable 16-hex-digit HWID derived from a platform device id. */
        fun hwidOf(deviceId: String): String =
            MessageDigest.getInstance("SHA-256").digest(deviceId.toByteArray())
                .joinToString("") { "%02x".format(it) }.take(16)
        private const val HAPP_COMPAT_VERSION = "4.4.1"
    }
}

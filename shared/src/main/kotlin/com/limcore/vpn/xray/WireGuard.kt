package com.limcore.vpn.xray

import com.limcore.vpn.xray.ManualServer.InvalidException
import com.limcore.vpn.xray.ManualServer.Problem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Base64

@Serializable
data class WireGuardPeer(
    val endpoint: String,
    val publicKey: String,
    val preSharedKey: String,
    val allowedIps: String,
    val keepAlive: String,
) {
    internal fun toJson(strict: Boolean) = buildJsonObject {
        if (publicKey.isBlank() || strict && (!WireGuard.validKey(publicKey) ||
                preSharedKey.isNotEmpty() && !WireGuard.validKey(preSharedKey))) throw InvalidException(Problem.KEYS)
        if (!WireGuard.validEndpoint(endpoint)) throw InvalidException(Problem.ADDRESS)
        put("publicKey", publicKey)
        if (preSharedKey.isNotBlank()) put("preSharedKey", preSharedKey)
        put("endpoint", endpoint)
        val allowed = allowedIps.split(',', '\n').map(String::trim).filter(String::isNotEmpty)
        if (allowed.isEmpty() || !allowed.all(WireGuard::validAddress)) throw InvalidException(Problem.ADDRESS)
        putJsonArray("allowedIPs") {
            allowed.forEach { add(if ('/' in it) it else if (':' in it) "$it/128" else "$it/32") }
        }
        // Some Amnezia exports use a range. Xray accepts one interval in seconds.
        if (keepAlive.isNotBlank()) {
            val value = keepAlive.trim().let { if (it.equals("off", ignoreCase = true)) "0" else it }
            val interval = WireGuard.range(value, 65535)?.first ?: throw InvalidException(Problem.NUMBER)
            put("keepAlive", interval)
        }
    }
}

/** Shared validation for the form, links and wg-quick files. No host lookup during import. */
internal object WireGuard {
    private val key = Regex("(?:[0-9A-Fa-f]{64}|[A-Za-z0-9+/]{43}=?|[A-Za-z0-9_-]{43}=?)")
    private val hostName = Regex("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*\\.?")
    private val ipv6Characters = Regex("[0-9A-Fa-f:.]{2,45}")
    private val number = Regex("[0-9]{1,10}")
    private val ranges = setOf(
        "h1", "h2", "h3", "h4", "content_padding_addition", "rekey_after_time", "rekey_timeout",
        "reject_after_time", "keepalive_timeout", "max_handshake_attempts",
    )
    private val numbers = setOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4")
    private val packets = setOf("i1", "i2", "i3", "i4", "i5")
    private val names = (ranges + numbers + packets + setOf("header_protection_key", "random_trailers", "disable_cookies"))
        .associateBy { it.replace("_", "") }

    fun optionName(name: String): String? = names[name.lowercase().replace("_", "").replace("-", "")]

    fun validKey(value: String) = key.matches(value)

    /** Three decimal bytes or Cloudflare WARP's base64 client_id. */
    fun reserved(value: String): List<Int>? {
        if (value.isBlank()) return emptyList()
        if (',' in value) {
            val parts = value.split(',', limit = 4)
            if (parts.size != 3) return null
            return parts.map { it.trim().toIntOrNull()?.takeIf { byte -> byte in 0..255 } ?: return null }
        }
        if (value.length != 4) return null
        val bytes = try {
            Base64.getDecoder().decode(value)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return bytes.takeIf { it.size == 3 }?.map { it.toInt() and 0xFF }
    }

    fun uncomment(raw: String): String =
        raw.substringBefore('#').substringBefore(" ;").substringBefore("\t;").trim().takeUnless { it.startsWith(';') }.orEmpty()

    private fun headerKey(value: String): String? {
        if (!validKey(value)) return null
        if (value.length == 64) return value.takeUnless { it.all { c -> c == '0' } }
        val bytes = Base64.getDecoder().decode(value.replace('-', '+').replace('_', '/'))
        if (bytes.all { it == 0.toByte() }) return null
        return Base64.getEncoder().encodeToString(bytes)
    }

    private fun ipv4(value: String): Boolean {
        val fields = value.split('.')
        return fields.size == 4 && fields.all { field ->
            field.length in 1..3 && (field.length == 1 || field[0] != '0') && field.all { it in '0'..'9' } &&
                field.toInt() <= 255
        }
    }

    fun ipLiteral(value: String): Boolean {
        if (':' !in value) return ipv4(value)
        if (!ipv6Characters.matches(value) || '.' in value && !ipv4(value.substringAfterLast(':'))) return false
        return try {
            InetAddress.getByName(value)
            true
        } catch (_: UnknownHostException) {
            false
        }
    }

    fun validEndpoint(endpoint: String): Boolean {
        val host = endpoint.substringBeforeLast(':', "")
        val port = endpoint.substringAfterLast(':')
        if (port.length !in 1..5 || !number.matches(port) || port.toInt() !in 1..65535) return false
        return if (':' in host) host.startsWith('[') && host.endsWith(']') && ipLiteral(host.removeSurrounding("[", "]"))
            else host.length <= 253 && hostName.matches(host)
    }

    fun validAddress(value: String): Boolean {
        val ip = value.substringBefore('/')
        if (!ipLiteral(ip)) return false
        if ('/' !in value) return true
        val prefix = value.substringAfter('/')
        return prefix.length in 1..3 && number.matches(prefix) && prefix.toInt() in 0..(if (':' in ip) 128 else 32)
    }

    fun range(value: String, max: Long): LongRange? {
        val start = value.substringBefore('-')
        val end = value.substringAfter('-')
        if (!number.matches(start) || !number.matches(end)) return null
        return (start.toLong()..end.toLong()).takeIf { !it.isEmpty() && it.last <= max }
    }

    /** Translate only known options, keeping large unsigned header values and ranges as strings. */
    fun amnezia(text: String, mtu: Int): JsonObject {
        fun invalid(): Nothing = throw InvalidException(Problem.AMNEZIA)
        val options = mutableMapOf<String, JsonPrimitive>()
        val headers = (1L..4L).map { it..it }.toMutableList()
        for (raw in text.lineSequence()) {
            val line = uncomment(raw)
            if (line.isEmpty()) continue
            val name = optionName(line.substringBefore('=').trim()) ?: invalid()
            val value = line.substringAfter('=', "").trim()
            if (value.isEmpty() || value.any(Char::isISOControl) || name in options) invalid()
            options[name] = when (name) {
                in numbers -> {
                    val max = if (name == "jc") 128 else 1500
                    if (!number.matches(value)) invalid()
                    JsonPrimitive(value.toIntOrNull()?.takeIf { it in 0..max } ?: invalid())
                }
                in ranges -> {
                    val range = range(value, if (name == "content_padding_addition") 1500L else 4294967295L) ?: invalid()
                    if (name.startsWith('h')) headers[name.last() - '1'] = range
                    JsonPrimitive(value)
                }
                in packets -> JsonPrimitive(value.takeIf { it.startsWith('<') && it.endsWith('>') } ?: invalid())
                "header_protection_key" -> JsonPrimitive(headerKey(value) ?: invalid())
                else -> JsonPrimitive(when (value.lowercase()) {
                    "on", "yes", "true", "1" -> true
                    "off", "no", "false", "0" -> false
                    else -> invalid()
                })
            }
        }
        fun int(name: String) = options[name]?.content?.toInt() ?: 0
        if (options.isEmpty() || int("jmin") > int("jmax") || int("jc") > 0 && int("jmax") == 0) invalid()
        if (mtu + int("s4") > 1960) invalid()
        if (headers.sortedBy { it.first }.zipWithNext().any { (a, b) -> a.last >= b.first }) invalid()
        if ("header_protection_key" in options && (1..4).any { int("s$it") < 12 }) invalid()
        return JsonObject(options)
    }
}

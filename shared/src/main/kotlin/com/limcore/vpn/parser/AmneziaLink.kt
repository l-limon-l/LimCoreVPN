package com.limcore.vpn.parser

import com.limcore.vpn.xray.WireGuard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.Inflater

/** Amnezia's vpn:// export, limited to its AmneziaWG containers. */
internal object AmneziaLink {
    private const val MAX_JSON = 256 * 1024
    private val TYPES = setOf("amnezia-awg", "amnezia-awg2", "amnezia-awg3")

    fun parse(link: String): String? {
        if (!link.startsWith("vpn://", ignoreCase = true) || link.length > 2 * MAX_JSON) return null
        return try {
            val payload = ShareUrl.decode(link.substringAfter("://").substringBefore('#'))
            val bytes = Base64.getUrlDecoder().decode(payload.replace('+', '-').replace('/', '_'))
            val doc = Json.parseToJsonElement(decodePayload(bytes).removePrefix("\uFEFF")).jsonObject
            val awg = container(doc) ?: return null
            val last = clientFields(awg["last_config"])
            val fields = awg.mapKeys { key(it.key) } + last.filterValues { it !is JsonNull }.mapKeys { key(it.key) }
            val name = doc.text("description") ?: doc.text("hostName") ?: ""
            WireGuardConf.parse(config(doc, fields), name, forceAmnezia = true)
        } catch (_: Exception) {
            // A malformed link must not abort the rest of the subscription.
            null
        }
    }

    private fun container(doc: JsonObject): JsonObject? {
        val preferred = doc.text("defaultContainer")
        var first: JsonObject? = null
        for (item in doc["containers"] as? JsonArray ?: return null) {
            val container = item as? JsonObject ?: continue
            val type = container.text("container")?.takeIf { it in TYPES } ?: continue
            val fields = (container["awg"] as? JsonObject)?.takeIf { it.isNotEmpty() }
                ?: container[type.removePrefix("amnezia-")] as? JsonObject ?: continue
            if (type == preferred) return fields
            if (first == null && fields.isNotEmpty()) first = fields
        }
        return first
    }

    private fun clientFields(value: JsonElement?): Map<String, JsonElement> {
        if (value == null || value is JsonNull) return emptyMap()
        if (value is JsonPrimitive) {
            val text = value.content.trim().removePrefix("\uFEFF").trimStart()
            if (WireGuardConf.looksLike(text)) return mapOf("config" to JsonPrimitive(text))
            return Json.parseToJsonElement(text).jsonObject.also { require(it.isNotEmpty()) }
        }
        return value.jsonObject.also { require(it.isNotEmpty()) }
    }

    /** Qt qCompress prefixes zlib with a big-endian size. Also accept bare zlib and plain JSON. */
    private fun decodePayload(data: ByteArray): String {
        require(data.size >= 5)
        if (data.size <= MAX_JSON && (data[0] == '{'.code.toByte() || data[0] == 0xef.toByte() ||
                data[0].toInt().toChar().isWhitespace())) {
            return data.decodeToString(throwOnInvalidSequence = true)
        }
        val offset = if (data[0] == 0.toByte()) 4 else 0
        val limit = if (offset == 4) ByteBuffer.wrap(data).int else MAX_JSON
        require(limit in 1..MAX_JSON)
        val output = ByteArray(limit + 1)
        val inflater = Inflater()
        try {
            inflater.setInput(data, offset, data.size - offset)
            var size = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(output, size, output.size - size)
                size += count
                require(size <= limit && (count > 0 || inflater.finished()))
            }
            require(inflater.remaining == 0 && (offset == 0 || size == limit))
            return output.decodeToString(endIndex = size, throwOnInvalidSequence = true)
        } finally {
            inflater.end()
        }
    }

    private fun key(name: String) = name.lowercase().replace("_", "").replace("-", "")

    private fun Map<String, JsonElement>.text(name: String) =
        (get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

    private fun JsonElement?.items(): List<String> {
        if (this == null) return emptyList()
        val values = if (this is JsonArray) this else listOf(this)
        return values.flatMap { (it as JsonPrimitive).contentOrNull.orEmpty().split(',') }
            .map(String::trim).filter(String::isNotEmpty)
    }

    // Never let an individual JSON field introduce another line, section or comment.
    private fun String.checked() = apply { require(none { it.isISOControl() || it == '#' || it == ';' }) }

    /** Some exports have just the structured fields, others have a complete or partial .conf. */
    private fun config(doc: JsonObject, fields: Map<String, JsonElement>): String = buildString {
        val template = fields.text("config") ?: "[Interface]\n[Peer]"
        val lines = template.removePrefix("\uFEFF").lines()
        fun section(line: String) = line.substringBefore('#').substringBefore(';').trim().lowercase()
        val singlePeer = lines.count { section(it) == "[peer]" } == 1
        val seen = lines.mapTo(hashSetOf()) { key(it.substringBefore('=', "").trim()) }
        fun add(name: String, value: String?) {
            if (key(name) !in seen && !value.isNullOrBlank()) appendLine("$name = ${value.checked()}")
        }
        // A placeholder can occur many times. Only substitute actual IP literals.
        fun dns(name: String) = doc.text(name)?.takeIf { it.length <= 45 && WireGuard.ipLiteral(it) }.orEmpty()
        val dns1 = dns("dns1")
        val dns2 = dns("dns2")
        var hasInterface = false
        for (line in lines) {
            require(length <= 65536)
            if (line.substringBefore('=').trim().equals("dns", ignoreCase = true)) {
                val dns = line.substringAfter('=').replace("\$DNS1", dns1).replace("\$DNS2", dns2)
                    .split(',').map(String::trim).filter(String::isNotEmpty)
                if (dns.isNotEmpty()) appendLine("DNS = ${dns.joinToString()}")
                continue
            }
            appendLine(line)
            when (section(line)) {
                "[interface]" -> {
                    require(!hasInterface)
                    hasInterface = true
                    add("PrivateKey", fields.text("clientprivkey"))
                    val ips = fields["clientip"].items() + fields["clientipv6"].items()
                    add("Address", ips.distinct().joinToString { if ('/' in it) it else if (':' in it) "$it/128" else "$it/32" })
                    add("MTU", fields.text("mtu"))
                    add("DNS", fields["dns"].items().ifEmpty { listOf(dns1, dns2).filter(String::isNotEmpty) }.joinToString())
                    for (field in fields.keys) WireGuard.optionName(field)?.let { add(it, fields.text(field)) }
                }
                "[peer]" -> if (singlePeer) {
                    add("PublicKey", fields.text("serverpubkey"))
                    add("PresharedKey", fields.text("pskkey"))
                    add("PersistentKeepalive", fields.text("persistentkeepalive"))
                    add("AllowedIPs", fields["allowedips"].items().joinToString())
                    val host = fields.text("hostname") ?: doc.text("hostName")
                    val port = fields.text("port")
                    if (host != null && port != null) {
                        val address = if (':' in host && !host.startsWith('[')) "[$host]" else host
                        add("Endpoint", "$address:$port")
                    }
                }
            }
        }
    }
}

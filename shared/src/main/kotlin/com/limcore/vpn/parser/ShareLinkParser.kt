package com.limcore.vpn.parser

import com.limcore.vpn.data.Outbound
import com.limcore.vpn.data.Protocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** A share link parsed into a named outbound. */
data class ParsedLink(val name: String, val outbound: Outbound)

/** Parses vless://, vmess://, trojan:// and ss:// share links. */
object ShareLinkParser {

    private val SCHEMES = setOf("vless", "vmess", "trojan", "ss")

    fun isShareLink(line: String): Boolean =
        line.substringBefore("://", "").lowercase() in SCHEMES

    /** Returns null for unsupported or malformed links. */
    fun parse(link: String): ParsedLink? = try {
        when (link.substringBefore("://").lowercase()) {
            "vless" -> parseStandard(ShareUrl.parse(link.trim()), Protocol.VLESS)
            "trojan" -> parseStandard(ShareUrl.parse(link.trim()), Protocol.TROJAN)
            "vmess" -> parseVmess(link.trim())
            "ss" -> parseShadowsocks(link.trim())
            else -> null
        }
    } catch (_: RuntimeException) {
        null
    }

    /** VLESS and Trojan share the Xray standard link format. */
    private fun parseStandard(url: ShareUrl, protocol: Protocol): ParsedLink {
        val network = url.param("type").ifEmpty { "tcp" }.let { if (it == "http" || it == "h2") "xhttp" else it }
        val security = url.param("security").ifEmpty { if (protocol == Protocol.TROJAN) "tls" else "none" }
        val outbound = Outbound(
            protocol = protocol,
            address = url.host,
            port = url.port,
            credential = url.userInfo,
            encryption = if (protocol == Protocol.VLESS) url.param("encryption").ifEmpty { "none" } else "",
            flow = url.param("flow"),
            network = network,
            security = security,
            sni = url.param("sni").ifEmpty { url.param("peer") },
            fingerprint = url.param("fp"),
            alpn = url.param("alpn").split(',').filter { it.isNotBlank() },
            allowInsecure = url.param("allowInsecure") == "1" || url.param("insecure") == "1",
            pinnedPeerCertSha256 = certList(url.param("pcs")),
            verifyPeerCertByName = certList(url.param("vcn")),
            publicKey = url.param("pbk"),
            shortId = url.param("sid"),
            spiderX = url.param("spx"),
            headerType = url.param("headerType"),
            host = url.param("host"),
            path = url.param("path").ifEmpty { if (network == "kcp") url.param("seed") else "" },
            serviceName = url.param("serviceName"),
            mode = url.param("mode"),
            authority = url.param("authority"),
            xhttpExtra = url.param("extra"),
        )
        return ParsedLink(url.fragment.ifEmpty { "${url.host}:${url.port}" }, outbound)
    }

    /** `pcs`/`vcn` lists: links separate entries with "," or "~", Xray's JSON takes ",". */
    private fun certList(value: String): String =
        value.split(',', '~').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")

    /** vmess://base64(JSON) in the v2rayN format. */
    private fun parseVmess(link: String): ParsedLink? {
        val json = decodeBase64OrNull(link.substringAfter("://").substringBefore('#')) ?: return null
        val obj = Json.parseToJsonElement(json).jsonObject
        fun field(name: String) = (obj[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

        val network = field("net").ifEmpty { "tcp" }.let { if (it == "http" || it == "h2") "xhttp" else it }
        val address = field("add")
        val port = field("port").toInt()
        val outbound = Outbound(
            protocol = Protocol.VMESS,
            address = address,
            port = port,
            credential = field("id"),
            encryption = field("scy").ifEmpty { "auto" },
            network = network,
            security = field("tls").ifEmpty { "none" },
            sni = field("sni"),
            fingerprint = field("fp"),
            alpn = field("alpn").split(',').filter { it.isNotBlank() },
            allowInsecure = field("allowInsecure") == "1" || field("allowInsecure") == "true",
            pinnedPeerCertSha256 = certList(field("pcs")),
            verifyPeerCertByName = certList(field("vcn")),
            headerType = field("type").takeIf { it != "none" }.orEmpty(),
            host = field("host"),
            path = field("path"),
            serviceName = if (network == "grpc") field("path") else "",
            mode = if (network == "grpc" && field("type") == "multi") "multi" else "",
        )
        return ParsedLink(field("ps").ifEmpty { "$address:$port" }, outbound)
    }

    /** SIP002 (ss://base64(method:password)@host:port) and the legacy ss://base64(all) form. */
    private fun parseShadowsocks(link: String): ParsedLink? {
        val body = link.substringAfter("://")
        val normalized = if ('@' in body.substringBefore('#')) {
            link
        } else {
            val decoded = decodeBase64OrNull(body.substringBefore('#')) ?: return null
            "ss://$decoded" + body.substringAfter('#', "").let { if (it.isEmpty()) "" else "#$it" }
        }
        val url = ShareUrl.parse(normalized)
        val userInfo = if (':' in url.userInfo) url.userInfo else decodeBase64OrNull(url.userInfo) ?: return null
        val outbound = Outbound(
            protocol = Protocol.SHADOWSOCKS,
            address = url.host,
            port = url.port,
            credential = userInfo.substringAfter(':'),
            encryption = userInfo.substringBefore(':'),
        )
        return ParsedLink(url.fragment.ifEmpty { "${url.host}:${url.port}" }, outbound)
    }
}

package com.limcore.vpn.parser

import com.limcore.vpn.data.Outbound
import com.limcore.vpn.data.Protocol
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.util.Base64

/** Turns an outbound back into a share link that [ShareLinkParser] (and other clients) read. */
object ShareLinkEncoder {

    fun encode(name: String, o: Outbound): String = when (o.protocol) {
        Protocol.VLESS, Protocol.TROJAN -> standard(name, o)
        Protocol.VMESS -> vmess(name, o)
        Protocol.SHADOWSOCKS -> {
            val userInfo = Base64.getUrlEncoder().withoutPadding().encodeToString("${o.encryption}:${o.credential}".toByteArray())
            "ss://$userInfo@${host(o.address)}:${o.port}#${encode(name)}"
        }
    }

    private fun standard(name: String, o: Outbound): String {
        val params = buildList {
            if (o.protocol == Protocol.VLESS) add("encryption" to o.encryption.ifEmpty { "none" })
            add("type" to o.network)
            add("security" to o.security)
            add("flow" to o.flow)
            add("sni" to o.sni)
            add("fp" to o.fingerprint)
            add("alpn" to o.alpn.joinToString(","))
            if (o.allowInsecure) add("allowInsecure" to "1")
            add("pcs" to o.pinnedPeerCertSha256)
            add("vcn" to o.verifyPeerCertByName)
            add("pbk" to o.publicKey)
            add("sid" to o.shortId)
            add("spx" to o.spiderX)
            add("headerType" to o.headerType)
            add("host" to o.host)
            if (o.network == "kcp") add("seed" to o.path) else add("path" to o.path)
            add("serviceName" to o.serviceName)
            add("mode" to o.mode)
            add("authority" to o.authority)
            add("extra" to o.xhttpExtra)
        }.filter { it.second.isNotEmpty() }
        val query = params.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
        val scheme = o.protocol.name.lowercase()
        return "$scheme://${encode(o.credential)}@${host(o.address)}:${o.port}?$query#${encode(name)}"
    }

    private fun vmess(name: String, o: Outbound): String {
        val json = buildJsonObject {
            put("v", "2")
            put("ps", name)
            put("add", o.address)
            put("port", o.port.toString())
            put("id", o.credential)
            put("aid", "0")
            put("scy", o.encryption.ifEmpty { "auto" })
            put("net", o.network)
            put("type", if (o.network == "grpc" && o.mode == "multi") "multi" else o.headerType.ifEmpty { "none" })
            put("host", o.host)
            put("path", if (o.network == "grpc") o.serviceName else o.path)
            put("tls", if (o.security == "none") "" else o.security)
            put("sni", o.sni)
            put("alpn", o.alpn.joinToString(","))
            put("fp", o.fingerprint)
            if (o.allowInsecure) put("allowInsecure", "1")
            if (o.pinnedPeerCertSha256.isNotEmpty()) put("pcs", o.pinnedPeerCertSha256)
            if (o.verifyPeerCertByName.isNotEmpty()) put("vcn", o.verifyPeerCertByName)
        }
        return "vmess://" + Base64.getEncoder().encodeToString(json.toString().toByteArray())
    }

    private fun host(address: String) = if (':' in address) "[$address]" else address

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}

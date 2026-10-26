package com.limcore.vpn.parser

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareLinkEncoderTest {
    private val links = listOf(
        "vless://11111111-2222-3333-4444-555555555555@r.example.com:443?security=reality&sni=www.microsoft.com&fp=chrome" +
            "&pbk=KEY&sid=abcd&spx=%2F&flow=xtls-rprx-vision&type=tcp#Reality%20NL",
        "vless://id@x.example.com:443?type=xhttp&security=tls&path=%2Fx&host=h.example.com&mode=auto&alpn=h2,http%2F1.1#XHTTP",
        "vless://id@g.example.com:443?type=grpc&security=tls&serviceName=svc&mode=multi#gRPC",
        "trojan://p%40ss@t.example.com:443?security=tls&sni=t.example.com&allowInsecure=1#Trojan",
        "ss://MjAyMi1ibGFrZTMtYWVzLTI1Ni1nY206a2V5@s.example.com:8388#SS",
        "vless://id@[2001:db8::1]:443?security=tls&type=ws&path=%2Fws#v6",
        "vless://id@p.example.com:443?security=tls&type=ws&sni=firefox.com&pcs=AB12,CD34&vcn=p.example.com#Pinned",
    )

    @Test
    fun `links survive encode and parse`() {
        for (link in links) {
            val parsed = ShareLinkParser.parse(link)!!
            val again = ShareLinkParser.parse(ShareLinkEncoder.encode(parsed.name, parsed.outbound))!!
            assertEquals(link, parsed, again)
        }
    }

    @Test
    fun `vmess survives encode and parse`() {
        val base = ShareLinkParser.parse(links[0])!!.outbound
        for (o in listOf(
            base.copy(protocol = com.limcore.vpn.data.Protocol.VMESS, encryption = "auto", flow = "", security = "tls",
                publicKey = "", shortId = "", spiderX = "", network = "ws", path = "/v", host = "v.example.com"),
            base.copy(protocol = com.limcore.vpn.data.Protocol.VMESS, encryption = "auto", flow = "", security = "none",
                publicKey = "", shortId = "", spiderX = "", sni = "", fingerprint = "", network = "grpc",
                serviceName = "svc", mode = "multi"),
        )) {
            val again = ShareLinkParser.parse(ShareLinkEncoder.encode("VM ess", o))!!
            assertEquals("VM ess", again.name)
            // The vmess format carries gRPC's service name in "path" and its mode in "type".
            val parsed = again.outbound.let { if (it.network == "grpc") it.copy(path = "", headerType = "") else it }
            assertEquals(o, parsed)
        }
    }
}

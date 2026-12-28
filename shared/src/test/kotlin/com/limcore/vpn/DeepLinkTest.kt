package com.limcore.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkTest {
    @Test
    fun `add keeps plain urls and decodes encoded ones`() {
        assertEquals(
            DeepLink.Add("https://sub.example.com/s/abc?x=%2F"),
            DeepLink.parse("happ://add/https://sub.example.com/s/abc?x=%2F"),
        )
        assertEquals(
            DeepLink.Add("https://sub.example.com/s/abc"),
            DeepLink.parse("limcore://add/https%3A%2F%2Fsub.example.com%2Fs%2Fabc"),
        )
        assertEquals(DeepLink.Add("vless://id@h:443#A"), DeepLink.parse("HAPP://add/vless://id@h:443#A"))
        assertNull(DeepLink.parse("happ://add/"))
    }

    @Test
    fun `provider imports decode once and keep literal plus signs and escaped URL components`() {
        val url = "https://sub.example.com/a+b%2Fc?sig=d+e%2Bf&k=v#name"
        val encoded = "https%3a%2f%2fsub.example.com%2Fa+b%252Fc%3Fsig%3Dd%2Be%252Bf%26k%3Dv%23name"
        for (prefix in listOf("happ://add/", "incy://add/", "INCY://import/")) {
            assertEquals(DeepLink.Add(url), DeepLink.parse(prefix + url))
            assertEquals(DeepLink.Add(url), DeepLink.parse(prefix + encoded))
            assertNull(DeepLink.parse(prefix))
        }
        assertNull(DeepLink.parse("happ://import/$url"))
        assertNull(DeepLink.parse("other://add/$url"))
        assertNull(DeepLink.parse("incy://import?x=/$url"))
        assertNull(DeepLink.parse("incy://import/happ://add/$url"))
    }

    @Test
    fun `vpn actions with and without ui`() {
        assertEquals(DeepLink.Vpn(DeepLink.VpnAction.TOGGLE, withUi = true), DeepLink.parse("limcore://toggle"))
        assertEquals(DeepLink.Vpn(DeepLink.VpnAction.CONNECT, withUi = false), DeepLink.parse("happ://connect_without_ui"))
        assertEquals(DeepLink.Vpn(DeepLink.VpnAction.DISCONNECT, withUi = false), DeepLink.parse("happ://disconnect_without_ui/"))
        assertEquals(DeepLink.Close(withUi = false), DeepLink.parse("happ://close_without_ui"))
        assertEquals(DeepLink.Open, DeepLink.parse("happ://open"))
        assertEquals(DeepLink.Scan, DeepLink.parse("limcore://scan"))
    }

    @Test
    fun `routing profiles and encrypted links`() {
        assertEquals(DeepLink.AddRouting("eyJOYW1lIjoiQSJ9", activate = false), DeepLink.parse("happ://routing/add/eyJOYW1lIjoiQSJ9"))
        assertEquals(DeepLink.AddRouting("eyJOYW1lIjoiQSJ9", activate = true), DeepLink.parse("happ://routing/onadd/eyJOYW1lIjoiQSJ9"))
        assertEquals(DeepLink.RoutingOff, DeepLink.parse("happ://routing/off"))
        assertEquals(DeepLink.RoutingOff, DeepLink.parse("incy://routing/off"))
        assertEquals(DeepLink.AddRouting("eyJOYW1lIjoiQSJ9", activate = true), DeepLink.parse("INCY://routing/onadd/eyJOYW1lIjoiQSJ9"))
        assertEquals(DeepLink.AddRouting("eyJydWxlcyI6W119", activate = false), DeepLink.parse("v2rayTun://import_route/eyJydWxlcyI6W119"))
        assertEquals(null, DeepLink.parse("v2raytun://install-config?url=x"))
        assertEquals(DeepLink.Encrypted, DeepLink.parse("happ://crypt3/abcdef"))
        assertNull(DeepLink.parse("https://example.com"))
        assertNull(DeepLink.parse("vless://id@h:443"))
    }
}

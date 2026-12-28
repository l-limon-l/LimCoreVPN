package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class SubscriptionLinksTest {
    @Test fun labelExcludesQueryAndPreservesIpv6() {
        assertEquals("example.com", SubscriptionLinks.host("https://example.com?feed=demo"))
        assertEquals("::1", SubscriptionLinks.host("https://[::1]:8080/demo"))
        assertNull(SubscriptionLinks.resetDemand("https://example.com/#?reset-app=1"))
        assertNull(SubscriptionLinks.resetDemand("https://:0?reset-app=1"))
        val badLink = Base64.getEncoder().encodeToString("https://example.com:71000/".toByteArray())
        assertEquals(badLink, SubscriptionLinks.decoded(badLink))
    }


    @Test
    fun `base64 link in either alphabet becomes the link`() {
        val link = "https://sub.example.com/api/sub/abc?x=1&y=~2"
        assertEquals(link, SubscriptionLinks.decoded(Base64.getEncoder().encodeToString(link.toByteArray())))
        assertEquals(link, SubscriptionLinks.decoded(Base64.getUrlEncoder().withoutPadding().encodeToString(link.toByteArray())))
    }

    @Test
    fun `provider links in the clipboard and editor expose only subscription URLs before the reset check`() {
        val url = "https://sub.example.com/a+b?sig=%2F&reset-app=1#name"
        for (prefix in listOf("happ://add/", "incy://add/", "incy://import/")) {
            val decoded = SubscriptionLinks.decoded(" $prefix$url ")
            assertEquals(url, decoded)
            assertEquals("https://sub.example.com/a+b?sig=%2F#name", SubscriptionLinks.resetDemand(decoded))
        }
        for (text in listOf("incy://connect", "happ://close", "incy://routing/off", "other://add/$url",
            "happ://add/incy://import/$url", "incy://import/https%253A%252F%252Fexample.com",
            "happ://add/https://a/%zz", "incy://add/$url\n$url", "incy://import/file:///example")) {
            assertEquals(text, SubscriptionLinks.decoded(text))
        }
    }

    @Test
    fun `other text stays as it is`() {
        for (text in listOf("https://sub.example.com/x", "hello", Base64.getEncoder().encodeToString("vless://a@b:1".toByteArray()), "")) {
            assertEquals(text, SubscriptionLinks.decoded(text))
        }
    }

    @Test
    fun `reset mark is found and removed`() {
        assertEquals("https://e.com/s?a=1#n", SubscriptionLinks.resetDemand("https://e.com/s?a=1&reset-app=1#n"))
        assertEquals("https://e.com/s", SubscriptionLinks.resetDemand("https://e.com/s?reset-app=TRUE"))
        assertNull(SubscriptionLinks.resetDemand("https://e.com/s?reset-app=0"))
        assertNull(SubscriptionLinks.resetDemand("https://e.com/s?a=1"))
        assertNull(SubscriptionLinks.resetDemand("vless://e.com?reset-app=1"))
        assertNull(SubscriptionLinks.resetDemand("https://e.com/s?reset-app=1\nhttps://f.com"))
    }

    @org.junit.Test fun editorRejectsIncompleteAddressesAndAcceptsShortHosts() {
        for (address in listOf("https://x/a", "http://localhost:8080/a", "https://[::1]/a", "https://пример.рф/a?a=1")) {
            org.junit.Assert.assertTrue(address, SubscriptionLinks.validAddress(address))
        }
        for (address in listOf("", "http://", "https:///not-a-host", "https://a:70000", "ftp://example.org", "https://ex ample.org", "https://example.org/a%")) {
            org.junit.Assert.assertFalse(address, SubscriptionLinks.validAddress(address))
        }
    }
}

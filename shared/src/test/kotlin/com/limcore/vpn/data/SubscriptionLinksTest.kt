package com.limcore.vpn.data

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionLinksTest {

    @Test
    fun `base64 link in either alphabet becomes the link`() {
        val link = "https://sub.example.com/api/sub/abc?x=1&y=~2"
        assertEquals(link, SubscriptionLinks.decoded(Base64.getEncoder().encodeToString(link.toByteArray())))
        assertEquals(link, SubscriptionLinks.decoded(Base64.getUrlEncoder().withoutPadding().encodeToString(link.toByteArray())))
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
}

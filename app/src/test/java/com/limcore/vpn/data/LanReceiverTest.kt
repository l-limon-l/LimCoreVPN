package com.limcore.vpn.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class LanReceiverTest {

    @Test
    fun `only the token path takes submissions`() {
        val received = mutableListOf<String>()
        val receiver = LanReceiver { received += it }
        val body = "text=" + java.net.URLEncoder.encode("https://sub.example.com/abc", "UTF-8")
        val raw = "POST /${receiver.token} HTTP/1.1\r\nHost: x\r\nContent-Length: ${body.length}\r\n\r\n$body"
        val request = LanReceiver.readRequest(ByteArrayInputStream(raw.toByteArray()))!!
        assertEquals("POST", request.method)
        assertTrue(String(receiver.handle(request)).startsWith("HTTP/1.1 200"))
        assertEquals(listOf("https://sub.example.com/abc"), received)

        assertTrue(String(receiver.handle(request.copy(path = "/wrong"))).startsWith("HTTP/1.1 404"))
        assertTrue(String(receiver.handle(request.copy(method = "GET", body = ""))).contains("<form"))
        assertEquals(1, received.size)
    }

    @Test
    fun `form fields are url-decoded`() {
        assertEquals("a b&c", LanReceiver.formField("x=1&text=a+b%26c", "text"))
        assertEquals("", LanReceiver.formField("x=1", "text"))
    }
}

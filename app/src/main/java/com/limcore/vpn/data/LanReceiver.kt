package com.limcore.vpn.data

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * "Send from phone" (Happ's sharing to a TV): a tiny web page on the local network where a
 * phone pastes a subscription link, share links, a WG/AWG profile or JSON. The address carries a random token,
 * shown only in the QR code on this screen, so other devices on the network can't post to it.
 * Plain HTTP on the LAN, as in Happ; it runs only while the screen is open.
 */
class LanReceiver(private val onText: (String) -> Unit) {

    private var server: ServerSocket? = null

    val token: String = ByteArray(9).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Starts listening on all interfaces; returns the port. */
    @Synchronized
    fun start(): Int {
        server?.let { return it.localPort }
        val socket = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
        server = socket
        thread(name = "lan-receiver", isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { client.use(::serve) } }
            }
        }
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun serve(client: Socket) {
        client.soTimeout = 15_000
        val input = BufferedInputStream(client.getInputStream())
        val request = readRequest(input) ?: return
        val response = handle(request)
        client.getOutputStream().apply {
            write(response)
            flush()
        }
    }

    /** One HTTP request: method, path and (for POST) the body. */
    data class Request(val method: String, val path: String, val body: String)

    /** The response bytes for [request]; calls onText for a valid submission. */
    fun handle(request: Request): ByteArray {
        if (request.path.substringBefore('?') != "/$token") return reply(404, "Not found")
        return when (request.method) {
            "GET" -> reply(200, page(sent = false))
            "POST" -> {
                val text = formField(request.body, "text").trim()
                if (text.isEmpty()) {
                    reply(200, page(sent = false))
                } else {
                    onText(text)
                    reply(200, page(sent = true))
                }
            }
            else -> reply(405, "Method not allowed")
        }
    }

    private fun page(sent: Boolean): String = """
        <!doctype html><html><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>LimCore</title>
        <style>
        body{font-family:system-ui,sans-serif;background:#171717;color:#eee;margin:0;padding:24px 16px;max-width:560px;margin:auto}
        textarea{width:100%;box-sizing:border-box;min-height:160px;background:#262626;color:#eee;border:1px solid #444;border-radius:12px;padding:12px;font:14px monospace}
        button{margin-top:12px;width:100%;padding:14px;border:0;border-radius:12px;background:#22c55e;color:#000;font-size:16px;font-weight:600}
        p{color:#aaa}
        </style></head><body>
        <h2>LimCore</h2>
        ${if (sent) "<p>✓ Sent / Отправлено</p>" else ""}
        <form method="post">
        <p>Paste a link, Xray JSON or a WireGuard / AmneziaWG .conf file’s contents.<br>
        Вставьте ссылку, Xray JSON или текст файла .conf для WireGuard или AmneziaWG.</p>
        <p>Use a trusted network. This page uses HTTP.<br>Используйте доверенную сеть. Данные передаются по HTTP.</p>
        <textarea name="text" autocomplete="off" spellcheck="false" autocapitalize="off" autofocus></textarea>
        <button type="submit">Send / Отправить</button>
        </form></body></html>
    """.trimIndent()

    companion object {
        private const val MAX_BODY = 1 shl 20

        fun readRequest(input: InputStream): Request? {
            val head = ByteArrayOutputStream()
            var matched = 0
            val end = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
            while (matched < 4) {
                val b = input.read()
                if (b < 0) return null
                head.write(b)
                matched = if (b.toByte() == end[matched]) matched + 1 else if (b.toByte() == end[0]) 1 else 0
                if (head.size() > 16_384) return null
            }
            val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n")
            val parts = lines.first().split(' ')
            if (parts.size < 2) return null
            val length = lines.drop(1)
                .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            if (length !in 0..MAX_BODY) return null
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) break
                read += n
            }
            return Request(parts[0], parts[1], String(body, 0, read, Charsets.UTF_8))
        }

        fun formField(body: String, name: String): String =
            body.split('&').firstOrNull { it.substringBefore('=') == name }
                ?.substringAfter('=', "")
                ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
                .orEmpty()

        private fun reply(code: Int, body: String): ByteArray {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val status = when (code) {
                200 -> "OK"
                404 -> "Not Found"
                else -> "Method Not Allowed"
            }
            val type = if (code == 200) "text/html; charset=utf-8" else "text/plain; charset=utf-8"
            val head = "HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
            return head.toByteArray(Charsets.ISO_8859_1) + bytes
        }
    }
}

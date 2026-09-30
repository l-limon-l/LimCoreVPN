package com.limcore.vpn.parser

import java.net.URLDecoder

/**
 * Lenient parser for share links (scheme://userinfo@host:port/path?query#fragment).
 * java.net.URI rejects many real-world links (unescaped characters in names, etc.).
 */
internal class ShareUrl private constructor(
    val scheme: String,
    val userInfo: String,
    val host: String,
    val port: Int,
    val path: String,
    val query: Map<String, String>,
    val fragment: String,
) {
    fun param(name: String): String = query[name].orEmpty()

    companion object {
        fun parse(link: String): ShareUrl {
            val schemeEnd = link.indexOf("://")
            require(schemeEnd > 0) { "not a URL: $link" }
            val scheme = link.substring(0, schemeEnd).lowercase()
            var rest = link.substring(schemeEnd + 3)

            val fragment = rest.substringAfter('#', "").let(::decode)
            rest = rest.substringBefore('#')
            val query = parseQuery(rest.substringAfter('?', ""))
            rest = rest.substringBefore('?')
            val path = if ('/' in rest) "/" + rest.substringAfter('/') else ""
            rest = rest.substringBefore('/')

            val at = rest.lastIndexOf('@')
            val userInfo = if (at >= 0) decode(rest.substring(0, at)) else ""
            val hostPort = rest.substring(at + 1)

            val (host, portText) = if (hostPort.startsWith("[")) {
                hostPort.substring(1, hostPort.indexOf(']')) to hostPort.substringAfter("]:", "")
            } else {
                hostPort.substringBeforeLast(':') to hostPort.substringAfterLast(':', "")
            }
            val port = portText.toIntOrNull() ?: throw IllegalArgumentException("bad port in $link")
            require(host.isNotEmpty()) { "missing host in $link" }
            return ShareUrl(scheme, userInfo, host, port, path, query, fragment)
        }

        fun parseQuery(query: String): Map<String, String> =
            query.split('&').filter { it.isNotEmpty() }.associate { pair ->
                decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', ""))
            }

        fun decode(value: String): String =
            try {
                URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                value
            }
    }
}

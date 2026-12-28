package com.limcore.vpn.telemetry

/**
 * Removes what could identify a user or their servers from logs and error messages before they
 * leave the device: URLs (subscriptions, share links), e-mails, UUIDs (VLESS/VMess ids), HWIDs, public
 * IP addresses, host names (servers and the sites the user visits), long keys, and user names in
 * home folder paths. Private and loopback addresses, file names, class names and a few hosts the
 * app itself uses stay, since they help reading a log.
 *
 * The same rules are in windows/src/core/Scrubber.cpp and tools/telemetry/src/scrub.js; all three
 * are tested against tools/telemetry/scrub-cases.json.
 */
object Scrubber {
    private val KEEP_HOSTS = listOf("github.com", "githubusercontent.com", "gstatic.com", "google.com", "cloudflare.com", "workers.dev")
    private val PACKAGES = listOf("com.limcore", "com.android", "android", "androidx", "java", "javax", "kotlin", "kotlinx", "dalvik", "sun", "libcore", "go", "golang.org")
    private val EXTENSIONS = setOf(
        "json", "dat", "kt", "java", "go", "cpp", "h", "hpp", "qml", "js", "ts", "txt", "log", "so", "apk", "exe", "dll",
        "xml", "conf", "yaml", "yml", "toml", "png", "ico", "svg", "db", "sh", "py", "zip", "gz", "tar", "mmdb", "srs",
        "ipk", "deb", "rpm", "ini", "cfg", "pem", "key", "crt", "service", "socket", "sock", "pid", "lock", "tmp", "bak",
        "md", "html", "css", "uc", "lua", "jar", "aar", "dmp", "ps1", "bat", "cmd", "mo", "qm",
    )

    private val CREDENTIAL = Regex("""(?i)\b(?:authorization|cookie|set-cookie|password|passwd|token|access_token|(?:private|secret|public|pre[_-]?shared|header[_-]?protection|api)[_-]?key|psk(?:[_-]?key)?|client_priv_key|server_pub_key|last_config)["']?[ \t]*[:=][^\r\n]*""")
    private val URL = Regex("""[A-Za-z][A-Za-z0-9+.-]{0,30}://[^\s"'<>]+""")
    private val EMAIL = Regex("""[\w.+-]{1,64}@[\w-]+(?:\.[\w-]+){1,10}""")
    private val UUID = Regex("""[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}""")
    private val WIN_USER = Regex("""([A-Za-z]:\\Users\\)[^\\/\r\n"']+""")
    private val UNIX_USER = Regex("""(/home/|/Users/)[^/\s"']+""")
    private val HWID = Regex("""(hwid["']?\s*[:=]\s*["']?)[0-9A-Fa-f]{8,64}""", RegexOption.IGNORE_CASE)
    private val IPV6 = Regex("""(?<![\w:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![\w:])""")
    private val IPV4 = Regex("""(?<![\w.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?!\w|\.\d)""")
    private val SECRET = Regex("""(?<![\w/+=-])[A-Za-z0-9+/_-]{32,}={0,2}(?![\w/+=-])""")
    private val DOMAIN = Regex("""(?<![\w.-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.){1,126}[A-Za-z][A-Za-z0-9-]{1,62}(?![\w(-]|\.\w)""")

    fun diagnosticLine(text: String) = scrub(text)

    /** Hide links and named secrets before writing a local error. Use [scrub] for uploads. */
    fun scrubCredentials(text: String): String = CREDENTIAL.replace(URL.replace(text, "<url>"), "<redacted>")

    fun scrub(text: String): String {
        if (text.isEmpty()) return text
        var out = scrubCredentials(text)
        out = EMAIL.replace(out, "<email>")
        out = UUID.replace(out, "<uuid>")
        out = WIN_USER.replace(out) { it.groupValues[1] + "<user>" }
        out = UNIX_USER.replace(out) { it.groupValues[1] + "<user>" }
        out = HWID.replace(out) { it.groupValues[1] + "<hwid>" }
        out = IPV6.replace(out) { m ->
            val v = m.value
            if (v == "::1" || v == "::" || ("::" !in v && v.count { it == ':' } < 5)) v else "<ip6>"
        }
        out = IPV4.replace(out) { m ->
            val o = m.groupValues.drop(1).map { it.toInt() }
            if (o.any { it > 255 } || keepIpv4(o[0], o[1])) m.value else "<ip>"
        }
        out = SECRET.replace(out) { m ->
            val v = m.value
            if (v.any(Char::isDigit) && v.any { it in 'a'..'z' || it in 'A'..'Z' } && !v.startsWith("/")) "<secret>" else v
        }
        out = DOMAIN.replace(out) { m -> if (keepDomain(m.value)) m.value else "<host>" }
        return out
    }

    private fun keepIpv4(a: Int, b: Int) =
        a == 0 || a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) || (a == 198 && (b == 18 || b == 19)) || a == 255

    private fun keepDomain(token: String): Boolean {
        if (token.any { it in 'A'..'Z' }) return true
        if (token.substringAfterLast('.') in EXTENSIONS) return true
        if (PACKAGES.any { token == it || token.startsWith("$it.") }) return true
        return KEEP_HOSTS.any { token == it || token.endsWith(".$it") }
    }
}

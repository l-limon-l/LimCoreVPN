package com.limcore.vpn.parser

import java.util.Base64

/** Decodes standard or URL-safe base64, with or without padding; null if [text] isn't base64. */
internal fun decodeBase64OrNull(text: String): String? {
    val clean = text.trim().replace("\n", "").replace("\r", "")
    if (clean.isEmpty()) return null
    val padded = clean.trimEnd('=').let { it + "=".repeat((4 - it.length % 4) % 4) }
    return try {
        val decoder = if ('-' in padded || '_' in padded) Base64.getUrlDecoder() else Base64.getDecoder()
        String(decoder.decode(padded), Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }
}

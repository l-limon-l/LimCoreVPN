package com.limcore.vpn

import android.content.Context
import android.net.Uri
import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.parser.SubscriptionParser
import com.limcore.vpn.parser.WireGuardConf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

internal const val MAX_IMPORT_FILE = 8 * 1024 * 1024
internal const val EXTRA_WIREGUARD = "com.limcore.vpn.WIREGUARD"

private val wireGuardSchemes = setOf("awg", "amneziawg", "wireguard", "wg", "vpn")

internal fun isWireGuardLink(text: String) = text.substringBefore("://", "").lowercase() in wireGuardSchemes

/** External .conf and VPN links only open one local profile. No commands or URL fetch as a fallback. */
internal fun externalWireGuard(text: String, fromFile: Boolean): ImportedServer.XrayJson? {
    return try {
        val config = if (fromFile) {
            WireGuardConf.parse(text) ?: return null
        } else {
            if (!isWireGuardLink(text) || '\r' in text || '\n' in text) return null
            text
        }
        SubscriptionParser.parse(config).singleOrNull() as? ImportedServer.XrayJson
    } catch (_: Exception) {
        // Never log a parser exception containing part of the original profile.
        null
    }
}

/** Both file pickers use the same size limit, error messages and background reader. */
internal suspend fun Context.readImportText(uri: Uri, onError: (String) -> Unit): String? {
    val result = withContext(Dispatchers.IO) {
        try {
            contentResolver.openInputStream(uri)?.use { readImport(it) }
        } catch (_: Exception) {
            null
        }
    }
    when (result) {
        is ImportedFile.Text -> return result.value
        ImportedFile.Empty -> onError(getString(R.string.file_empty))
        ImportedFile.TooLarge -> onError(getString(R.string.file_too_large))
        null -> onError(getString(R.string.file_cannot_read))
    }
    return null
}

internal sealed interface ImportedFile {
    data class Text(val value: String) : ImportedFile
    data object Empty : ImportedFile
    data object TooLarge : ImportedFile
}

internal fun readImport(input: InputStream, limit: Int = MAX_IMPORT_FILE): ImportedFile {
    val bytes = input.readNBytesCompat(limit + 1)
    if (bytes.size > limit) return ImportedFile.TooLarge
    val text = bytes.decodeToString().removePrefix("\uFEFF")
    return if (text.isBlank()) ImportedFile.Empty else ImportedFile.Text(text)
}

/** Reads at most [limit] bytes (InputStream.readNBytes needs API 33). */
internal fun InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(minOf(limit, 64 * 1024))
    while (out.size() < limit) {
        val read = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (read < 0) break
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

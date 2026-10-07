package com.limcore.vpn.data

import android.content.Context
import androidx.core.content.edit
import com.limcore.vpn.vpn.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/** The promoted link and its own title (null = the default one for the kind of link). */
data class PromoLink(val url: String, val title: String?)

/**
 * A link (a friend's channel) promoted by a card above the servers on the home screen; users can't
 * hide it, it is switched remotely by `promo.txt` in the releases repository, `key: value` lines:
 *
 *     ad_show: 1                      1 shows it, 0 hides it
 *     ad_url: https://t.me/channel    optional: Telegram, Instagram, WhatsApp, VK, YouTube or a site
 *     ad_title: Our channel           optional, the card's title
 *
 * The last fetched values are kept; until the first fetch nothing is shown.
 */
class Promo(private val context: Context, private val updater: AppUpdater) {
    private val prefs = context.getSharedPreferences("promo", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    /** The link while the promo is on, else null. */
    val state: StateFlow<PromoLink?> = _state.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, REMOTE_PATH)
        runCatching {
            updater.fetch(REMOTE_PATH, file, TIMEOUT_MS) {}
            val values = parse(file.readText())
            val show = values["adshow"]?.trim() == "1"
            val url = values["adurl"]?.takeIf { it.startsWith("https://") } ?: DEFAULT_URL
            val title = values["adtitle"]?.takeIf { it.isNotEmpty() }
            prefs.edit {
                putBoolean(KEY_SHOW, show)
                putString(KEY_URL, url)
                putString(KEY_TITLE, title)
            }
            _state.value = read()
            AppLog.i("promo: ${if (show) "shown" else "hidden"}")
        }.onFailure { AppLog.e("promo flag not updated", it) }
    }

    private fun read(): PromoLink? =
        if (prefs.getBoolean(KEY_SHOW, false)) {
            PromoLink(prefs.getString(KEY_URL, null) ?: DEFAULT_URL, prefs.getString(KEY_TITLE, null))
        } else {
            null
        }

    companion object {
        const val DEFAULT_URL = "https://t.me/ShizaVladikaaa"
        private const val REMOTE_PATH = "promo.txt"
        private const val TIMEOUT_MS = 20_000
        private const val KEY_SHOW = "show"
        private const val KEY_URL = "url"
        private const val KEY_TITLE = "title"

        /** `key: value` lines; keys lose case, spaces, '_' and '-' ("ad_show", "Add show" → "adshow"/"addshow"). */
        fun parse(text: String): Map<String, String> = text.lineSequence()
            .mapNotNull { line ->
                val i = line.indexOfAny(charArrayOf(':', '='))
                if (i <= 0) return@mapNotNull null
                val key = line.substring(0, i).lowercase().filter { it.isLetterOrDigit() }.replace("addshow", "adshow")
                key to line.substring(i + 1).trim()
            }
            .toMap()
    }
}

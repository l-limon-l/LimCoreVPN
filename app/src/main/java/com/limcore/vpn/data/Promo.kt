package com.limcore.vpn.data

import android.content.Context
import android.os.SystemClock
import com.limcore.vpn.vpn.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.security.MessageDigest

/**
 * One promoted link. Texts are by language ("ru", "en", "" for any); [icon] is a built-in mark
 * ([PromoMark] name) or null when [iconFile] holds a downloaded picture, or neither (the mark
 * follows the link's host).
 */
data class PromoCard(
    val url: String,
    val title: Map<String, String>,
    val subtitle: Map<String, String>,
    val icon: String?,
    val iconFile: File?,
    /** Badge background behind a built-in mark: one color or a gradient (ARGB). */
    val colors: List<Int>,
)

/** Text in [language], else English, else whatever there is. */
fun Map<String, String>.forLanguage(language: String): String? =
    this[language] ?: this[""] ?: this["en"] ?: values.firstOrNull()

/**
 * Cards above the servers on the home screen, a row users can't hide, set remotely by
 * `promo.json` on limcore.org/updates/promo/ (github.com/l-limon-l/LimCore-Promo as the fallback),
 * which the Windows app reads too:
 *
 *     {"show": true, "cards": [{
 *         "url": "https://t.me/channel",
 *         "title": {"ru": "Наш канал", "en": "Our channel"},   (or one string; optional)
 *         "subtitle": "t.me/channel",                           (optional, the link by default)
 *         "icon": "icons/channel.png",                          (a file of the repo, an https URL,
 *                                                               or telegram, instagram, whatsapp,
 *                                                               vk, youtube, globe; optional)
 *         "color": "#229ED9",                                   (or ["#2AABEE", "#229ED9"]; optional)
 *         "platforms": ["android", "windows"],                  (optional, all by default)
 *         "show": true                                          (optional)
 *     }]}
 *
 * The last fetched file and its pictures are kept; until the first fetch nothing is shown.
 */
class Promo(private val context: Context, private val updater: AppUpdater) {
    private val dir = File(context.filesDir, "promo")
    private val stored = File(dir, "promo.json")
    private val _cards = MutableStateFlow(load())

    /** The cards to show; empty while switched off. */
    val cards: StateFlow<List<PromoCard>> = _cards.asStateFlow()

    @Volatile private var lastRefresh = 0L

    /** [refresh] unless one ran less than [maxAgeMs] ago (on every return to the app, so it stays cheap). */
    suspend fun refreshIfStale(maxAgeMs: Long) {
        if (lastRefresh == 0L || SystemClock.elapsedRealtime() - lastRefresh >= maxAgeMs) refresh()
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        lastRefresh = SystemClock.elapsedRealtime()
        runCatching {
            dir.mkdirs()
            val fetched = File(context.cacheDir, "promo.json")
            updater.fetch(REMOTE_PATH, fetched, TIMEOUT_MS, BASES) {}
            val cards = parse(fetched.readText())
            // Pictures first, so the cards don't show up without them. Each refresh fetches them
            // again, so a picture changed in the repo shows without renaming it; one that fails
            // keeps the copy there is (or leaves its card with the mark of the link's host).
            cards.distinctBy { it.iconSource }.forEach { card ->
                val file = card.iconFile ?: return@forEach
                runCatching { download(card.iconSource!!, file) }.onFailure { AppLog.e("promo icon ${card.iconSource}", it) }
            }
            fetched.copyTo(stored, overwrite = true)
            val keep = cards.mapNotNull { it.iconFile?.name }.toSet() + stored.name
            dir.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
            _cards.value = load()
            AppLog.i("promo: ${_cards.value.size} cards")
        }.onFailure { AppLog.e("promo not updated", it) }
    }

    private suspend fun download(source: String, file: File) {
        val part = File(dir, file.name + ".part")
        if (source.startsWith("https://")) {
            updater.fetch(source, part, TIMEOUT_MS, listOf("")) {}
        } else {
            updater.fetch(source.removePrefix("/"), part, TIMEOUT_MS, BASES) {}
        }
        // The same picture again: the file (and its time, which the card keys on) stays.
        if (file.exists() && file.readBytes().contentEquals(part.readBytes())) {
            part.delete()
            return
        }
        check(part.renameTo(file)) { "promo icon not saved" }
    }

    private fun load(): List<PromoCard> = runCatching {
        parse(stored.readText()).map { it.card.copy(iconFile = it.card.iconFile?.takeIf(File::exists)) }
    }.getOrDefault(emptyList())

    /** A card with where its picture comes from. */
    private class Parsed(val card: PromoCard, val iconSource: String?) {
        val iconFile get() = card.iconFile
    }

    private fun parse(text: String): List<Parsed> {
        val root = json.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        if (root.bool("show") == false) return emptyList()
        val list = (root["cards"] as? JsonArray).orEmpty()
        return list.mapNotNull { element ->
            val card = element as? JsonObject ?: return@mapNotNull null
            if (card.bool("show") == false) return@mapNotNull null
            val platforms = (card["platforms"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }
            if (platforms != null && PLATFORM !in platforms) return@mapNotNull null
            val url = card.string("url")?.takeIf { it.startsWith("https://") || it.startsWith("tg://") } ?: return@mapNotNull null
            val icon = card.string("icon")?.trim()?.takeIf { it.isNotEmpty() }
            val mark = icon?.lowercase()?.takeIf { it in PromoMark.NAMES }
            val source = icon?.takeIf { mark == null }
            Parsed(
                PromoCard(
                    url = url,
                    title = texts(card["title"]),
                    subtitle = texts(card["subtitle"]),
                    icon = mark,
                    iconFile = source?.let { File(dir, "icon-" + sha1(it)) },
                    colors = colors(card["color"]),
                ),
                source,
            )
        }
    }

    private fun texts(element: JsonElement?): Map<String, String> = when (element) {
        is JsonPrimitive -> element.contentOrNull?.takeIf { it.isNotBlank() }?.let { mapOf("" to it) }.orEmpty()
        is JsonObject -> element.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { k.lowercase() to it } }.toMap()
        else -> emptyMap()
    }

    private fun colors(element: JsonElement?): List<Int> {
        val values = when (element) {
            is JsonPrimitive -> listOfNotNull(element.contentOrNull)
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            else -> emptyList()
        }
        return values.mapNotNull(::parseColor)
    }

    companion object {
        const val REPOSITORY = "l-limon-l/LimCore-Promo"
        private const val PLATFORM = "android"
        private const val REMOTE_PATH = "promo.json"
        private const val TIMEOUT_MS = 20_000
        internal val BASES = listOf(
            "https://limcore.org/updates/promo/",
            "https://raw.githubusercontent.com/$REPOSITORY/main/",
            "https://github.com/$REPOSITORY/raw/main/",
        )
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.intOrNull?.let { n -> n != 0 } }

        /** #RGB, #RRGGBB or #AARRGGBB. */
        fun parseColor(text: String): Int? {
            val hex = text.trim().removePrefix("#")
            val full = when (hex.length) {
                3 -> "FF" + hex.map { "$it$it" }.joinToString("")
                6 -> "FF$hex"
                8 -> hex
                else -> return null
            }
            return full.toLongOrNull(16)?.toInt()
        }

        private fun sha1(text: String) =
            MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    }
}

/** Built-in badge marks a card can name instead of a picture. */
object PromoMark {
    val NAMES = setOf("telegram", "instagram", "whatsapp", "vk", "youtube", "globe")
}

package com.limcore.vpn.data

/**
 * Where [AppSettings] keeps its values: SharedPreferences on Android, a JSON file on the
 * desktop. Reads return [default] for a missing key.
 */
interface KeyValueStore {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getInt(key: String, default: Int): Int
    fun getString(key: String, default: String?): String?
    fun getStringSet(key: String, default: Set<String>?): Set<String>?

    /** Applies the writes of [block] together. */
    fun edit(block: Editor.() -> Unit)

    interface Editor {
        fun putBoolean(key: String, value: Boolean)
        fun putInt(key: String, value: Int)
        fun putString(key: String, value: String)
        fun putStringSet(key: String, value: Set<String>)
        fun clear()
    }
}

/** What the platform tells the shared code about the running app. */
object Platform {
    /** versionName of the app, for User-Agents. Set once at startup. */
    @Volatile
    var appVersion: String = "dev"
}

/** User-Agent choices for downloading geo files (Happ's user-agent-geo-files names). */
object GeoUserAgents {
    const val DEFAULT = "chrome-android"
    const val DEFAULT_DESKTOP = "chrome-win"

    val all: Map<String, String>
        get() = linkedMapOf(
            "chrome-android" to "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/139.0.0.0 Mobile Safari/537.36",
            "chrome-win" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/139.0.0.0 Safari/537.36",
            "safari-mac" to "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
                "Version/18.5 Safari/605.1.15",
            "safari-ios" to "Mozilla/5.0 (iPhone; CPU iPhone OS 18_5 like Mac OS X) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/18.5 Mobile/15E148 Safari/604.1",
            "firefox" to "Mozilla/5.0 (X11; Linux x86_64; rv:142.0) Gecko/20100101 Firefox/142.0",
            "limcore" to "LimCore/${Platform.appVersion}",
        )
}

/**
 * Moves [source] over [target] in one step. File.renameTo can't replace an existing file
 * on Windows, so a plain rename would silently keep the old contents there.
 */
fun replaceFile(source: java.io.File, target: java.io.File) {
    try {
        java.nio.file.Files.move(
            source.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
        java.nio.file.Files.move(source.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
}

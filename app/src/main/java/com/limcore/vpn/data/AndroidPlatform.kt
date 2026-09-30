package com.limcore.vpn.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit

/** [KeyValueStore] backed by SharedPreferences. */
class SharedPreferencesStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun getBoolean(key: String, default: Boolean) = prefs.getBoolean(key, default)
    override fun getInt(key: String, default: Int) = prefs.getInt(key, default)
    override fun getString(key: String, default: String?): String? = prefs.getString(key, default)
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? = prefs.getStringSet(key, default)

    override fun edit(block: KeyValueStore.Editor.() -> Unit) = prefs.edit {
        val editor = this
        object : KeyValueStore.Editor {
            override fun putBoolean(key: String, value: Boolean) { editor.putBoolean(key, value) }
            override fun putInt(key: String, value: Int) { editor.putInt(key, value) }
            override fun putString(key: String, value: String) { editor.putString(key, value) }
            override fun putStringSet(key: String, value: Set<String>) { editor.putStringSet(key, value) }
            override fun clear() { editor.clear() }
        }.block()
    }
}

/** The app's settings, in the "settings" SharedPreferences. */
fun AppSettings(context: Context) =
    AppSettings(SharedPreferencesStore(context.getSharedPreferences("settings", Context.MODE_PRIVATE)))

/** Subscription downloads identifying this phone (HWID derived from ANDROID_ID). */
fun SubscriptionFetcher(context: Context) = SubscriptionFetcher {
    @SuppressLint("HardwareIds")
    val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
    DeviceIdentity(SubscriptionFetcher.hwidOf(androidId), "Android", Build.VERSION.RELEASE, Build.MODEL)
}

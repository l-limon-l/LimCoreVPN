package com.limcore.vpn.data

/** Settings kept in memory, for tests. */
internal class MemoryStore : KeyValueStore {
    val values = mutableMapOf<String, Any>()
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, default: Set<String>?) = values[key] as? Set<String> ?: default
    override fun edit(block: KeyValueStore.Editor.() -> Unit) {
        object : KeyValueStore.Editor {
            override fun putBoolean(key: String, value: Boolean) { values[key] = value }
            override fun putInt(key: String, value: Int) { values[key] = value }
            override fun putString(key: String, value: String) { values[key] = value }
            override fun putStringSet(key: String, value: Set<String>) { values[key] = value }
            override fun clear() = values.clear()
        }.block()
    }
}

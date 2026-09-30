package com.limcore.desktop.data

import com.limcore.vpn.data.KeyValueStore
import com.limcore.vpn.data.replaceFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File

/** [KeyValueStore] kept as one JSON object in [file] (the desktop's SharedPreferences). */
class JsonFileStore(private val file: File) : KeyValueStore {
    private val values: MutableMap<String, JsonElement> = load()

    override fun getBoolean(key: String, default: Boolean) =
        synchronized(this) { (values[key] as? JsonPrimitive)?.booleanOrNull } ?: default

    override fun getInt(key: String, default: Int) =
        synchronized(this) { (values[key] as? JsonPrimitive)?.intOrNull } ?: default

    override fun getString(key: String, default: String?): String? =
        synchronized(this) { (values[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull } ?: default

    override fun getStringSet(key: String, default: Set<String>?): Set<String>? =
        synchronized(this) { (values[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() } ?: default

    override fun edit(block: KeyValueStore.Editor.() -> Unit) {
        synchronized(this) {
            object : KeyValueStore.Editor {
                override fun putBoolean(key: String, value: Boolean) { values[key] = JsonPrimitive(value) }
                override fun putInt(key: String, value: Int) { values[key] = JsonPrimitive(value) }
                override fun putString(key: String, value: String) { values[key] = JsonPrimitive(value) }
                override fun putStringSet(key: String, value: Set<String>) { values[key] = JsonArray(value.map(::JsonPrimitive)) }
                override fun clear() = values.clear()
            }.block()
            save()
        }
    }

    private fun load(): MutableMap<String, JsonElement> = try {
        if (file.exists()) (Json.parseToJsonElement(file.readText()) as JsonObject).toMutableMap() else mutableMapOf()
    } catch (_: Exception) {
        mutableMapOf()
    }

    private fun save() {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(JsonObject(values.toMap()).toString())
        replaceFile(tmp, file)
    }
}

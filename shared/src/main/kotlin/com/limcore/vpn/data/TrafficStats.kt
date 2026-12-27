package com.limcore.vpn.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

@Serializable
data class TrafficAmount(val upload: Long = 0, val download: Long = 0) {
    operator fun plus(other: TrafficAmount) = TrafficAmount(upload + other.upload, download + other.download)
    val total: Long get() = upload + download
}

data class TrafficSummary(val today: TrafficAmount, val month: TrafficAmount, val total: TrafficAmount, val since: String?)

/** Tunnel traffic per day (ISO date → bytes), persisted as JSON. */
class TrafficStats(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _days = MutableStateFlow(load())
    val days: StateFlow<Map<String, TrafficAmount>> = _days.asStateFlow()
    private var dirty = false

    @Synchronized
    fun add(upload: Long, download: Long, date: LocalDate = LocalDate.now()) {
        if (upload <= 0 && download <= 0) return
        val key = date.toString()
        _days.update { it + (key to (it[key] ?: TrafficAmount()) + TrafficAmount(upload.coerceAtLeast(0), download.coerceAtLeast(0))) }
        dirty = true
    }

    @Synchronized
    fun flush() {
        if (!dirty) return
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(DaysSerializer, _days.value))
        replaceFile(tmp, file)
        dirty = false
    }

    @Synchronized
    fun reset() {
        _days.value = emptyMap()
        dirty = true
        flush()
    }

    private fun load(): Map<String, TrafficAmount> = try {
        if (file.exists()) json.decodeFromString(DaysSerializer, file.readText()) else emptyMap()
    } catch (_: Exception) {
        emptyMap()
    }

    companion object {
        private val DaysSerializer = kotlinx.serialization.builtins.MapSerializer(
            String.serializer(),
            TrafficAmount.serializer(),
        )

        fun summarize(days: Map<String, TrafficAmount>, today: LocalDate = LocalDate.now()): TrafficSummary {
            val month = today.toString().substring(0, 7)
            return TrafficSummary(
                today = days[today.toString()] ?: TrafficAmount(),
                month = days.filterKeys { it.startsWith(month) }.values.fold(TrafficAmount(), TrafficAmount::plus),
                total = days.values.fold(TrafficAmount(), TrafficAmount::plus),
                since = days.keys.minOrNull(),
            )
        }
    }
}

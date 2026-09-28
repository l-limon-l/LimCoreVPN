package com.limcore.vpn.data

import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.parser.SubscriptionParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Subscriptions, servers and the current selection, persisted as JSON in app storage. */
class ProfileRepository(
    private val file: File,
    private val fetcher: SubscriptionFetcher,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _data = MutableStateFlow(load())
    val data: StateFlow<StoredData> = _data.asStateFlow()

    /** Device id sent to subscription panels. */
    val hwid: String get() = fetcher.hwid

    val selectedProfile: Profile?
        get() = _data.value.let { d -> d.profiles.firstOrNull { it.id == d.selectedProfileId } }

    fun select(profileId: String) = mutate { it.copy(selectedProfileId = profileId) }

    /** Adds a subscription by URL and downloads it. */
    suspend fun addSubscription(url: String): Subscription {
        val existing = _data.value.subscriptions.firstOrNull { it.url == url }
        if (existing != null) return refresh(existing.id)
        val subscription = Subscription(id = UUID.randomUUID().toString(), url = url, name = hostOf(url))
        mutate { it.copy(subscriptions = it.subscriptions + subscription) }
        return try {
            refresh(subscription.id)
        } catch (e: Exception) {
            deleteSubscription(subscription.id)
            throw e
        }
    }

    /** Re-downloads a subscription, replacing its servers but keeping the selection by name. */
    /**
     * Re-downloads a subscription. Parsing and saving (~1 MB of JSON) happen off the main
     * thread. Servers keep their ids across updates (matched by name), so the selection
     * and measured delays survive.
     */
    suspend fun refresh(subscriptionId: String): Subscription = withContext(Dispatchers.IO) {
        refreshBlocking(subscriptionId)
    }

    private fun refreshBlocking(subscriptionId: String): Subscription {
        val subscription = _data.value.subscriptions.first { it.id == subscriptionId }
        val fetched = fetcher.fetch(subscription.url)
        val servers = SubscriptionParser.parse(fetched.body)
        check(servers.isNotEmpty()) { "В подписке нет поддерживаемых серверов" }
        val meta = SubscriptionParser.parseMeta(fetched.headers)
        val updated = subscription.copy(
            name = meta.title?.takeIf { it.isNotBlank() } ?: subscription.name,
            updatedAt = System.currentTimeMillis(),
            upload = meta.upload,
            download = meta.download,
            total = meta.total,
            expire = meta.expire,
            updateIntervalHours = meta.updateIntervalHours,
            supportUrl = meta.supportUrl,
            webPageUrl = meta.webPageUrl,
            announce = meta.announce,
            pingOnOpen = meta.pingOnOpen,
        )
        mutate { d ->
            val oldProfiles = d.profiles.filter { it.subscriptionId == subscriptionId }
            val oldIds = oldProfiles.groupBy({ it.name }, { it.id }).mapValues { it.value.toMutableList() }
            val newProfiles = servers.map { server ->
                val profile = server.toProfile(subscriptionId)
                oldIds[profile.name]?.removeFirstOrNull()?.let { profile.copy(id = it) } ?: profile
            }
            val selectedName = oldProfiles.firstOrNull { it.id == d.selectedProfileId }?.name
            val selection = when {
                selectedName == null -> d.selectedProfileId ?: newProfiles.firstOrNull()?.id
                else -> newProfiles.firstOrNull { it.name == selectedName }?.id ?: newProfiles.first().id
            }
            d.copy(
                subscriptions = d.subscriptions.map { if (it.id == subscriptionId) updated else it },
                profiles = d.profiles.filterNot { it.subscriptionId == subscriptionId } + newProfiles,
                selectedProfileId = selection,
            )
        }
        return updated
    }

    fun deleteSubscription(subscriptionId: String) = mutate { d ->
        val profiles = d.profiles.filterNot { it.subscriptionId == subscriptionId }
        d.copy(
            subscriptions = d.subscriptions.filterNot { it.id == subscriptionId },
            profiles = profiles,
            selectedProfileId = d.selectedProfileId.takeIf { id -> profiles.any { it.id == id } }
                ?: profiles.firstOrNull()?.id,
        )
    }

    fun deleteProfile(profileId: String) = mutate { d ->
        val profiles = d.profiles.filterNot { it.id == profileId }
        d.copy(
            profiles = profiles,
            selectedProfileId = d.selectedProfileId.takeIf { it != profileId } ?: profiles.firstOrNull()?.id,
        )
    }

    /**
     * Imports pasted text: a subscription URL, share links or Xray JSON.
     * Returns the number of servers added.
     */
    suspend fun import(text: String): Int = withContext(Dispatchers.Default) {
        val trimmed = text.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            val subscription = addSubscription(trimmed.lines().first().trim())
            return@withContext _data.value.profiles.count { it.subscriptionId == subscription.id }
        }
        val servers = SubscriptionParser.parse(trimmed)
        require(servers.isNotEmpty()) { "Не найдено поддерживаемых конфигураций" }
        val profiles = servers.map { it.toProfile(subscriptionId = null) }
        mutate { d ->
            d.copy(profiles = d.profiles + profiles, selectedProfileId = profiles.first().id)
        }
        profiles.size
    }

    private fun ImportedServer.toProfile(subscriptionId: String?): Profile {
        val id = UUID.randomUUID().toString()
        return when (this) {
            is ImportedServer.Link -> Profile(id, name, subscriptionId, outbound = parsed.outbound)
            is ImportedServer.XrayJson -> Profile(
                id, name, subscriptionId, xrayJson = json, address = address, port = port,
                description = description, transport = transport,
            )
        }
    }

    @Synchronized
    private fun mutate(change: (StoredData) -> StoredData) {
        _data.update(change)
        save(_data.value)
    }

    private fun load(): StoredData = try {
        if (file.exists()) json.decodeFromString<StoredData>(file.readText()) else StoredData()
    } catch (_: Exception) {
        StoredData()
    }

    private fun save(data: StoredData) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(StoredData.serializer(), data))
        tmp.renameTo(file)
    }

    private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':')
}

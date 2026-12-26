package com.limcore.vpn.data

import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.parser.SubscriptionParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** Subscriptions, servers and the current selection, persisted as JSON in app storage. */
@OptIn(ExperimentalSerializationApi::class)
class ProfileRepository(
    private val file: File,
    private val fetcher: SubscriptionFetcher,
    private val selection: KeyValueStore? = null,
    private val dispatchWrite: (() -> Unit) -> Unit = { it() },
) {
    /** Settings → Subscriptions, for options a subscription leaves to the global ones. */
    var defaults: () -> SubscriptionDefaults = { SubscriptionDefaults() }

    /**
     * Called after each update with the provider's headers (app-wide settings, routing);
     * the flag is true on the subscription's first download.
     */
    var onProviderHeaders: (Subscription, SubscriptionMeta, Boolean) -> Unit = { _, _, _ -> }

    private val json = Json { ignoreUnknownKeys = true }
    // Android warms this up on IO. Services and widgets always see a complete snapshot.
    private val _data by lazy { MutableStateFlow(load()) }
    val data: StateFlow<StoredData> by lazy { _data.asStateFlow() }
    private val diskLock = Any()
    private var revision = 0L
    private var savedRevision = 0L

    /** Device id sent to subscription panels. */
    /** The device as it really is (Settings → About shows it next to the user's values). */
    val realDevice: DeviceIdentity get() = fetcher.device

    val selectedProfile: Profile?
        get() = _data.value.let { d -> d.profiles.firstOrNull { it.id == d.selectedProfileId } }

    fun select(profileId: String) = mutate { it.copy(selectedProfileId = profileId) }

    /**
     * Adds a subscription and downloads it. [options] carries what the user chose in the
     * add sheet (name, hide settings, insecure TLS…); its id and URL are replaced.
     */
    suspend fun addSubscription(given: String, options: Subscription? = null): Subscription {
        val url = SubscriptionLinks.decoded(given.trim())
        // "Prohibit duplicates": the same URL updates the subscription that's already there.
        val existing = _data.value.subscriptions.firstOrNull { it.url == url }.takeIf { defaults().rejectDuplicates }
        if (existing != null) return refresh(existing.id)
        val subscription = (options ?: Subscription(id = "", url = url, name = ""))
            .copy(id = UUID.randomUUID().toString(), url = url, name = hostOf(url))
        mutate { it.copy(subscriptions = it.subscriptions + subscription) }
        return try {
            refresh(subscription.id)
        } catch (e: Exception) {
            deleteSubscription(subscription.id)
            throw e
        }
    }

    /** Changes a subscription's own settings (name, options, pin…). */
    fun updateSubscription(subscriptionId: String, change: (Subscription) -> Subscription) = mutate { d ->
        d.copy(subscriptions = d.subscriptions.map { if (it.id == subscriptionId) change(it) else it })
    }

    /**
     * Saves a server edited by hand. [configJson] must hold one Xray config; the server
     * becomes a JSON profile (as in Happ, a subscription update brings back the provider's version).
     */
    fun saveProfile(profileId: String, name: String, configJson: String) {
        val server = SubscriptionParser.parse(configJson).singleOrNull() as? ImportedServer.XrayJson
            ?: throw IllegalArgumentException("Нужна одна конфигурация Xray с разделом outbounds")
        mutate { d ->
            d.copy(
                profiles = d.profiles.map { p ->
                    if (p.id != profileId) {
                        p
                    } else {
                        p.copy(
                            name = name.trim().ifEmpty { server.name },
                            outbound = null,
                            xrayJson = server.json,
                            address = server.address,
                            port = server.port,
                            description = server.description.ifEmpty { p.description },
                            transport = server.transport,
                        )
                    }
                },
            )
        }
    }

    /**
     * Re-downloads a subscription. Parsing and saving (~1 MB of JSON) happen off the main
     * thread. Servers keep their ids across updates (matched by name), so the selection
     * and measured delays survive.
     */
    suspend fun refresh(subscriptionId: String): Subscription = withContext(Dispatchers.IO) {
        refreshBlocking(subscriptionId)
    }

    /**
     * [moved]: the second download after the answer moved the subscription (new-url / new-domain):
     * it comes from the new address at once, so that answer's servers and settings apply now rather
     * than at the next update (Happ 4.8.3, part D).
     */
    private fun refreshBlocking(subscriptionId: String, moved: Boolean = false): Subscription {
        val subscription = _data.value.subscriptions.first { it.id == subscriptionId }
        val options = SubscriptionFetcher.Options(
            sendHwid = subscription.hwidRequired || (subscription.sendHwid ?: defaults().sendHwid),
            hwidInCookie = subscription.hwidInCookie,
            allowInsecure = subscription.allowInsecure,
            timeoutSeconds = subscription.requestTimeoutSeconds ?: defaults().timeoutSeconds,
            userAgent = subscription.userAgent,
            // The subscription's own values first, then the app-wide ones, then the real device.
            device = fetcher.device.overriddenBy(defaults().device).overriddenBy(subscription.customDevice),
        )
        // The provider's fallback-url is tried when the main address is down or blocked.
        val fetched = try {
            fetcher.fetch(subscription.url, options)
        } catch (e: Exception) {
            if (subscription.fallbackUrl.isBlank() || subscription.fallbackUrl == subscription.url) throw e
            fetcher.fetch(subscription.fallbackUrl, options)
        }
        val servers = SubscriptionParser.parse(fetched.body)
        check(servers.isNotEmpty()) { "В подписке нет поддерживаемых серверов" }
        // "#name: value" lines of the body count as headers; real headers of the same name win.
        val headers = SubscriptionParser.bodyParams(fetched.body) + fetched.headers.mapKeys { it.key.lowercase() }
        val meta = SubscriptionParser.parseMeta(headers).copy(routingLinks = SubscriptionParser.routingLinks(fetched.body))
        lateinit var updated: Subscription
        mutate { d ->
            // The user may change subscription settings while the download is in flight.
            val current = d.subscriptions.first { it.id == subscriptionId }
            updated = ProviderHeaders.apply(current, meta).copy(
                autoSwitch = when (headers["auto-switch"]?.trim()) {
                    "1" -> true
                    "0" -> false
                    else -> null
                },
            )
            val oldProfiles = d.profiles.filter { it.subscriptionId == subscriptionId }
            val oldIds = oldProfiles.groupBy({ it.name }, { it.id }).mapValues { ArrayDeque(it.value) }
            val newProfiles = servers.map { server ->
                val profile = server.toProfile(subscriptionId)
                oldIds[profile.name]?.removeFirstOrNull()?.let { profile.copy(id = it) } ?: profile
            }
            val selectedName = oldProfiles.firstOrNull { it.id == d.selectedProfileId }?.name
            val selection = when {
                // A selection left pointing at a server that's gone (restored backup data) counts as none.
                selectedName == null -> d.selectedProfileId?.takeIf { id -> d.profiles.any { it.id == id } }
                    ?: newProfiles.firstOrNull()?.id
                // Part D: the selected server keeps its id (same name, same place among equal names),
                // so it stays selected even when several share its name; gone: one of that name.
                else -> newProfiles.firstOrNull { it.id == d.selectedProfileId }?.id
                    ?: newProfiles.firstOrNull { it.name == selectedName }?.id ?: newProfiles.first().id
            }
            d.copy(
                subscriptions = d.subscriptions.map { if (it.id == subscriptionId) updated else it },
                profiles = d.profiles.filterNot { it.subscriptionId == subscriptionId } + newProfiles,
                selectedProfileId = selection,
            )
        }
        onProviderHeaders(updated, meta, subscription.updatedAt == 0L)
        if (!moved && updated.url != subscription.url) return refreshBlocking(subscriptionId, moved = true)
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

    /** B4: every subscription, server and group gone (a subscription's reset demand). */
    fun clearAll() = mutate { StoredData() }

    fun deleteProfile(profileId: String) = deleteProfiles(setOf(profileId))

    fun deleteProfiles(ids: Set<String>) = mutate { d ->
        val profiles = d.profiles.filterNot { it.id in ids }
        d.copy(
            profiles = profiles,
            selectedProfileId = d.selectedProfileId.takeIf { it !in ids } ?: profiles.firstOrNull()?.id,
        )
    }

    /** A new, empty config group. */
    fun createGroup(name: String): ConfigGroup {
        val group = ConfigGroup(UUID.randomUUID().toString(), name.trim())
        mutate { it.copy(groups = it.groups + group) }
        return group
    }

    fun renameGroup(groupId: String, name: String) = mutate { d ->
        d.copy(groups = d.groups.map { if (it.id == groupId) it.copy(name = name.trim()) else it })
    }

    /** Deletes a config group with its servers. */
    fun deleteGroup(groupId: String) = mutate { d ->
        val profiles = d.profiles.filterNot { it.subscriptionId == null && it.groupId == groupId }
        d.copy(
            groups = d.groups.filterNot { it.id == groupId },
            profiles = profiles,
            selectedProfileId = d.selectedProfileId.takeIf { id -> profiles.any { it.id == id } } ?: profiles.firstOrNull()?.id,
        )
    }

    /** Moves a hand-added server into a config group (null: back to "My servers"). */
    fun moveToGroup(profileId: String, groupId: String?) = mutate { d ->
        val target = groupId?.takeIf { id -> d.groups.any { it.id == id } }
        d.copy(profiles = d.profiles.map { if (it.id == profileId && it.subscriptionId == null) it.copy(groupId = target) else it })
    }

    /**
     * Imports pasted text: a subscription URL, share links or Xray JSON.
     * Returns the number of servers added.
     */
    suspend fun import(text: String): Int = withContext(Dispatchers.Default) {
        val trimmed = SubscriptionLinks.decoded(text.trim())
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            val subscription = addSubscription(trimmed.lines().first().trim())
            return@withContext _data.value.profiles.count { it.subscriptionId == subscription.id }
        }
        val servers = SubscriptionParser.parse(trimmed)
        require(servers.isNotEmpty()) { "Не найдено поддерживаемых конфигураций" }
        val existing = if (defaults().rejectDuplicates) {
            _data.value.profiles.asSequence().filter { it.subscriptionId == null }
                .map { it.outbound to it.xrayJson }.toHashSet()
        } else null
        val profiles = servers.mapNotNull { server ->
            val profile = server.toProfile(subscriptionId = null)
            profile.takeUnless { existing?.contains(it.outbound to it.xrayJson) == true }
        }
        require(profiles.isNotEmpty()) { "Эти серверы уже добавлены" }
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

    private fun mutate(change: (StoredData) -> StoredData) {
        synchronized(this) {
            val old = _data.value
            val next = change(old)
            if (next == old) return
            val onlySelection = selection != null && old.profiles === next.profiles &&
                old.groups === next.groups && old.subscriptions === next.subscriptions
            if (old.selectedProfileId != next.selectedProfileId) {
                selection?.edit { putString("selectedProfileId", next.selectedProfileId.orEmpty()) }
            }
            if (!onlySelection) revision++
            _data.value = next
            if (onlySelection) return
        }
        dispatchWrite(::saveLatest)
    }

    // Never hold the state lock during serialization or disk IO. Queued and synchronous
    // writers share one lock and always take the newest snapshot, even if reordered.
    private fun saveLatest() = synchronized(diskLock) {
        val (version, snapshot) = synchronized(this) { revision to _data.value }
        if (version > savedRevision) {
            save(snapshot)
            savedRevision = version
        }
    }

    private val backup get() = File(file.parentFile, file.name + ".bak")

    private fun readSnapshot(source: File): StoredData? = try {
        source.inputStream().buffered().use { json.decodeFromStream<StoredData>(it) }
    } catch (_: java.io.IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun load(): StoredData {
        val stored = readSnapshot(file) ?: readSnapshot(backup) ?: return StoredData()
        val id = selection?.getString("selectedProfileId", null)
        return if (!id.isNullOrEmpty() && stored.profiles.any { it.id == id }) {
            stored.copy(selectedProfileId = id)
        } else stored
    }

    private fun save(data: StoredData) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().buffered().use { json.encodeToStream(StoredData.serializer(), data, it) }
        replaceFile(tmp, file)
        // Mirror the current snapshot so recovery cannot undo a deletion. Selection-only
        // changes skip this path. A full disk must not turn a successful save into a failure.
        try {
            file.copyTo(tmp, overwrite = true)
            replaceFile(tmp, backup)
        } catch (_: java.io.IOException) {
            tmp.delete()
            backup.delete()
        }
    }

    private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':')
}

package com.limcore.vpn.data

import com.limcore.vpn.parser.ImportedServer
import com.limcore.vpn.parser.SubscriptionMeta
import com.limcore.vpn.parser.SubscriptionParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    private val refreshing = ConcurrentHashMap<Pair<String, String>, CompletableDeferred<Subscription>>()
    private var revision = 0L
    private var savedRevision = 0L

    /** The device as it really is (Settings → About shows it next to the user's values). */
    val realDevice: DeviceIdentity get() = fetcher.device

    val selectedProfile: Profile?
        get() = _data.value.let { d -> d.profiles.firstOrNull { it.id == d.selectedProfileId } }

    fun select(profileId: String) = mutate { current ->
        if (current.profiles.any { it.id == profileId }) current.copy(selectedProfileId = profileId) else current
    }

    /**
     * Adds a subscription and downloads it. [options] carries what the user chose in the
     * add sheet (name, hide settings, insecure TLS…); its id and URL are replaced.
     */
    suspend fun addSubscription(given: String, options: Subscription? = null): Subscription {
        val url = SubscriptionLinks.decoded(given.trim())
        val host = SubscriptionLinks.host(url) ?: throw ProfileException(ProfileProblem.INVALID_URL)
        val subscription = (options ?: Subscription(id = "", url = url, name = ""))
            .copy(id = UUID.randomUUID().toString(), url = url, name = host)
        val unique = defaults().rejectDuplicates
        var id = subscription.id
        // Claim the URL in the same mutation that checks for a concurrent paste.
        mutate { data ->
            val existing = if (unique) data.subscriptions.firstOrNull { it.url == url } else null
            if (existing == null) data.copy(subscriptions = data.subscriptions + subscription)
            else {
                id = existing.id
                data
            }
        }
        return try {
            refresh(id)
        } catch (e: Exception) {
            // Do not roll back a later edit or a completed first download (including a move).
            if (id == subscription.id) mutate { data ->
                if (subscription in data.subscriptions && data.profiles.none { it.subscriptionId == id }) {
                    data.copy(subscriptions = data.subscriptions - subscription)
                } else data
            }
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
            ?: throw ProfileException(ProfileProblem.ONE_CONFIG_REQUIRED)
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
        // A foreground refresh and the periodic worker can request the same download.
        val subscription = _data.value.subscriptions.firstOrNull { it.id == subscriptionId }
            ?: throw CancellationException("Subscription removed")
        val key = subscription.id to subscription.url
        val result = CompletableDeferred<Subscription>()
        refreshing.putIfAbsent(key, result)?.let { return@withContext it.await() }
        try {
            refreshBlocking(subscription).also { result.complete(it) }
        } catch (e: Throwable) {
            result.completeExceptionally(e)
            throw e
        } finally {
            refreshing.remove(key, result)
        }
    }

    /**
     * [moved]: the second download after the answer moved the subscription (new-url / new-domain):
     * it comes from the new address at once, so that answer's servers and settings apply now rather
     * than at the next update (Happ 4.8.3, part D).
     */
    private fun refreshBlocking(subscription: Subscription, moved: Boolean = false): Subscription {
        val subscriptionId = subscription.id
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
        val body = SubscriptionParser.parseBody(fetched.body)
        val servers = body.servers
        if (servers.isEmpty()) throw ProfileException(ProfileProblem.EMPTY_SUBSCRIPTION)
        // "#name: value" lines of the body count as headers; real headers of the same name win.
        val headers = body.parameters + fetched.headers.mapKeys { it.key.lowercase() }
        val meta = SubscriptionParser.parseMeta(headers).copy(routingLinks = body.routingLinks)
        // Match Qt: collapse identical provider rows, preserving aliases and namesakes.
        val incoming = servers.map { it.toProfile(subscriptionId, id = "") }.distinct()
        lateinit var updated: Subscription
        mutate { d ->
            // The user may change subscription settings while the download is in flight.
            val current = d.subscriptions.firstOrNull { it.id == subscriptionId && it.url == subscription.url }
                ?: throw CancellationException("Subscription changed during refresh")
            updated = ProviderHeaders.apply(current, meta).copy(
                autoSwitch = when (headers["auto-switch"]?.trim()) {
                    "1" -> true
                    "0" -> false
                    else -> null
                },
            )
            val oldProfiles = d.profiles.filter { it.subscriptionId == subscriptionId }
            val newProfiles = assignProfileIds(oldProfiles, incoming)
            val selectedName = oldProfiles.firstOrNull { it.id == d.selectedProfileId }?.name
            val selection = when {
                // A selection left pointing at a server that's gone (restored backup data) counts as none.
                selectedName == null -> d.selectedProfileId?.takeIf { id -> d.profiles.any { it.id == id } }
                    ?: newProfiles.firstOrNull()?.id
                // Keep the selected endpoint among equal names, then fall back to a namesake.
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
        if (!moved && updated.url != subscription.url) return refreshBlocking(updated, moved = true)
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
            if ('\n' in trimmed || '\r' in trimmed) throw ProfileException(ProfileProblem.MULTIPLE_URLS)
            val subscription = addSubscription(trimmed)
            return@withContext _data.value.profiles.count { it.subscriptionId == subscription.id }
        }
        val servers = SubscriptionParser.parse(trimmed)
        if (servers.isEmpty()) throw ProfileException(ProfileProblem.NO_CONFIGS)
        val candidates = servers.map { it.toProfile(subscriptionId = null) }
        val rejectDuplicates = defaults().rejectDuplicates
        var count = 0
        mutate { d ->
            // Compare with the current snapshot and earlier rows of this same paste.
            val seen = if (rejectDuplicates) d.profiles.asSequence().filter { it.subscriptionId == null }
                .map { it.outbound to it.xrayJson }.toHashSet() else null
            val added = if (seen == null) candidates else candidates.filter { seen.add(it.outbound to it.xrayJson) }
            if (added.isEmpty()) throw ProfileException(ProfileProblem.DUPLICATE)
            count = added.size
            d.copy(profiles = d.profiles + added, selectedProfileId = added.first().id)
        }
        count
    }

    private fun ImportedServer.toProfile(subscriptionId: String?, id: String = UUID.randomUUID().toString()): Profile {
        return when (this) {
            is ImportedServer.Link -> Profile(id, name, subscriptionId, outbound = parsed.outbound)
            is ImportedServer.XrayJson -> Profile(
                id, name, subscriptionId, xrayJson = json, address = address, port = port,
                description = description, transport = transport,
            )
        }
    }

    /**
     * Match equal names by endpoint before falling back to provider order. Reserve exact
     * matches first, so an inserted namesake cannot steal a later row's selection.
     */
    private fun assignProfileIds(old: List<Profile>, incoming: List<Profile>): List<Profile> {
        if (old.isEmpty()) return incoming.map { it.copy(id = UUID.randomUUID().toString()) }
        val byName = old.groupBy({ it.name }, { it.id }).mapValues { ArrayDeque(it.value) }
        val seen = hashSetOf<String>()
        val repeated = byName.filterValues { it.size > 1 }.keys.toMutableSet()
        incoming.forEach { if (!seen.add(it.name)) repeated.add(it.name) }
        fun Profile.key() = Triple(name, outbound, xrayJson)
        val matching = old.filter { it.name in repeated }.groupBy({ it.key() }, { it.id }).mapValues { ArrayDeque(it.value) }
        val reserved = hashSetOf<String>()
        val ids = arrayOfNulls<String>(incoming.size)
        if (matching.isNotEmpty()) incoming.forEachIndexed { index, profile ->
            if (profile.name in repeated) matching[profile.key()]?.removeFirstOrNull()?.let { id ->
                reserved.add(id)
                ids[index] = id
            }
        }
        return incoming.mapIndexed { index, profile ->
            val candidates = byName[profile.name]
            while (candidates != null && candidates.isNotEmpty() && candidates.first() in reserved) candidates.removeFirst()
            profile.copy(id = ids[index] ?: candidates?.removeFirstOrNull() ?: UUID.randomUUID().toString())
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
}

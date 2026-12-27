package com.limcore.vpn.data

import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Routing profiles per owner (docs/happ-spec/routing.md), as the Windows/Linux app's
 * RoutingManager: routing.json, the owners' switches, imports from links, the clipboard and
 * providers, and each profile's own geo files, downloaded by [downloader] into the profile's
 * folder ([geoDir]) and checked by parsing them. Changes apply on the next connect.
 */
class RoutingManager(
    private val file: File,
    private val repository: ProfileRepository,
    private val scope: CoroutineScope,
    /** The folder with a profile's geoip.dat/geosite.dat. */
    private val geoFolder: (folderId: String) -> File,
) {
    enum class Source { USER, PROVIDER }

    /** What an import or copy came to. */
    data class Outcome(
        val error: RoutingError? = null,
        val ownerId: String = "",
        val name: String = "",
        val added: Boolean = false,
        val updated: Boolean = false,
        /** A user import of a name the owner has: replace it? (5.2) */
        val needsConfirm: Boolean = false,
    )

    /** Things to tell the user. */
    sealed interface Event {
        /** «Не удалось загрузить geo файлы для профиля: %1». */
        data class GeoFailed(val profileName: String, val reason: String) : Event
    }

    /**
     * Downloads [profile]'s two geo files into [dir] (a file whose URL is empty is copied from the
     * bundled data), reporting 0…100; throws on failure. Set by the platform.
     */
    var downloader: suspend (profile: RoutingProfile, dir: File, progress: (Int) -> Unit) -> Unit = { _, _, _ ->
        error("no geo downloader")
    }

    /** Log lines (the platform's app log). */
    var log: (String) -> Unit = {}

    private val lock = Any()
    private val _store = MutableStateFlow(RoutingStore())
    val store: StateFlow<RoutingStore> = _store.asStateFlow()

    private val _downloads = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Running geo downloads: profile id → progress 0…100. */
    val downloads: StateFlow<Map<String, Int>> = _downloads.asStateFlow()

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    private class GeoTransfer(var provider: Boolean) {
        val done = CompletableDeferred<Boolean>()
        @Volatile var job: Job? = null
    }
    private val transfers = mutableMapOf<String, GeoTransfer>()

    /** Reads routing.json, or (once) moves the older global profiles of [legacy] into it. */
    fun load(legacy: RoutingState) {
        val stored = file.takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }?.let(RoutingStore::decode)
        if (stored != null) {
            _store.value = stored
            return
        }
        val copies = mutableMapOf<String, String>()
        val migrated = RoutingStore.migrate(legacy, repository.data.value, ::newId, copies)
        // Copies get folders of their own: the files the original has are copied.
        copies.forEach { (copy, original) ->
            val to = geoDir(copy).apply { mkdirs() }
            listOf(GEOIP, GEOSITE).forEach { name ->
                File(geoDir(original), name).takeIf { it.isFile }?.let { runCatching { it.copyTo(File(to, name), overwrite = true) } }
            }
        }
        if (legacy.profiles.isNotEmpty()) log("routing: ${legacy.profiles.size} profiles moved to ${migrated.owners.size} owners")
        _store.value = migrated
        save(migrated)
    }

    private fun save(store: RoutingStore): Boolean =
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(RoutingStore.encode(store))
            replaceFile(tmp, file)
        }.onFailure { log("routing.json: $it") }.isSuccess

    /** Applies [change] to the store and saves it; returns the new store. */
    private fun mutate(change: (RoutingStore) -> RoutingStore): RoutingStore = synchronized(lock) {
        val next = change(_store.value)
        if (next != _store.value) {
            _store.value = next
            save(next)
        }
        next
    }

    private fun RoutingStore.updateEntry(profileId: String, change: (RoutingEntry) -> RoutingEntry) = copy(
        owners = owners.map { o ->
            if (o.profiles.none { it.profile.id == profileId }) o
            else o.copy(profiles = o.profiles.map { if (it.profile.id == profileId) change(it) else it })
        },
    )

    private fun RoutingStore.updateEntry(ownerId: String, name: String, change: (RoutingEntry) -> RoutingEntry) =
        update(ownerId) { o -> o.copy(profiles = o.profiles.map { if (it.profile.name == name) change(it) else it }) }

    /** Once the core can run: profiles whose geo files are missing download them. */
    fun checkGeoFiles() {
        store.value.owners.flatMap { it.profiles }.forEach { e ->
            if (e.profile.id !in downloads.value && (e.notAvailable || e.pending != null || !filesComplete(e.profile.id))) startDownload(e.profile.id, false)
        }
    }

    // ---- Owners ----

    /** A subscription of full Xray JSON configs: its one profile is the provider's, restricted. */
    fun isJsonOwner(ownerId: String): Boolean {
        if (ownerId == RoutingStore.SERVER_LIST) return false
        val servers = repository.data.value.profiles.filter { it.subscriptionId == ownerId }
        return servers.isNotEmpty() && servers.all { it.xrayJson != null }
    }

    /** Owners a profile can be added to: the server list, then the subscriptions that aren't JSON. */
    fun ownerChoices(): List<String> =
        listOf(RoutingStore.SERVER_LIST) + repository.data.value.subscriptions.map { it.id }.filterNot(::isJsonOwner)

    /** Owners with profiles, the server list first, then subscriptions in their order. */
    fun ownersWithProfiles(store: RoutingStore = this.store.value): List<String> =
        (listOf(RoutingStore.SERVER_LIST) + repository.data.value.subscriptions.map { it.id })
            .filter { store.owner(it)?.profiles?.isNotEmpty() == true }

    fun entry(ownerId: String, name: String): RoutingEntry? = store.value.owner(ownerId)?.find(name)

    /** A new default profile (2.7). */
    fun create(ownerId: String, name: String): RoutingError? {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > RoutingProfile.MAX_NAME_LENGTH) return RoutingError.INVALID_NAME
        if (store.value.owner(ownerId)?.find(trimmed) != null) return RoutingError.NAME_TAKEN
        val profile = RoutingProfile.create(trimmed)
        mutate { s ->
            s.update(ownerId) { o ->
                val first = o.profiles.isEmpty()
                // The first profile of an owner is its selected one, and routing turns on.
                o.copy(
                    profiles = o.profiles + RoutingEntry(profile, notAvailable = true),
                    selected = if (first) trimmed else o.selected,
                    enabled = o.enabled || first,
                )
            }
        }
        startDownload(profile.id, false)
        return null
    }

    fun remove(ownerId: String, name: String) {
        val id = entry(ownerId, name)?.profile?.id ?: return
        mutate { s ->
            s.update(ownerId) { o ->
                val rest = o.profiles.filterNot { it.profile.name == name }
                o.copy(
                    profiles = rest,
                    selected = if (o.selected == name) rest.firstOrNull()?.profile?.name.orEmpty() else o.selected,
                    enabled = o.enabled && rest.isNotEmpty(),
                )
            }
        }
        removeFiles(id)
    }

    fun removeOwner(ownerId: String) {
        val owner = store.value.owner(ownerId) ?: return
        mutate { s -> s.copy(owners = s.owners.filterNot { it.id == ownerId }) }
        owner.profiles.forEach { removeFiles(it.profile.id) }
    }

    /** B4: every routing profile and its geo files gone. */
    fun clearAll() = store.value.owners.forEach { removeOwner(it.id) }

    /** Removes owners whose subscription is gone, with their profiles' folders. */
    fun prune() {
        val subscriptions = repository.data.value.subscriptions.map { it.id }.toSet()
        store.value.owners.filter { it.id != RoutingStore.SERVER_LIST && it.id !in subscriptions }.forEach { removeOwner(it.id) }
    }

    fun select(ownerId: String, name: String) {
        if (entry(ownerId, name) == null) return
        mutate { s -> s.update(ownerId) { it.copy(selected = name) } }
    }

    /** False when routing can't be switched: the owner has no profile (or is a JSON subscription). */
    fun setEnabled(ownerId: String, enabled: Boolean): Boolean {
        if (isJsonOwner(ownerId)) return false
        val owner = store.value.owner(ownerId)
        if (enabled && owner?.profiles.isNullOrEmpty()) return false
        mutate { s ->
            s.update(ownerId) { o ->
                o.copy(
                    enabled = enabled,
                    // The user's switch overrides what the provider said.
                    providerDisabled = if (enabled) false else o.providerDisabled,
                    selected = if (enabled && o.find(o.selected) == null) o.profiles.first().profile.name else o.selected,
                )
            }
        }
        return true
    }

    fun setIgnore(ownerId: String, ignore: Boolean) {
        mutate { s -> s.update(ownerId) { it.copy(ignoreProfile = ignore) } }
    }

    /** Saves an edited profile (the editor's fields; geo URLs are checked). */
    fun update(ownerId: String, name: String, change: (RoutingProfile) -> RoutingProfile): RoutingError? {
        val e = entry(ownerId, name) ?: return null
        val next = change(e.profile).copy(id = e.profile.id, name = e.profile.name)
        if (next.geoipUrl != e.profile.geoipUrl || next.geositeUrl != e.profile.geositeUrl) {
            // Restricted (JSON subscription) profiles keep the provider's files.
            if (isJsonOwner(ownerId)) return null
            geoAddressError(next)?.let { return it }
        }
        mutate { s ->
            s.updateEntry(ownerId, name) {
                it.copy(profile = next, pending = if (next.sameSources(it.profile)) it.pending else null)
            }
        }
        return null
    }

    /** An outbound's rules as the list editor shows them: the sites, then the IPs, one per line. */
    fun rulesText(ownerId: String, name: String, outbound: String): String {
        val p = entry(ownerId, name)?.profile ?: return ""
        return (p.sites(outbound) + p.ips(outbound)).joinToString("\n")
    }

    fun setRulesText(ownerId: String, name: String, outbound: String, text: String) {
        val (sites, ips) = RoutingProfile.classify(text)
        mutate { s -> s.updateEntry(ownerId, name) { it.copy(profile = it.profile.withRules(outbound, sites, ips)) } }
    }

    /** The outbound's rules in the profile's default snapshot, if it has one. */
    fun defaultRulesText(ownerId: String, name: String, outbound: String): String? {
        val snapshot = entry(ownerId, name)?.snapshot ?: return null
        return (snapshot.sites(outbound) + snapshot.ips(outbound)).joinToString("\n")
    }

    // ---- Import ----

    /** Imports into [ownerId]; a name the owner has needs [replace] when the user imports it. */
    fun import(payload: RoutingImport, ownerId: String, source: Source, replace: Boolean): Outcome {
        val incomingProfile = payload.profile ?: return Outcome(error = payload.error ?: RoutingError.INVALID_DATA, ownerId = ownerId)
        geoAddressError(incomingProfile)?.let { return Outcome(error = it, ownerId = ownerId) }
        val onAdd = payload.action == RoutingImport.Action.ONADD
        val existing = store.value.owner(ownerId)?.find(incomingProfile.name)
        val out = Outcome(ownerId = ownerId, name = incomingProfile.name)
        if (existing != null && source == Source.USER && !replace) return out.copy(needsConfirm = true)
        fun RoutingOwner.selectedOnAdd() = if (onAdd) copy(selected = incomingProfile.name, enabled = true, providerDisabled = false) else this
        if (existing == null) {
            val incoming = incomingProfile.copy(id = newId())
            mutate { s ->
                s.update(ownerId) { o ->
                    val next = o.copy(profiles = o.profiles + RoutingEntry(incoming, snapshot = incoming, notAvailable = true))
                    if (o.profiles.isEmpty() && !onAdd) next.copy(selected = incoming.name, enabled = true) else next.selectedOnAdd()
                }
            }
            startDownload(incoming.id, source == Source.PROVIDER)
            return out.copy(added = true)
        }
        // An update of the profile with this name (5.3).
        val incoming = incomingProfile.copy(id = existing.profile.id)
        val complete = filesComplete(incoming.id) && !existing.geoError && !existing.notAvailable
        // Providers send the same profile with every update: an unchanged one changes nothing.
        if (source == Source.PROVIDER && complete && existing.profile.sameContent(incoming) &&
            (!payload.hasLastUpdated || incoming.lastUpdated <= existing.profile.lastUpdated)
        ) {
            // The provider may revert to the active revision while a replacement is downloading.
            if (onAdd || existing.pending != null) mutate { s ->
                s.updateEntry(incoming.id) { it.copy(pending = null) }.update(ownerId) { it.selectedOnAdd() }
            }
            return out
        }
        val urlChanged = !incoming.sameSources(existing.profile)
        val filesTime = minOf(existing.geoip.time, existing.geosite.time)
        var newer = payload.hasLastUpdated && incoming.lastUpdated > filesTime
        // A provider's LastUpdated may move every hour: its files are refreshed at most once a week.
        if (source == Source.PROVIDER && newer && now() - existing.providerGeoAt < WEEK) newer = false
        if (urlChanged || newer || !complete) {
            // The old rules and files keep working until the new files are in.
            mutate { s -> s.updateEntry(incoming.id) { it.copy(pending = incoming) }.update(ownerId) { it.selectedOnAdd() } }
            startDownload(incoming.id, source == Source.PROVIDER)
        } else {
            mutate { s ->
                s.updateEntry(incoming.id) { it.copy(profile = incoming, snapshot = incoming, pending = null) }.update(ownerId) { it.selectedOnAdd() }
            }
        }
        return out.copy(updated = true)
    }

    /** Copies a profile into another owner under the same name (its geo files are downloaded again). */
    fun copy(fromOwner: String, fromName: String, toOwner: String, replace: Boolean): Outcome =
        import(RoutingImport(profile = entry(fromOwner, fromName)?.profile, hasLastUpdated = true), toOwner, Source.USER, replace)

    /** routing/off: from a provider it sets providerRoutingDisabled, from the user it turns routing off. */
    fun routingOff(ownerId: String, source: Source) {
        mutate { s -> s.update(ownerId) { if (source == Source.PROVIDER) it.copy(providerDisabled = true) else it.copy(enabled = false) } }
    }

    /** A subscription's routing header, routing lines of its body and routing-enable (skipped with ignoreProfile). */
    fun applyProvider(subscriptionId: String, links: List<String>, routingEnabled: Boolean?) {
        // «Игнорировать импорт роутинга»: nothing the provider sends about routing counts.
        if (store.value.owner(subscriptionId)?.ignoreProfile == true) return
        if (routingEnabled != null) mutate { s -> s.update(subscriptionId) { it.copy(providerDisabled = !routingEnabled) } }
        for (link in links) {
            val payload = RoutingImport.parse(link)
            if (payload.action == RoutingImport.Action.OFF) {
                routingOff(subscriptionId, Source.PROVIDER)
                continue
            }
            if (payload.profile == null) {
                log("invalid routing profile: ${payload.error}")
                continue
            }
            val out = import(payload, subscriptionId, Source.PROVIDER, true)
            if (out.added || out.updated) log(if (out.added) "routing profile added" else "routing profile updated")
        }
    }

    // ---- Geo files ----

    // A single atomic routing.json write switches the rules and both validated files together.
    // The currently selected folder stays readable during downloads, including interrupted ones.
    private fun folder(id: String, alternate: Boolean) = geoFolder(if (alternate) "$id-alt" else id)

    fun geoDir(profileId: String): File =
        folder(profileId, store.value.byId(profileId)?.second?.geoAlternate == true)

    private fun RoutingProfile.sameSources(other: RoutingProfile) =
        geoipUrl == other.geoipUrl && geositeUrl == other.geositeUrl

    private fun removeFiles(id: String) {
        val transfer = synchronized(lock) { detach(id) }
        transfer?.done?.complete(false)
        transfer?.job?.cancel()
        folder(id, false).deleteRecursively()
        folder(id, true).deleteRecursively()
    }

    /** Both files of the profile are in its folder. */
    fun filesComplete(profileId: String): Boolean {
        val dir = geoDir(profileId)
        return listOf(GEOIP, GEOSITE).all { File(dir, it).length() > 0 }
    }

    fun download(ownerId: String, name: String) {
        entry(ownerId, name)?.let { startDownload(it.profile.id, false) }
    }

    /** A connection can use the current pair while a replacement is being prepared. */
    suspend fun ensureFiles(profileId: String): Boolean = startDownload(profileId, false, onlyMissing = true).await()

    private fun detach(id: String): GeoTransfer? {
        val transfer = transfers.remove(id) ?: return null
        _downloads.value = _downloads.value - id
        return transfer
    }

    private fun startDownload(id: String, provider: Boolean, onlyMissing: Boolean = false): CompletableDeferred<Boolean> {
        val transfer = synchronized(lock) {
            if (store.value.byId(id) == null) return CompletableDeferred(false)
            if (onlyMissing && filesComplete(id)) return CompletableDeferred(true)
            transfers[id]?.let {
                if (provider) it.provider = true
                return it.done
            }
            GeoTransfer(provider).also {
                transfers[id] = it
                _downloads.value = _downloads.value + (id to 0)
            }
        }
        val job = scope.launch { runDownload(id, transfer) }
        transfer.job = job
        if (transfer.done.isCompleted && job.isActive) job.cancel()
        // Also runs when the scope was already cancelled before launch.
        job.invokeOnCompletion {
            synchronized(lock) { if (transfers[id] === transfer) detach(id) }
            transfer.done.complete(false)
        }
        return transfer.done
    }

    private suspend fun runDownload(id: String, transfer: GeoTransfer) {
        while (true) {
            currentCoroutineContext().ensureActive()
            val entry = store.value.byId(id)?.second ?: return
            val requested = entry.pending ?: entry.profile
            val dir = folder(id, !entry.geoAlternate)
            try {
                val error = try {
                    dir.mkdirs()
                    downloader(requested, dir) { progress ->
                        synchronized(lock) {
                            if (transfers[id] === transfer) _downloads.value = _downloads.value + (id to progress.coerceIn(0, 100))
                        }
                    }
                    for (name in listOf(GEOIP, GEOSITE)) {
                        val file = File(dir, name)
                        try {
                            GeoData.readFile(file)
                        } catch (e: Exception) {
                            throw java.io.IOException("$name: ${e.message}", e)
                        }
                    }
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.message ?: e.toString()
                }
                currentCoroutineContext().ensureActive()
                val finished = synchronized(lock) {
                    if (transfers[id] !== transfer) return
                    val current = store.value.byId(id)?.second ?: return
                    val latest = current.pending ?: current.profile
                    when {
                        !requested.sameSources(latest) || requested.lastUpdated != latest.lastUpdated -> {
                            // A later import superseded this attempt. Ignore its files and its errors.
                            if (current.pending != null) {
                                _downloads.value = _downloads.value + (id to 0)
                                null
                            } else filesComplete(id)
                        }
                        else -> publish(id, current, dir, transfer.provider, error)
                    }.also { if (it != null) detach(id) }
                }
                if (finished != null) {
                    transfer.done.complete(finished)
                    return
                }
            } finally {
                // A downloader may have finished writing after the owner was removed.
                if (store.value.byId(id) == null) dir.deleteRecursively()
            }
        }
    }

    /** Called under lock. Never expose a new file pair if the metadata cannot be committed. */
    private fun publish(id: String, entry: RoutingEntry, dir: File, provider: Boolean, error: String?): Boolean {
        if (error == null) {
            val time = now()
            val next = store.value.updateEntry(id) { e ->
                e.copy(
                    profile = e.pending ?: e.profile,
                    snapshot = e.pending ?: e.snapshot,
                    pending = null,
                    geoip = GeoFileState(time, File(dir, GEOIP).length()),
                    geosite = GeoFileState(time, File(dir, GEOSITE).length()),
                    geoError = false,
                    notAvailable = false,
                    providerGeoAt = if (provider) time else e.providerGeoAt,
                    geoAlternate = !e.geoAlternate,
                )
            }
            if (save(next)) {
                _store.value = next
                log("geo files downloaded")
                return true
            }
        }
        mutate { s -> s.updateEntry(id) { it.copy(geoError = true) } }
        log("geo file update failed")
        _events.tryEmit(Event.GeoFailed(entry.profile.name, error ?: "routing.json"))
        return false
    }

    /** An Xray start error about the geo files (3.6); [missingCode]: a geosite section a rule names isn't there. */
    data class GeoError(val message: String, val missingCode: String?)

    companion object {
        const val GEOIP = "geoip.dat"
        const val GEOSITE = "geosite.dat"
        private const val WEEK = 7 * 24 * 3600L

        private fun newId() = UUID.randomUUID().toString()

        private fun now() = System.currentTimeMillis() / 1000

        private fun geoAddressError(p: RoutingProfile) = when {
            p.geoipUrl.isNotBlank() && !SubscriptionLinks.validAddress(p.geoipUrl.trim()) -> RoutingError.INVALID_GEOIP_URL
            p.geositeUrl.isNotBlank() && !SubscriptionLinks.validAddress(p.geositeUrl.trim()) -> RoutingError.INVALID_GEOSITE_URL
            else -> null
        }

        /** The tag picker: adds [tag] as a line of [text], or takes it out wherever it is (2.5). */
        fun toggleTag(text: String, tag: String): String {
            val wanted = tag.trim().lowercase()
            var removed = false
            val lines = text.split('\n').mapNotNull { line ->
                val kept = line.split(',').mapNotNull { piece ->
                    when {
                        piece.trim().lowercase() == wanted -> {
                            removed = true
                            null
                        }
                        piece.isBlank() -> null
                        else -> piece.trim()
                    }
                }
                kept.takeIf { it.isNotEmpty() }?.joinToString(", ")
            }
            return (if (removed) lines else lines + tag.trim()).joinToString("\n")
        }

        private val NOT_FOUND = Regex("([A-Za-z0-9_.!@-]+) not found in geo", RegexOption.IGNORE_CASE)
        private val CHECK_CODE = Regex("failed to check code[: ]+['\"]?([A-Za-z0-9_.!@-]+)", RegexOption.IGNORE_CASE)
        private val LIST_NOT_FOUND = Regex("list not found in [^:]*:\\s*['\"]?([A-Za-z0-9_.!@-]+)", RegexOption.IGNORE_CASE)

        /**
         * Xray errors mentioning the geo files (failed to load / open / empty / unmarshal geoip.dat|geosite.dat,
         * "not found in geo…", "cannot parse invalid wire-format data", "failed to check code X"); null for others.
         */
        fun geoError(error: String): GeoError? {
            val lower = error.lowercase()
            val files = "geoip.dat" in lower || "geosite.dat" in lower
            val fileError = files && listOf("failed to load", "failed to open", "empty", "unmarshal", "failed to check code", "not found")
                .any { it in lower }
            if (!fileError && "not found in geo" !in lower && "cannot parse invalid wire-format data" !in lower) return null
            val code = listOf(NOT_FOUND, CHECK_CODE, LIST_NOT_FOUND).firstNotNullOfOrNull { it.find(error)?.groupValues?.get(1) }
            return GeoError(error, code?.takeIf { "geoip" !in lower })
        }

        /** Whether [text] (the list editor's) holds [tag] (compared lower-cased, prefix included). */
        fun hasTag(text: String, tag: String): Boolean {
            val wanted = tag.trim().lowercase()
            return text.split('\n', ',').any { it.trim().lowercase() == wanted }
        }
    }
}

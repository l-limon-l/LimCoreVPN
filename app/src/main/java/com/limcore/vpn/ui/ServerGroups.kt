package com.limcore.vpn.ui

import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.StoredData
import com.limcore.vpn.data.sortedFor

/** Hand-added profiles in deleted groups fall back to "My servers" everywhere. */
private fun Profile.groupKey(configIds: Set<String>): String =
    subscriptionId ?: groupId?.takeIf(configIds::contains) ?: HomeViewModel.MANUAL_GROUP

internal fun StoredData.groupProfiles(id: String): List<Profile> {
    val configIds = groups.mapTo(hashSetOf()) { it.id }
    return profiles.filter { it.groupKey(configIds) == id }
}

/** A stop while subscriptions were downloading overrides the delayed ping-on-open request. */
internal fun StoredData.pingsOnOpen(all: Boolean, cancelled: Set<String>): List<Profile> {
    val requested = subscriptions.filter { it.pingOnOpen }.mapTo(hashSetOf()) { it.id }
    if (!all && requested.isEmpty()) return emptyList()
    val configIds = groups.mapTo(hashSetOf()) { it.id }
    return profiles.filter {
        (all || it.subscriptionId in requested) && it.groupKey(configIds) !in cancelled
    }
}

internal fun StoredData.autoConnectGroup(): String? {
    subscriptions.firstOrNull { it.autoConnect }?.let { return it.id }
    val selected = profiles.firstOrNull { it.id == selectedProfileId }
    val fallback = subscriptions.firstOrNull()?.id
    if (selected == null && fallback != null) return fallback
    return (selected ?: profiles.firstOrNull())?.groupKey(groups.mapTo(hashSetOf()) { it.id })
}

internal fun StoredData.serverGroups(subscriptionSort: ServerSort): List<ServerGroup> {
    val bySubscription = profiles.groupBy { it.subscriptionId }
    val groupIds = groups.map { it.id }.toSet()
    val manual = bySubscription[null].orEmpty().groupBy { it.groupKey(groupIds) }
    return buildList {
        subscriptions.sortedByDescending { it.pinned }.forEach { sub ->
            val profiles = bySubscription[sub.id].orEmpty()
            val sort = sub.sort ?: subscriptionSort
            add(ServerGroup(sub.id, sub, if (sort == ServerSort.NAME) profiles.sortedFor(sort, emptyMap()) else profiles))
        }
        groups.forEach { group ->
            add(ServerGroup(group.id, null, manual[group.id].orEmpty(), configGroup = group))
        }
        manual[HomeViewModel.MANUAL_GROUP]?.let { add(ServerGroup(HomeViewModel.MANUAL_GROUP, null, it)) }
    }
}

internal fun List<ServerGroup>.sortedByLatency(
    subscriptionSort: ServerSort, pings: Map<String, Long?>,
): List<ServerGroup> = map { group ->
    val sub = group.subscription
    if (sub != null && (sub.sort ?: subscriptionSort) == ServerSort.PING) {
        group.copy(profiles = group.profiles.sortedFor(ServerSort.PING, pings))
    } else group
}

/** The phone ring yields height to the server list in short windows and at large text sizes. */
internal fun phonePowerSize(heightDp: Float, fontScale: Float): Float =
    ((heightDp - 376f) * 0.48f / fontScale.coerceAtLeast(1f)).coerceIn(80f, 216f)

internal fun List<Profile>.matchingServerIds(term: String): Set<String> {
    val country = countryMatcher(term)
    return asSequence().filter {
        it.name.contains(term, true) || it.address.contains(term, true) ||
            it.description.contains(term, true) || country(it.name)
    }.mapTo(hashSetOf()) { it.id }
}

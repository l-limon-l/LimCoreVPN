package com.limcore.vpn.ui

import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.StoredData
import com.limcore.vpn.data.sortedFor

internal fun StoredData.serverGroups(subscriptionSort: ServerSort): List<ServerGroup> {
    val bySubscription = profiles.groupBy { it.subscriptionId }
    val groupIds = groups.map { it.id }.toSet()
    val manual = bySubscription[null].orEmpty().groupBy { it.groupId?.takeIf(groupIds::contains) }
    return buildList {
        subscriptions.sortedByDescending { it.pinned }.forEach { sub ->
            val profiles = bySubscription[sub.id].orEmpty()
            val sort = sub.sort ?: subscriptionSort
            add(ServerGroup(sub.id, sub, if (sort == ServerSort.NAME) profiles.sortedFor(sort, emptyMap()) else profiles))
        }
        groups.forEach { group ->
            add(ServerGroup(group.id, null, manual[group.id].orEmpty(), configGroup = group))
        }
        manual[null]?.let { add(ServerGroup(HomeViewModel.MANUAL_GROUP, null, it)) }
    }
}

internal fun List<ServerGroup>.sortedByLatency(
    subscriptionSort: ServerSort, pings: Map<String, Long?>,
    previous: List<ServerGroup> = this,
): List<ServerGroup> = mapIndexed { index, group ->
    val sub = group.subscription
    if (sub != null && (sub.sort ?: subscriptionSort) == ServerSort.PING) {
        // Keep the last order while any row in this group is still measuring.
        // Missing keys are untested servers, not pending requests.
        if (group.profiles.any { it.id in pings && pings[it.id] == null }) previous[index]
        else group.copy(profiles = group.profiles.sortedFor(ServerSort.PING, pings))
    } else group
}

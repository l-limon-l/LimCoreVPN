package com.limcore.vpn.data

import kotlinx.coroutines.CancellationException

internal val UpdateState.transferActive: Boolean
    get() = this is UpdateState.Downloading || this is UpdateState.Installing

/** One request at a time writes the cache. Discard both success and failure from an old channel. */
internal suspend fun latestManifest(
    channel: () -> UpdateChannel,
    fetch: suspend (UpdateChannel) -> UpdateManifest,
): UpdateManifest {
    while (true) {
        val requested = channel()
        try {
            val manifest = fetch(requested)
            if (requested == channel()) return manifest
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (requested == channel()) throw e
        }
    }
}

internal fun UpdateManifest.nextState(
    installed: Int,
    abis: List<String>,
    postponed: Int,
    manual: Boolean,
    incompatible: String,
): UpdateState {
    if (versionCode <= installed) return if (manual) UpdateState.UpToDate else UpdateState.Idle
    if (!manual && versionCode == postponed) return UpdateState.Idle
    val apk = apkFor(abis) ?: return if (manual) UpdateState.Failed(incompatible) else UpdateState.Idle
    return UpdateState.Downloading(this, apk, 0f)
}

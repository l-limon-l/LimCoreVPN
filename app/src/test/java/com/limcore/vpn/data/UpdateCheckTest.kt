package com.limcore.vpn.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class UpdateCheckTest {
    private val universal = UpdateApk("sample.apk", 123, "00")
    private val arm = UpdateApk("sample-arm.apk", 90, "11")
    private val release = UpdateManifest(2, "2", apks = mapOf("universal" to universal, "arm64-v8a" to arm))
    private fun UpdateManifest.decision(manual: Boolean, installed: Int = 1, postponed: Int = 0) =
        nextState(installed, listOf("arm64-v8a"), postponed, manual, "unsupported")

    @Test fun sameOrOlderIsQuietUntilRequested() {
        for (installed in 2..3) {
            assertEquals(UpdateState.Idle, release.decision(false, installed))
            assertEquals(UpdateState.UpToDate, release.decision(true, installed))
        }
    }

    @Test fun postponedOnlyBlocksAutomaticRequests() {
        assertEquals(UpdateState.Idle, release.decision(false, postponed = 2))
        val expected = UpdateState.Downloading(release, arm, 0f)
        assertEquals(expected, release.decision(true, postponed = 2))
        assertEquals(expected, release.decision(false, postponed = 1))
        assertSame(universal, release.apkFor(listOf("x86_64")))
    }

    @Test fun unsupportedPackageIsNotAnnouncedAsCurrent() {
        val missing = release.copy(apks = mapOf("x86" to universal))
        assertEquals(UpdateState.Idle, missing.decision(false))
        assertEquals(UpdateState.Failed("unsupported"), missing.decision(true))
    }

    @Test fun staleChannelResponsesDoNotWin() = runBlocking {
        for (failure in listOf(false, true)) {
            var channel = UpdateChannel.STABLE
            val seen = mutableListOf<UpdateChannel>()
            val beta = release.copy(versionCode = 3)
            val chosen = latestManifest({ channel }) { requested ->
                seen += requested
                if (requested == UpdateChannel.STABLE) {
                    channel = UpdateChannel.BETA
                    if (failure) throw IOException("offline")
                    release
                } else beta
            }
            assertSame(beta, chosen)
            assertEquals(listOf(UpdateChannel.STABLE, UpdateChannel.BETA), seen)
        }
    }

    @Test fun cancellationAndCurrentChannelErrorsReachCaller() = runBlocking {
        for (failure in listOf(CancellationException("exit"), IOException("offline"))) {
            var channel = UpdateChannel.STABLE
            val result = runCatching {
                latestManifest({ channel }) {
                    if (it != UpdateChannel.STABLE) error("cancelled request retried")
                    if (failure is CancellationException) channel = UpdateChannel.BETA
                    throw failure
                }
            }
            assertSame(failure, result.exceptionOrNull())
        }
    }

    @Test fun onlyAnActualTransferHoldsTheChannel() {
        assertTrue(release.decision(true).transferActive)
        assertTrue(UpdateState.Installing(release, arm).transferActive)
        assertFalse(UpdateState.Checking.transferActive)
        assertFalse(UpdateState.Failed("offline", release, arm).transferActive)
    }
}

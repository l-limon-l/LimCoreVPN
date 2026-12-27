package com.limcore.vpn.data

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileStorageTest {
    @get:Rule val folder = TemporaryFolder()
    private val store = MemoryStore()
    private val file get() = folder.root.resolve("profiles.json")
    private val fetcher = SubscriptionFetcher { DeviceIdentity.NONE }

    private fun seed(count: Int) {
        val profiles = List(count) { Profile(it.toString(), "Server $it") }
        file.writeText(Json.encodeToString(StoredData.serializer(), StoredData(profiles = profiles, selectedProfileId = "0")))
    }

    @Test fun selectionSurvivesRestartWithoutRewritingLegacyFile() {
        seed(10000)
        val before = file.readBytes()
        val repo = ProfileRepository(file, fetcher, store) { fail("unexpected full write") }
        assertEquals("0", repo.selectedProfile?.id)
        repeat(1000) { repo.select(it.toString()) }
        assertEquals("999", repo.data.value.selectedProfileId)
        assertArrayEquals(before, file.readBytes())
        assertEquals("999", ProfileRepository(file, fetcher, store).selectedProfile?.id)
    }

    @Test fun queuedWritesKeepNewestSnapshotAndSelection() {
        seed(5)
        val pending = mutableListOf<() -> Unit>()
        val repo = ProfileRepository(file, fetcher, store) { pending.add(it) }
        repo.select("3")
        repo.deleteProfiles(setOf("0", "1", "3"))
        assertEquals("2", repo.selectedProfile?.id)
        assertEquals(1, pending.size)
        repo.createGroup("Test")
        repo.select("4")
        pending.reversed().forEach { it() }
        val restored = ProfileRepository(file, fetcher, store)
        assertEquals(repo.data.value, restored.data.value)
        assertEquals(listOf("2", "4"), restored.data.value.profiles.map { it.id })
        restored.clearAll()
        assertEquals(StoredData(), ProfileRepository(file, fetcher, store).data.value)
    }

    @Test fun damagedFileRecoversLatestSnapshotAndIndependentSelection() {
        seed(2000)
        val repo = ProfileRepository(file, fetcher, store)
        repo.createGroup("Группа 🌐")
        repo.select("1999")
        file.writeText("{")
        val recovered = ProfileRepository(file, fetcher, store)
        assertEquals(repo.data.value, recovered.data.value)
        recovered.clearAll()
        assertTrue(file.delete())
        assertEquals(StoredData(), ProfileRepository(file, fetcher, store).data.value)
    }

    @Test fun validPrimaryWinsAndTwoBrokenCopiesStartEmpty() {
        seed(2)
        ProfileRepository(file, fetcher).createGroup("A")
        seed(3)
        assertEquals(3, ProfileRepository(file, fetcher).data.value.profiles.size)
        file.writeText("bad")
        folder.root.resolve("profiles.json.bak").writeText("[")
        assertEquals(StoredData(), ProfileRepository(file, fetcher).data.value)
    }

    @Test fun staleSelectionDoesNotOverrideRestoredProfiles() {
        seed(4)
        ProfileRepository(file, fetcher, store).select("3")
        seed(2)
        assertEquals("0", ProfileRepository(file, fetcher, store).selectedProfile?.id)
        ProfileRepository(file, fetcher).select("1")
        assertEquals("1", ProfileRepository(file, fetcher).selectedProfile?.id)
    }

    @Test fun duplicatesInOnePasteRespectTheSettingAndTheCurrentSnapshot() = kotlinx.coroutines.runBlocking {
        val repo = ProfileRepository(file, fetcher)
        val a = "trojan://demo@one.test:443#First"
        val alias = a.substringBefore('#') + "#Alias"
        val b = "trojan://demo@two.test:443#Second"
        assertEquals(1, repo.import("$a\n$a\n$alias"))
        assertEquals(1, repo.import("$a\n$b\n$b"))
        assertEquals("Second", repo.selectedProfile?.name)
        repo.select("no-longer-present")
        assertEquals("Second", repo.selectedProfile?.name)
        repo.defaults = { SubscriptionDefaults(rejectDuplicates = false) }
        assertEquals(2, repo.import("$a\n$a"))
        assertEquals(4, ProfileRepository(file, fetcher).data.value.profiles.size)
    }

    @Test fun stableDelaySortMatchesReferenceForLargeAndPartialResults() {
        val profiles = List(10000) { Profile(it.toString(), "Server $it") }
        val random = kotlin.random.Random(472)
        val pings = profiles.take(9000).associate { it.id to when (random.nextInt(8)) {
            0 -> null
            1 -> -1L
            else -> random.nextLong(100)
        } }
        for (times in listOf(pings, pings + ("1" to 4_000_000_000L))) {
            val reference = profiles.sortedBy { times[it.id]?.takeIf { value -> value >= 0 } ?: Long.MAX_VALUE }
            assertEquals(reference, profiles.sortedFor(ServerSort.PING, times))
        }
        assertSame(profiles, profiles.sortedFor(ServerSort.PING, emptyMap()))
        assertSame(profiles, profiles.sortedFor(ServerSort.PING, mapOf("0" to 10L)))
    }
}

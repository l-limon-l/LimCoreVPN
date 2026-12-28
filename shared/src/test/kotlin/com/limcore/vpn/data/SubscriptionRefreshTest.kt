package com.limcore.vpn.data

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SubscriptionRefreshTest {
    @get:Rule val folder = TemporaryFolder()
    private val repo by lazy { ProfileRepository(folder.root.resolve("profiles.json"), SubscriptionFetcher { DeviceIdentity.NONE }) }
    private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val url get() = "http://127.0.0.1:${http.address.port}/sub"
    private val first = "trojan://demo@one.test:443#Server"
    private val second = "trojan://demo@two.test:443#Server"
    @Volatile private var body = "$first\n$second"
    @Volatile private var status = 200
    @Volatile private var missingBytes = 0
    @Volatile private var chunked = false
    @Volatile private var beforeReply: () -> Unit = {}

    @Before fun listen() {
        http.createContext("/sub") { exchange ->
            beforeReply()
            val bytes = body.toByteArray()
            if (status == 206) exchange.responseHeaders.add("Content-Range", "bytes 0-${bytes.lastIndex}/${bytes.size + 10}")
            exchange.sendResponseHeaders(status, if (chunked) 0 else bytes.size.toLong() + missingBytes)
            exchange.use { it.responseBody.write(bytes) }
        }
        http.start()
    }

    @After fun close() { http.stop(0) }

    @Test fun shortBodyDoesNotReplaceTheWorkingList() = verifyIncomplete(missing = 40)

    @Test fun unsolicitedPartialContentDoesNotReplaceTheWorkingList() = verifyIncomplete(code = 206)

    private fun verifyIncomplete(code: Int = 200, missing: Int = 0) = runBlocking {
        val sub = repo.addSubscription(url)
        repo.select(repo.data.value.profiles.last().id)
        val before = repo.data.value
        val file = folder.root.resolve("profiles.json")
        val saved = file.readText()
        status = code
        missingBytes = missing
        body = first // A parseable prefix is still an incomplete download.
        val failure = runCatching { repo.refresh(sub.id) }.exceptionOrNull()
        assertEquals(ProfileProblem.INCOMPLETE_DOWNLOAD, (failure as? ProfileException)?.problem)
        assertEquals(before, repo.data.value)
        assertEquals(saved, file.readText())
        status = 200
        missingBytes = 0
        body = first.replace("#Server", "#Север")
        chunked = true
        repo.refresh(sub.id)
        assertEquals("Север", repo.data.value.profiles.single().name)
    }

    @Test fun repeatedRowsKeepAliasesAndDifferentAddresses() = runBlocking {
        body = "$first\n$first\n$second\n" + first.replace("#Server", "#Alias")
        repo.addSubscription(url)
        assertEquals(listOf("Server", "Server", "Alias"), repo.data.value.profiles.map { it.name })
        assertEquals(3, repo.data.value.profiles.distinctBy { it.id }.size)
    }

    @Test fun pastedUrlsAreNeverSilentlyDiscarded() = runBlocking {
        val failure = runCatching { repo.import("$url\n$url?second") }.exceptionOrNull()
        assertEquals(ProfileProblem.MULTIPLE_URLS, (failure as ProfileException).problem)
        assertEquals(StoredData(), repo.data.value)
    }

    @Test fun pastedIncyLinkStoresTheInnerUrlForRefresh() = runBlocking {
        val address = "$url?sig=demo+value%2F"
        val encoded = java.net.URLEncoder.encode(address, "UTF-8")
        assertEquals(2, repo.import("incy://import/$encoded"))
        val subscription = repo.data.value.subscriptions.single()
        assertEquals(address, subscription.url)
        body = first
        repo.refresh(subscription.id)
        assertEquals(1, repo.data.value.profiles.size)
    }

    @Test fun reorderAndInsertionKeepSelectedNamesakeAndItsId() = runBlocking {
        val sub = repo.addSubscription(url)
        val old = repo.data.value.profiles
        repo.select(old[1].id)
        body = "trojan://demo@inserted.test:443#Server\n$first\n$second"
        repo.refresh(sub.id)
        assertEquals(old, repo.data.value.profiles.drop(1))
        assertEquals(old[1], repo.selectedProfile)
        body = "$second\n$first"
        repo.refresh(sub.id)
        assertEquals(old.reversed(), repo.data.value.profiles)
        assertEquals("two.test", repo.selectedProfile?.address)
        body = "trojan://changed@new.test:443#Server"
        repo.refresh(sub.id)
        assertEquals(old[1].id, repo.selectedProfile?.id)
        assertEquals("new.test", repo.selectedProfile?.address)
    }

    @Test fun onlyFailedPlaceholdersAreRolledBack() = runBlocking {
        body = "no servers"
        assertTrue(runCatching { repo.addSubscription(url) }.isFailure)
        assertEquals(StoredData(), repo.data.value)
        body = first
        repo.addSubscription(url)
        val before = repo.data.value
        body = "no servers"
        assertTrue(runCatching { repo.addSubscription(url) }.isFailure)
        assertEquals(before, repo.data.value)
    }

    @Test fun editDuringInitialDownloadWinsOverLateResponse() = runBlocking {
        val arrived = CompletableDeferred<Unit>()
        val edited = CountDownLatch(1)
        beforeReply = {
            arrived.complete(Unit)
            edited.await(5, TimeUnit.SECONDS)
        }
        val download = async { runCatching { repo.addSubscription(url) } }
        withTimeout(5_000) { arrived.await() }
        val id = repo.data.value.subscriptions.single().id
        repo.updateSubscription(id) { it.copy(url = "$url?new", customName = "Changed") }
        edited.countDown()
        assertTrue(download.await().exceptionOrNull() is CancellationException)
        assertEquals("Changed", repo.data.value.subscriptions.single().customName)
        assertTrue(repo.data.value.profiles.isEmpty())
        repo.refresh(id)
        assertEquals(2, repo.data.value.profiles.size)
    }

    @Test fun quickRepeatedAddRespectsDuplicateSetting() = runBlocking {
        val a = async(start = CoroutineStart.UNDISPATCHED) { repo.addSubscription(url) }
        val b = async(start = CoroutineStart.UNDISPATCHED) { repo.addSubscription(url) }
        assertEquals(a.await().id, b.await().id)
        assertEquals(1, repo.data.value.subscriptions.size)
        assertEquals(2, repo.data.value.profiles.size)
        repo.defaults = { SubscriptionDefaults(rejectDuplicates = false) }
        repo.addSubscription(url)
        assertEquals(2, repo.data.value.subscriptions.size)
        assertEquals(4, repo.data.value.profiles.size)
    }

    @Test fun lateDownloadAfterDeletionCannotReviveGroup() = runBlocking {
        val sub = repo.addSubscription(url)
        beforeReply = { repo.deleteSubscription(sub.id) }
        assertTrue(runCatching { repo.refresh(sub.id) }.exceptionOrNull() is CancellationException)
        assertEquals(StoredData(), repo.data.value)
    }
}

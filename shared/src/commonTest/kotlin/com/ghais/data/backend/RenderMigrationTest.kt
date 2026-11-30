package com.ghais.data.backend

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.*
import kotlin.test.*

class RenderMigrationTest {
    private var client: HttpClient? = null
    private val old = TokenBundle("alice", "a@example.com", "Alice", "old", "refresh-old")
    private val fresh = """{"userId":"alice","email":"a@example.com","name":"Alice","accessToken":"new","refreshToken":"refresh-new","expiresIn":900}"""
    @AfterTest fun cleanup() { client?.close(); BackendHttp.configureForTest(null) }
    private fun configure(handler: suspend (HttpRequestData) -> Pair<Int, String>) {
        client = HttpClient(FakeBackendEngine(handler))
        BackendHttp.configureForTest(client, old)
    }

    @Test fun startupIsReadyWhileSessionValidationWaitsOnSlowNetwork() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        configure {
            entered.complete(Unit)
            release.await()
            200 to """{"userId":"alice","email":"a@example.com","name":"Alice"}"""
        }
        val validation = launch { com.ghais.data.auth.AuthRepository.refreshSession() }
        entered.await()
        assertTrue(com.ghais.data.auth.AuthRepository.authChecked.value)
        assertEquals("alice", com.ghais.data.auth.AuthRepository.cachedSession.value?.userId)
        assertEquals("alice", com.ghais.data.auth.AuthRepository.session.value?.userId)
        assertNull(com.ghais.data.auth.GuestTelemetrySession.ensureSession())
        assertFalse(validation.isCompleted)
        release.complete(Unit)
        validation.join()
        assertEquals("alice", com.ghais.data.auth.AuthRepository.session.value?.userId)
    }

    @Test fun oldStartupFailureCannotClearNewLogin() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        configure {
            entered.complete(Unit); release.await(); 401 to "{}"
        }
        val validation = launch { com.ghais.data.auth.AuthRepository.refreshSession() }
        entered.await()
        val bob = old.copy(userId = "bob", accessToken = "bob-token")
        BackendHttp.adopt(bob)
        release.complete(Unit)
        validation.join()
        assertEquals(bob, BackendHttp.tokens.value)
    }

    @Test fun guestStartupNeedsNoNetwork() = runBlocking {
        var requests = 0
        client = HttpClient(FakeBackendEngine { requests++; 503 to "{}" })
        BackendHttp.configureForTest(client, null)
        com.ghais.data.auth.AuthRepository.refreshSession()
        assertTrue(com.ghais.data.auth.AuthRepository.authChecked.value)
        assertNull(com.ghais.data.auth.AuthRepository.cachedSession.value)
        assertEquals(0, requests)
    }

    @Test fun offlineStartupKeepsSignedInIdentityAndCannotOpenGuestSession() = runBlocking {
        var requests = 0
        configure { requests++; throw Exception("Network is offline") }
        com.ghais.data.auth.AuthRepository.refreshSession()
        assertEquals("alice", com.ghais.data.auth.AuthRepository.session.value?.userId)
        assertEquals("alice", com.ghais.data.auth.AuthRepository.currentSession?.userId)
        assertEquals(old, BackendHttp.tokens.value)
        val beforeGuest = requests
        assertNull(com.ghais.data.auth.GuestTelemetrySession.ensureSession())
        assertEquals(beforeGuest, requests, "An offline account must never register a guest")
    }

    @Test fun temporaryRefreshFailureKeepsAccountButRejectedRefreshClearsIt() = runBlocking {
        for (status in listOf(503, 401)) {
            configure { req -> if (req.url.encodedPath.endsWith("/auth/refresh")) status to "{}" else 401 to "{}" }
            com.ghais.data.auth.AuthRepository.refreshSession()
            if (status == 503) assertEquals("alice", com.ghais.data.auth.AuthRepository.currentSession?.userId)
            else assertNull(com.ghais.data.auth.AuthRepository.currentSession)
            client?.close()
        }
    }

    @Test fun signOutClearsImmediatelyAndCannotClearALaterLogin() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        configure { req ->
            if (req.method == HttpMethod.Delete) {
                assertEquals("Bearer old", req.headers[HttpHeaders.Authorization])
                entered.complete(Unit)
                release.await()
                401 to "{}"
            } else {
                assertTrue(req.url.encodedPath.endsWith("/auth/login"))
                200 to fresh.replace("alice", "bob")
            }
        }
        com.ghais.data.auth.AuthRepository.init()
        val logout = launch { com.ghais.data.auth.AuthRepository.signOut().getOrThrow() }
        entered.await()
        assertNull(com.ghais.data.auth.AuthRepository.session.value)
        assertNull(com.ghais.data.auth.AuthRepository.cachedSession.value)
        assertNull(BackendHttp.tokens.value)
        assertFalse(logout.isCompleted)
        com.ghais.data.auth.AuthRepository.signIn("b@example.com", "password").getOrThrow()
        release.complete(Unit)
        logout.join()
        assertEquals("bob", com.ghais.data.auth.AuthRepository.session.value?.userId)
        assertEquals("bob", com.ghais.data.auth.AuthRepository.cachedSession.value?.userId)
        assertEquals("bob", BackendHttp.tokens.value?.userId)
    }

    @Test fun signOutOfflineStillClearsLocalIdentity() = runBlocking {
        configure { throw Exception("Network is offline") }
        com.ghais.data.auth.AuthRepository.init()
        com.ghais.data.auth.AuthRepository.signOut().getOrThrow()
        assertNull(com.ghais.data.auth.AuthRepository.currentSession)
        assertNull(BackendHttp.tokens.value)
    }

    @Test fun guestDocumentWritesStopAsSoonAsTheAccountChanges() = runBlocking {
        var requests = 0
        configure { requests++; 200 to """{"${'$'}id":"event"}""" }
        var active = true
        val db = Databases(accessTokenOverride = "guest-token", isActive = { active })
        db.createDocument("ghais", "play_events", "event", emptyMap())
        active = false
        try {
            db.createDocument("ghais", "play_events", "event", emptyMap())
            fail("An inactive guest must not upload account data")
        } catch (e: BackendException) { assertEquals(409, e.code) }
        assertEquals(1, requests)
    }

    @Test fun concurrentUnauthorizedRequestsRotateOnce() = runBlocking {
        var refreshes = 0
        var oldRequests = 0
        val bothFailed = CompletableDeferred<Unit>()
        configure { req ->
            when {
                req.url.encodedPath.endsWith("/auth/refresh") -> { refreshes++; 200 to fresh }
                req.headers[HttpHeaders.Authorization] == "Bearer old" -> {
                    oldRequests++
                    if (oldRequests == 2) bothFailed.complete(Unit)
                    bothFailed.await()
                    401 to "{}"
                }
                else -> { assertEquals("Bearer new", req.headers[HttpHeaders.Authorization]); 200 to "{}" }
            }
        }
        coroutineScope {
            listOf(async { BackendHttp.request(HttpMethod.Get, "/auth/me") },
                async { BackendHttp.request(HttpMethod.Get, "/auth/me") }).awaitAll()
        }
        assertEquals(1, refreshes)
        assertEquals("refresh-new", BackendHttp.tokens.value?.refreshToken)
    }

    @Test fun logoutDuringRefreshCannotRestoreTheSession() = runBlocking {
        configure { req ->
            if (req.url.encodedPath.endsWith("/auth/refresh")) {
                BackendHttp.adopt(null)
                200 to fresh
            } else 401 to "{}"
        }
        try { BackendHttp.request(HttpMethod.Get, "/auth/me"); fail("Expected unauthorized") }
        catch (e: BackendException) { assertEquals(401, e.code) }
        assertNull(BackendHttp.tokens.value)
    }

    @Test fun accountBoundRequestsNeverUseAnotherAccountsToken() = runBlocking {
        var sent = false
        configure { sent = true; 200 to "{}" }
        try {
            BackendHttp.request(HttpMethod.Get, "/auth/me", expectedUserId = "bob")
            fail("Expected account mismatch")
        } catch (e: BackendException) { assertEquals(401, e.code) }
        assertFalse(sent)
        BackendHttp.request(HttpMethod.Get, "/auth/me", expectedUserId = "alice")
        assertTrue(sent)
    }

    @Test fun rejectedRefreshClearsIdentityButServerFailureKeepsOfflineIdentity() = runBlocking {
        for (status in listOf(401, 503)) {
            configure { req -> if (req.url.encodedPath.endsWith("/auth/refresh")) status to "{}" else 401 to "{}" }
            try { BackendHttp.request(HttpMethod.Get, "/auth/me"); fail("Expected unauthorized") }
            catch (e: BackendException) { assertEquals(status, e.code) }
            if (status == 401) assertNull(BackendHttp.tokens.value) else assertEquals(old, BackendHttp.tokens.value)
            client?.close()
        }
    }

    @Test fun documentsPreserveNumbersAndBroadcastTimestamp() = runBlocking {
        configure { req ->
            assertEquals(Url(com.ghais.data.auth.BackendConfig.ENDPOINT).host, req.url.host)
            assertEquals("Bearer old", req.headers[HttpHeaders.Authorization])
            200 to """{"${'$'}id":"global","${'$'}createdAt":"2026-10-27T00:00:00Z","seconds":9007199254740991,"visible":true,"items":["a","b"]}"""
        }
        val doc = Databases().getDocument("ghais", "broadcasts", "global")
        assertEquals(9007199254740991L, doc.data["seconds"])
        assertEquals(true, doc.data["visible"])
        assertEquals(listOf("a","b"), doc.data["items"])
        assertEquals("2026-10-27T00:00:00Z", doc.createdAt)
    }

    @Test fun documentHashMatchesExistingAndroidIds() {
        fun hex(text: String) = sha256(text.encodeToByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex("abc"))
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", hex("a".repeat(1_000_000)))
    }
}

@OptIn(InternalAPI::class)
private class FakeBackendEngine(val handler: suspend (HttpRequestData) -> Pair<Int,String>) : HttpClientEngineBase("render-test") {
    override val config = HttpClientEngineConfig()
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val (status, body) = handler(data)
        return HttpResponseData(HttpStatusCode.fromValue(status), GMTDate(),
            headersOf(HttpHeaders.ContentType, "application/json"), HttpProtocolVersion.HTTP_1_1,
            ByteReadChannel(body), callContext())
    }
}

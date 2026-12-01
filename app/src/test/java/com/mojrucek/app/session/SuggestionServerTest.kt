package com.mojrucek.app.session

import com.mojrucek.app.domain.suggest.SuggestionDraft
import com.mojrucek.app.domain.suggest.SuggestionLine
import com.mojrucek.app.session.FakeServer.Reply
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SuggestionServerTest {
    private lateinit var fake: FakeServer
    private val token = "tok-SECRET-123"
    private val draft = SuggestionDraft(name = "Пита", consent = true, ingredients = listOf(SuggestionLine("Брашно", "5")))

    @Before fun start() { fake = FakeServer() }
    @After fun stop() = fake.stop()

    private fun client(baseUrl: String = fake.baseUrl, allowHttp: Boolean = true) = HttpSuggestionServer(baseUrl, allowHttp, 2000, 3000)
    private fun send(c: HttpSuggestionServer = client()) = runBlocking { c.send(token, "{}") }

    private class Tokens(var uid: String? = "u1", val fresh: String? = "fresh") : IdTokenSource {
        var refreshed = 0
        override val currentUid get() = uid
        override suspend fun idToken(forceRefresh: Boolean): String? {
            if (forceRefresh) refreshed++
            return if (forceRefresh) fresh else "old"
        }
    }

    private fun reply(code: Int, body: String = ""): SuggestionApiResult {
        fake.handler = { Reply(code, body) }
        return send()
    }

    @Test fun sendsOnePost_withTheTokenAndTheBody() {
        fake.handler = { Reply(201, "{\"id\":1}") }
        assertEquals(SuggestionApiResult.Sent, runBlocking { client().send(token, "{\"a\":1}") })
        val r = fake.requests.single()
        assertEquals("POST", r.method)
        assertEquals("/api/suggestions", r.path)
        assertEquals("Bearer $token", r.headers["authorization"])
        assertEquals("{\"a\":1}", String(r.body, Charsets.UTF_8))
        assertFalse(r.headers.containsKey("cookie"))
    }

    @Test fun statusCodesBecomeResults() {
        assertEquals(SuggestionApiResult.Unauthorized, reply(401))
        assertEquals(SuggestionApiResult.RateLimited, reply(429))
        assertEquals(SuggestionApiResult.ServerUnavailable, reply(503))
        assertEquals(SuggestionApiResult.ServerUnavailable, reply(500))
        assertEquals(SuggestionApiResult.Refused("NO_CONSENT", "нема"), reply(400, "{\"error\":\"нема\",\"code\":\"NO_CONSENT\"}"))
        assertEquals(SuggestionApiResult.Refused(null, null), reply(413, "not json"))
    }

    @Test fun neverFollowsARedirect_andNeverLeaksTheToken() {
        fake.handler = { Reply(302, "", mapOf("Location" to "http://127.0.0.1:1/steal")) }
        val result = send()
        assertTrue(result is SuggestionApiResult.Failed)
        assertFalse(result.toString().contains(token))
        assertEquals(1, fake.requests.size)
    }

    @Test fun plainHttpIsRefusedWithoutSendingAnything() {
        val result = send(client("http://example.invalid", allowHttp = false))
        assertTrue(result is SuggestionApiResult.Failed)
        assertFalse(result.toString().contains(token))
    }

    @Test fun aGoneServerIsOffline() {
        val url = fake.baseUrl
        fake.stop()
        assertEquals(SuggestionApiResult.Offline, send(client(url)))
    }

    @Test fun senderSendsTheDraftAsJson() {
        fake.handler = { Reply(201, "{\"id\":1}") }
        val out = runBlocking { SuggestionSender(client(), Tokens()).send(draft, "QUJD") }
        assertEquals(SuggestionOutcome.Sent, out)
        val body = String(fake.requests.single().body, Charsets.UTF_8)
        assertTrue(body.contains("\"name\":\"Пита\""))
        assertTrue(body.contains("\"imageBase64\":\"QUJD\""))
    }

    @Test fun senderRenewsAnExpiredTokenOnce() {
        val tokens = Tokens()
        fake.handler = { if (it.headers["authorization"] == "Bearer fresh") Reply(201, "{}") else Reply(401) }
        assertEquals(SuggestionOutcome.Sent, runBlocking { SuggestionSender(client(), tokens).send(draft, null) })
        assertEquals(1, tokens.refreshed)
        assertEquals(2, fake.requests.size)
    }

    @Test fun senderStopsWhenTheAccountChangesDuringTheRenewal() {
        val tokens = object : IdTokenSource {
            var uid: String? = "a"
            override val currentUid get() = uid
            override suspend fun idToken(forceRefresh: Boolean): String? {
                if (forceRefresh) uid = "b"
                return "t"
            }
        }
        fake.handler = { Reply(401) }
        assertTrue(runBlocking { SuggestionSender(client(), tokens).send(draft, null) } is SuggestionOutcome.TryLater)
        assertEquals(1, fake.requests.size)
    }

    private fun outcome(code: Int, body: String = "", tokens: Tokens = Tokens()): SuggestionOutcome {
        fake.handler = { Reply(code, body) }
        return runBlocking { SuggestionSender(client(), tokens).send(draft, null) }
    }

    @Test fun senderExplainsEachAnswer() {
        assertEquals(SuggestionOutcome.NeedsInternet, outcome(401, tokens = Tokens(fresh = null)))
        assertTrue(outcome(503) is SuggestionOutcome.TryLater)
        assertEquals(
            SuggestionOutcome.Refused("Сликата е преголема"),
            outcome(413, "{\"error\":\"Сликата е преголема\",\"code\":\"IMAGE_TOO_LARGE\"}")
        )
        assertTrue((outcome(400, "x") as SuggestionOutcome.Refused).message.isNotBlank())
        val url = fake.baseUrl
        fake.stop()
        assertEquals(SuggestionOutcome.NeedsInternet, runBlocking { SuggestionSender(client(url), Tokens()).send(draft, null) })
    }

    @Test fun senderDoesNotCallTheServerWithoutASignIn() {
        val out = runBlocking { SuggestionSender(client(), Tokens(uid = null)).send(draft, null) }
        assertEquals(SuggestionOutcome.NeedsSignIn, out)
        assertEquals(0, fake.requests.size)
    }
}

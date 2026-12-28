package io.github.caffelatte23.futaba.core.data.sync

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.caffelatte23.futaba.core.data.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class FutabaApiTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { start() }
    private val api = HttpFutabaApi("http://127.0.0.1:${server.address.port}", "9.9.9")
    private val request = SyncRequest("dev", null, null, emptyList())
    private val okSync = """{"ackSeq":0,"rejected":[],"epoch":"e","rev":1,"more":false,"notes":[],"labels":[]}"""

    @After
    fun tearDown() = server.stop(0)

    private fun serve(
        path: String,
        status: Int = 200,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
        onRequest: (HttpExchange) -> Unit = {},
    ) = server.createContext(path) { ex ->
        onRequest(ex)
        headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        val bytes = body.toByteArray()
        ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) ex.responseBody.write(bytes)
        ex.close()
    }

    @Test
    fun sendsBearerTokenAndOwnUserAgent() =
        runBlocking {
            var auth: String? = null
            var agent: String? = null
            serve("/v1/sync", body = okSync) {
                auth = it.requestHeaders.getFirst("Authorization")
                agent = it.requestHeaders.getFirst("User-Agent")
            }
            val response = api.sync("tok", request)
            assertThat(auth).isEqualTo("Bearer tok")
            assertThat(agent).isEqualTo("Futaba/9.9.9 (Android)")
            assertThat(response.rev).isEqualTo(1)
            assertThat(response.full).isFalse()
        }

    @Test
    fun signInPostsIdTokenAndClientAndReturnsSession() =
        runBlocking {
            var posted = ""
            serve("/v1/session", body = """{"token":"t","uid":"u","email":"a@example.com"}""") {
                posted = it.requestBody.readBytes().decodeToString()
            }
            assertThat(api.signIn("idt")).isEqualTo(Session("u", "a@example.com", "t"))
            assertThat(posted).contains("\"idToken\":\"idt\"")
            assertThat(posted).contains("\"client\":\"android\"")
        }

    @Test
    fun signOutSendsDelete() =
        runBlocking {
            var method = ""
            serve("/v1/session", status = 204) { method = it.requestMethod }
            api.signOut("tok")
            assertThat(method).isEqualTo("DELETE")
        }

    @Test
    fun nonJsonErrorBecomesApiException() {
        serve("/v1/sync", status = 502, body = "<html>bad gateway</html>")
        val error = assertThrows(ApiException.Temporary::class.java) { runBlocking { api.sync("tok", request) } }
        assertThat(error.status).isEqualTo(502)
    }

    @Test
    fun statusesMapToDistinctErrors() {
        fun statusOf(status: Int): Class<out Throwable> {
            runCatching { server.removeContext("/v1/sync") }
            serve("/v1/sync", status = status)
            return runCatching { runBlocking { api.sync("tok", request) } }.exceptionOrNull()!!.javaClass
        }
        assertThat(statusOf(401)).isEqualTo(ApiException.Unauthorized::class.java)
        assertThat(statusOf(400)).isEqualTo(ApiException.BadRequest::class.java)
        assertThat(statusOf(413)).isEqualTo(ApiException.BadRequest::class.java)
        assertThat(statusOf(409)).isEqualTo(ApiException.Temporary::class.java)
        assertThat(statusOf(429)).isEqualTo(ApiException.Temporary::class.java)
        assertThat(statusOf(503)).isEqualTo(ApiException.Temporary::class.java)
    }

    @Test
    fun signInStatuses() {
        serve("/v1/session", status = 403, body = """{"error":"not_allowed"}""")
        val forbidden = assertThrows(ApiException.Forbidden::class.java) { runBlocking { api.signIn("x") } }
        assertThat(forbidden.code).isEqualTo("not_allowed")
        server.removeContext("/v1/session")
        serve("/v1/session", status = 503, body = """{"error":"unavailable"}""", headers = mapOf("Retry-After" to "30"))
        val down = assertThrows(ApiException.Temporary::class.java) { runBlocking { api.signIn("x") } }
        assertThat(down.retryAfterSeconds).isEqualTo(30)
    }

    @Test
    fun signInRejectionIsDistinctFromExpiredSession() {
        serve("/v1/session", status = 401, body = """{"error":"invalid_token"}""")
        val error = assertThrows(ApiException.InvalidToken::class.java) { runBlocking { api.signIn("x") } }
        assertThat(error.code).isEqualTo("invalid_token")
    }

    @Test
    fun echoedErrorBodyNeverReachesTheMessage() {
        serve("/v1/sync", status = 400, body = """{"error":"secret-token"}""")
        val error = assertThrows(ApiException::class.java) { runBlocking { api.sync("secret-token", request) } }
        assertThat(error.code).isNull()
        assertThat(error.message).doesNotContain("secret-token")
    }

    @Test
    fun malformedSessionResponseIsASanitizedIOException() {
        serve("/v1/session", body = """{"token":"secret-token","uid":5}""")
        val error = assertThrows(java.io.IOException::class.java) { runBlocking { api.signIn("x") } }
        assertThat(error.toString()).doesNotContain("secret-token")
        assertThat(error.cause).isNull()
    }

    @Test
    fun liveRecordMissingFieldsIsRejected() {
        serve(
            "/v1/sync",
            body = """{"ackSeq":0,"rejected":[],"epoch":"e","rev":1,"more":false,
                "notes":[{"id":"n","purged":false,"text":"x"}],"labels":[]}""",
        )
        assertThrows(java.io.IOException::class.java) { runBlocking { api.sync("tok", request) } }
    }

    @Test
    fun serializesNullCursorsAndExplicitNullPatches() =
        runBlocking {
            var posted = ""
            serve("/v1/sync", body = okSync) { posted = it.requestBody.readBytes().decodeToString() }
            val patch =
                SyncOp.NotePatch(
                    seq = 3,
                    id = "n",
                    set = buildJsonObject { put("deletedAt", JsonNull) },
                    addLabels = emptyList(),
                    removeLabels = emptyList(),
                )
            api.sync("tok", SyncRequest("dev", null, null, listOf(patch)))
            assertThat(posted).contains("\"epoch\":null")
            assertThat(posted).contains("\"since\":null")
            assertThat(posted).contains("\"deletedAt\":null")
            assertThat(posted).contains("\"type\":\"note.patch\"")
        }

    @Test
    @Suppress("InjectDispatcher") // the blocking call must not run on the test thread
    fun cancellationClosesTheConnection() =
        runBlocking {
            val arrived = CountDownLatch(1)
            val release = CountDownLatch(1)
            serve("/v1/sync") {
                arrived.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
            val call = async(Dispatchers.Default) { api.sync("tok", request) }
            assertThat(arrived.await(5, TimeUnit.SECONDS)).isTrue()
            // Without a disconnect the blocked read would keep this join waiting until the server answers.
            withTimeout(3_000) { call.cancelAndJoin() }
            assertThat(call.isCancelled).isTrue()
            release.countDown()
        }

    @Test
    fun tokenNeverAppearsInExceptionMessage() {
        serve("/v1/sync", status = 500, body = "Bearer secret-token echoed")
        val error = assertThrows(ApiException::class.java) { runBlocking { api.sync("secret-token", request) } }
        assertThat(error.toString()).doesNotContain("secret-token")
        // A refused connection is an IOException that must not carry it either.
        val dead = HttpFutabaApi("http://127.0.0.1:1", "1")
        val io = assertThrows(java.io.IOException::class.java) { runBlocking { dead.sync("secret-token", request) } }
        assertThat(io.toString()).doesNotContain("secret-token")
    }

    @Test
    fun missingBaseUrlFailsWithClearMessage() {
        val error =
            assertThrows(IllegalStateException::class.java) { runBlocking { HttpFutabaApi("", "1").signIn("x") } }
        assertThat(error.message).contains("futaba.baseUrl")
    }

    @Test
    fun responseWithPurgedAndDeletedEntriesAndFullFlagParses() =
        runBlocking {
            serve(
                "/v1/sync",
                body =
                    """{"full":true,"ackSeq":3,"rejected":[{"seq":2,"code":"invalid"}],"epoch":"e","rev":7,"more":true,
                    "notes":[{"id":"n1","purged":true},{"id":"n2","purged":false,"text":"hi","pinned":false,
                    "createdAt":1,"updatedAt":2,"deletedAt":null,"labelIds":["l1"],"linkUrl":null,"linkTitle":null}],
                    "extra":1,"labels":[{"id":"l1","deleted":true},
                    {"id":"l2","deleted":false,"name":"x","color":"","order":0}]}""",
            )
            val r = api.sync("tok", request)
            assertThat(r.full).isTrue()
            assertThat(r.more).isTrue()
            assertThat(r.rejected).containsExactly(SyncRejected(2, "invalid"))
            assertThat(r.notes.map { it.id to it.purged }).containsExactly("n1" to true, "n2" to false).inOrder()
            assertThat(r.notes[1].labelIds).containsExactly("l1")
            assertThat(r.labels.map { it.deleted }).containsExactly(true, false).inOrder()
        }
}

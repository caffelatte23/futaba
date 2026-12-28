package io.github.caffelatte23.futaba.core.data.sync

import io.github.caffelatte23.futaba.core.data.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.io.Reader
import java.net.HttpURLConnection
import java.net.URL

@Serializable
data class SyncRequest(
    val deviceId: String,
    val epoch: String?,
    val since: Long?,
    val ops: List<SyncOp>,
)

@Serializable
data class SyncRejected(
    val seq: Long,
    val code: String,
)

/** A purged note is `{id, purged:true}`; otherwise the other fields are all present. */
@Serializable
data class SyncNote(
    val id: String,
    val purged: Boolean = false,
    val text: String = "",
    val pinned: Boolean = false,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val deletedAt: Long? = null,
    val labelIds: List<String> = emptyList(),
    val linkUrl: String? = null,
    val linkTitle: String? = null,
)

/** A deleted label is `{id, deleted:true}`; otherwise the other fields are all present. */
@Serializable
data class SyncLabel(
    val id: String,
    val deleted: Boolean = false,
    val name: String = "",
    val color: String = "",
    val order: Int = 0,
)

/** [full] means the server restarted the snapshot at 0 (new epoch or `since` ahead of the server). */
@Serializable
data class SyncResponse(
    val full: Boolean = false,
    val ackSeq: Long,
    val rejected: List<SyncRejected>,
    val epoch: String,
    val rev: Long,
    val more: Boolean,
    val notes: List<SyncNote>,
    val labels: List<SyncLabel>,
)

/**
 * A non-2xx answer. Network failures stay plain [IOException]s and count as temporary, like [Temporary].
 * Messages carry the status and the server's short error code only, never the token or the body.
 */
sealed class ApiException(
    val status: Int,
    val code: String?,
) : IOException("HTTP $status${code?.let { " $it" }.orEmpty()}") {
    /** 401 on an authenticated call: the stored session is gone. */
    class Unauthorized(
        status: Int,
        code: String?,
    ) : ApiException(status, code)

    /** 401 on sign-in: the Google ID token was refused. Permanent; an existing session stays valid. */
    class InvalidToken(
        status: Int,
        code: String?,
    ) : ApiException(status, code)

    /** 403 `not_allowed`: this Google account may not use the server. */
    class Forbidden(
        status: Int,
        code: String?,
    ) : ApiException(status, code)

    /** Any other 4xx (400, 413, ...): retrying the same request cannot succeed. */
    class BadRequest(
        status: Int,
        code: String?,
    ) : ApiException(status, code)

    /** 409 (write conflict), 429, 5xx: try again later. */
    class Temporary(
        status: Int,
        code: String?,
        val retryAfterSeconds: Long?,
    ) : ApiException(status, code)
}

interface FutabaApi {
    suspend fun signIn(idToken: String): Session

    suspend fun signOut(token: String)

    suspend fun sync(
        token: String,
        request: SyncRequest,
    ): SyncResponse
}

private const val TIMEOUT_MS = 15_000
private const val HTTP_OK_MAX = 299
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_CONFLICT = 409
private const val HTTP_TOO_MANY = 429
private const val HTTP_SERVER_ERROR = 500
private const val MAX_ERROR_BODY = 4_096

private val json = Json { ignoreUnknownKeys = true }

class HttpFutabaApi(
    private val baseUrl: String,
    versionName: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : FutabaApi {
    private val userAgent = "Futaba/$versionName (Android)"

    override suspend fun signIn(idToken: String): Session {
        val body = """{"idToken":${json.encodeToString(idToken)},"client":"android"}"""
        val reply = call("POST", "/v1/session", null, body)
        return decode<SessionReply>(reply).let { Session(it.uid, it.email, it.token) }
    }

    override suspend fun signOut(token: String) {
        call("DELETE", "/v1/session", token, null)
    }

    override suspend fun sync(
        token: String,
        request: SyncRequest,
    ): SyncResponse {
        val reply = call("POST", "/v1/sync", token, json.encodeToString(request))
        return decode<SyncResponse>(reply, ::requireLiveFields)
    }

    // Decoding errors quote the input (it may hold a token), so they are replaced by a message-only IOException.
    @Suppress("SwallowedException", "TooGenericExceptionCaught")
    private inline fun <reified T> decode(
        text: String,
        check: (JsonObject) -> Unit = {},
    ): T =
        try {
            val element = json.parseToJsonElement(text).jsonObject
            check(element)
            json.decodeFromJsonElement<T>(element)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw IOException("Malformed response from server")
        }

    // Defaults exist for tombstones only; a live record that omits a field is a broken response, not an empty row.
    private fun requireLiveFields(root: JsonObject) {
        fun check(
            list: String,
            flag: String,
            required: List<String>,
        ) = root.getValue(list).jsonArray.forEach { item ->
            val o = item.jsonObject
            if (o
                    .getValue(flag)
                    .jsonPrimitive.boolean
                    .not()
            ) {
                require(required.all { it in o }) { "incomplete" }
            }
        }
        check("notes", "purged", NOTE_FIELDS)
        check("labels", "deleted", LABEL_FIELDS)
    }

    @Serializable
    private class SessionReply(
        val token: String,
        val uid: String,
        val email: String,
    )

    // Cancelling the caller disconnects the socket, which is the only way to stop a blocked HttpURLConnection read.
    @Suppress("RedundantSuspendModifier") // detekt misses the withContext(io) suspension below
    private suspend fun call(
        method: String,
        path: String,
        token: String?,
        body: String?,
    ): String {
        check(baseUrl.isNotBlank()) { "futaba.baseUrl is not set in android/local.properties" }
        return withContext(io) {
            val connection = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
            coroutineScope {
                val closer =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            connection.disconnect()
                        }
                    }
                try {
                    exchange(connection, method, token, body)
                } catch (e: IOException) {
                    ensureActive()
                    throw e
                } finally {
                    closer.cancel()
                }
            }
        }
    }

    private fun exchange(
        connection: HttpURLConnection,
        method: String,
        token: String?,
        body: String?,
    ): String {
        connection.requestMethod = method
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Accept", "application/json")
        token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = connection.responseCode
        if (status in 0..HTTP_OK_MAX) {
            return connection.inputStream.use { it.readBytes().decodeToString() }
        }
        val text = connection.errorStream?.use { readCapped(it.reader()) }.orEmpty()
        val retryAfter = connection.getHeaderField("Retry-After")?.toLongOrNull()
        throw apiException(status, errorCode(text), retryAfter, token == null)
    }

    // Error bodies are JSON only sometimes (proxies answer with HTML), so anything else gives no code.
    @Suppress("SwallowedException", "TooGenericExceptionCaught")
    private fun errorCode(text: String): String? =
        try {
            json
                .parseToJsonElement(text)
                .jsonObject["error"]
                ?.jsonPrimitive
                ?.content
                ?.takeIf { it in KNOWN_CODES }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun apiException(
        status: Int,
        code: String?,
        retryAfter: Long?,
        signIn: Boolean,
    ) = when {
        status == HTTP_UNAUTHORIZED -> {
            if (signIn) ApiException.InvalidToken(status, code) else ApiException.Unauthorized(status, code)
        }

        status == HTTP_FORBIDDEN -> {
            ApiException.Forbidden(status, code)
        }

        status == HTTP_CONFLICT || status == HTTP_TOO_MANY || status >= HTTP_SERVER_ERROR -> {
            ApiException.Temporary(status, code, retryAfter)
        }

        else -> {
            ApiException.BadRequest(status, code)
        }
    }
}

// Only the server's own codes reach exception messages; anything else in a body could echo a credential.
private val KNOWN_CODES = setOf("invalid_token", "not_allowed", "unavailable", "invalid_client")
private val NOTE_FIELDS =
    listOf("text", "pinned", "createdAt", "updatedAt", "deletedAt", "labelIds", "linkUrl", "linkTitle")
private val LABEL_FIELDS = listOf("name", "color", "order")

private fun readCapped(reader: Reader): String {
    val out = StringBuilder()
    val buf = CharArray(BUFFER_CHARS)
    while (out.length < MAX_ERROR_BODY) {
        val n = reader.read(buf)
        if (n < 0) break
        out.append(buf, 0, n)
    }
    return out.toString()
}

private const val BUFFER_CHARS = 1_024

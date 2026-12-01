package com.mojrucek.app.session

import com.mojrucek.app.domain.suggest.SuggestionDraft
import com.mojrucek.app.domain.suggest.SuggestionTexts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** What one call to the suggestion endpoint came to. None of these carries the sign-in token. */
sealed interface SuggestionApiResult {
    data object Sent : SuggestionApiResult

    /** The server understood and said no; [message] is its own (Macedonian) explanation when it gave one. */
    data class Refused(val code: String?, val message: String?) : SuggestionApiResult

    data object Unauthorized : SuggestionApiResult
    data object RateLimited : SuggestionApiResult
    data object ServerUnavailable : SuggestionApiResult
    data object Offline : SuggestionApiResult
    data class Failed(val reason: String) : SuggestionApiResult
}

interface SuggestionServer {
    suspend fun send(idToken: String, jsonBody: String): SuggestionApiResult
}

@Serializable
private data class SuggestionErrorBody(val error: String? = null, val code: String? = null)

/**
 * `POST {baseUrl}/api/suggestions` with the Firebase ID token as a Bearer token. Same safety rules as the other server calls: https only
 * (unless [allowHttp], for tests), redirects never followed, the answer size-limited and strictly read, the token never in a result.
 */
class HttpSuggestionServer(
    private val baseUrl: String = ServerConfig.BASE_URL,
    private val allowHttp: Boolean = false,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 60_000,      // a picture goes up with it: give a slow connection time
    private val io: CoroutineDispatcher = Dispatchers.IO
) : SuggestionServer {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun send(idToken: String, jsonBody: String): SuggestionApiResult = withContext(io) {
        if (!allowHttp && !baseUrl.startsWith("https://")) {
            return@withContext SuggestionApiResult.Failed("the server address is not https; the sign-in token was not sent")
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("$baseUrl/api/suggestions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Authorization", "Bearer $idToken")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                doOutput = true
                val bytes = jsonBody.toByteArray(Charsets.UTF_8)
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            when {
                code == 201 || code == 200 -> SuggestionApiResult.Sent
                code == 401 -> SuggestionApiResult.Unauthorized
                code == 429 -> SuggestionApiResult.RateLimited
                code in 500..599 -> SuggestionApiResult.ServerUnavailable
                code in 400..499 -> refusal(connection)
                else -> SuggestionApiResult.Failed("unexpected answer from the server (HTTP $code)")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            SuggestionApiResult.Offline
        } catch (e: Exception) {
            SuggestionApiResult.Failed("the call failed (${e.javaClass.simpleName})")
        } finally {
            connection?.disconnect()
        }
    }

    private fun refusal(connection: HttpURLConnection): SuggestionApiResult {
        val text = connection.errorStream?.let { readLimited(it) }
        val parsed = try { text?.let { json.decodeFromString(SuggestionErrorBody.serializer(), it) } } catch (e: Exception) { null }
        return SuggestionApiResult.Refused(parsed?.code, parsed?.error?.takeIf { it.isNotBlank() })
    }

    private fun readLimited(stream: InputStream): String? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        stream.use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_BODY_BYTES) return null
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val MAX_BODY_BYTES = 64 * 1024
    }
}

/** What the person is told after pressing "send". */
sealed interface SuggestionOutcome {
    data object Sent : SuggestionOutcome
    data object NeedsSignIn : SuggestionOutcome
    data object NeedsInternet : SuggestionOutcome
    data class Refused(val message: String) : SuggestionOutcome
    data class TryLater(val message: String) : SuggestionOutcome
}

/** Turns a draft into a request, signs it in as the current account (renewing an expired token once) and explains the answer. */
class SuggestionSender(
    private val server: SuggestionServer,
    private val tokens: IdTokenSource
) {
    suspend fun send(draft: SuggestionDraft, imageBase64: String?): SuggestionOutcome {
        val uid = tokens.currentUid ?: return SuggestionOutcome.NeedsSignIn
        val body = draft.toRequestJson(imageBase64)
        val token = tokens.idToken(false) ?: return SuggestionOutcome.NeedsInternet
        var result = server.send(token, body)
        if (result is SuggestionApiResult.Unauthorized) {
            val fresh = tokens.idToken(true) ?: return SuggestionOutcome.NeedsInternet
            if (tokens.currentUid != uid) return SuggestionOutcome.TryLater("Сметката се промени. Обиди се повторно.")
            result = server.send(fresh, body)
        }
        return when (result) {
            SuggestionApiResult.Sent -> SuggestionOutcome.Sent
            SuggestionApiResult.Unauthorized -> SuggestionOutcome.NeedsSignIn
            SuggestionApiResult.Offline -> SuggestionOutcome.NeedsInternet
            SuggestionApiResult.RateLimited, SuggestionApiResult.ServerUnavailable -> SuggestionOutcome.TryLater(SuggestionTexts.TRY_LATER)
            is SuggestionApiResult.Refused -> SuggestionOutcome.Refused(result.message ?: SuggestionTexts.GENERIC_REFUSED)
            is SuggestionApiResult.Failed -> SuggestionOutcome.TryLater(SuggestionTexts.TRY_LATER)
        }
    }
}

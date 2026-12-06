package com.mojrucek.app.session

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

/** What one call to the favourite-count endpoint came to. None of these carries the sign-in token. */
sealed interface FavoriteCountApiResult {
    /** [counts] is server recipe id -> how many people favourited it. Recipes nobody favourited are not in it. */
    data class Ok(val counts: Map<Long, Int>) : FavoriteCountApiResult

    data object Unauthorized : FavoriteCountApiResult
    data object RateLimited : FavoriteCountApiResult
    data object ServerUnavailable : FavoriteCountApiResult
    data object Offline : FavoriteCountApiResult
    data class Failed(val reason: String) : FavoriteCountApiResult
}

interface FavoriteCountServer {
    /**
     * Sends the catalog recipes this account has in favourites and reads back the counts.
     * The server stores the set as a set, so sending the same one again changes no number.
     */
    suspend fun put(idToken: String, serverRecipeIds: List<Long>): FavoriteCountApiResult

    /** Reads the counts without changing anything. */
    suspend fun get(idToken: String): FavoriteCountApiResult
}

@Serializable
private data class CountsBody(val counts: Map<String, Int> = emptyMap(), val serverTime: Long? = null)

/**
 * `PUT`/`GET {baseUrl}/api/favorites` with the Firebase ID token as a Bearer token. Same safety rules as the other
 * server calls: https only (unless [allowHttp], for tests), redirects never followed, the answer size-limited and
 * strictly read, the token never in a result or an error text.
 *
 * What goes up is a list of catalog recipe ids and nothing else — no name, no address, none of the user's own
 * recipes. What comes back is numbers only; the server never says who favourited anything.
 */
class HttpFavoriteCountServer(
    private val baseUrl: String = ServerConfig.BASE_URL,
    private val allowHttp: Boolean = false,
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
    private val io: CoroutineDispatcher = Dispatchers.IO
) : FavoriteCountServer {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun put(idToken: String, serverRecipeIds: List<Long>): FavoriteCountApiResult {
        val ids = serverRecipeIds.filter { it > 0 }.distinct().sorted()
        return call("PUT", idToken, "{\"recipeIds\":[${ids.joinToString(",")}]}")
    }

    override suspend fun get(idToken: String): FavoriteCountApiResult = call("GET", idToken, null)

    private suspend fun call(method: String, idToken: String, body: String?): FavoriteCountApiResult = withContext(io) {
        if (!allowHttp && !baseUrl.startsWith("https://")) {
            return@withContext FavoriteCountApiResult.Failed("the server address is not https; the sign-in token was not sent")
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("$baseUrl/api/favorites").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Authorization", "Bearer $idToken")
                setRequestProperty("Accept", "application/json")
                if (body != null) {
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    doOutput = true
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    setFixedLengthStreamingMode(bytes.size)
                    outputStream.use { it.write(bytes) }
                }
            }
            when (val code = connection.responseCode) {
                200 -> parse(connection.inputStream)
                401 -> FavoriteCountApiResult.Unauthorized
                429 -> FavoriteCountApiResult.RateLimited
                in 500..599 -> FavoriteCountApiResult.ServerUnavailable
                else -> FavoriteCountApiResult.Failed("unexpected answer from the server (HTTP $code)")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            FavoriteCountApiResult.Offline
        } catch (e: Exception) {
            FavoriteCountApiResult.Failed("the call failed (${e.javaClass.simpleName})")
        } finally {
            connection?.disconnect()
        }
    }

    private fun parse(stream: InputStream): FavoriteCountApiResult {
        val text = readLimited(stream) ?: return FavoriteCountApiResult.Failed("the answer was too large")
        val parsed = try {
            json.decodeFromString(CountsBody.serializer(), text)
        } catch (e: Exception) {
            return FavoriteCountApiResult.Failed("the answer could not be read")
        }
        // Anything that is not a recipe id with a count of its own is dropped rather than shown as a wrong number.
        val counts = buildMap {
            for ((key, value) in parsed.counts) {
                val id = key.toLongOrNull() ?: continue
                if (id > 0 && value > 0) put(id, value)
            }
        }
        return FavoriteCountApiResult.Ok(counts)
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
        const val MAX_BODY_BYTES = 512 * 1024
    }
}

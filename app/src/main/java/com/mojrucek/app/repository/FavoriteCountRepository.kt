package com.mojrucek.app.repository

import com.mojrucek.app.data.dao.FavoriteCountDao
import com.mojrucek.app.data.dao.FavoriteDao
import com.mojrucek.app.data.entity.RecipeFavoriteCount
import com.mojrucek.app.session.FavoriteCountApiResult
import com.mojrucek.app.session.FavoriteCountServer
import com.mojrucek.app.session.IdTokenSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How a refresh ended. Nothing here is ever shown as an error: a missing number simply means no number. */
sealed interface FavoriteCountRefresh {
    data class Updated(val recipes: Int) : FavoriteCountRefresh
    /** Nobody is signed in, or the sign-in token could not be fetched: nothing was sent and nothing changed. */
    data object NoAccount : FavoriteCountRefresh
    data class Failed(val reason: String) : FavoriteCountRefresh
}

/**
 * The "how many people favourited this" numbers (see RecipeFavoriteCount).
 *
 * Once at app start the phone sends the signed-in account's CATALOG favourites and keeps the numbers it gets
 * back. Only catalog recipes go up: the user's own recipes exist on this phone alone and are never named to the
 * server. Sending the same set again changes no number, which is why a reinstall or a restored backup cannot
 * make a recipe look more popular than it is.
 *
 * The numbers are a cache, not the user's data. They are not per account and are never part of a backup or of
 * the sync snapshot; a failed refresh just leaves the last ones in place.
 */
class FavoriteCountRepository(
    private val favoriteDao: FavoriteDao,
    private val countDao: FavoriteCountDao,
    private val server: FavoriteCountServer,
    private val tokens: IdTokenSource,
    private val owner: CurrentOwner,
    private val now: () -> Long = System::currentTimeMillis
) {

    /** One refresh at a time: start and an account change can land together. */
    private val running = Mutex()

    /** How many people favourited the catalog recipe [serverId]; null while the phone has not been told. */
    fun observeCount(serverId: Long): Flow<Int?> = countDao.observeCount(serverId).distinctUntilChanged()

    suspend fun getCount(serverId: Long): Int? = countDao.getCount(serverId)

    /**
     * Sends this account's catalog favourites and stores the counts that come back. Safe to call as often as
     * wanted: the server treats the list as a set.
     */
    suspend fun refresh(): FavoriteCountRefresh = running.withLock {
        val key = owner.key
        if (!OwnerKeys.isAccount(key)) return@withLock FavoriteCountRefresh.NoAccount
        val token = runCatching { tokens.idToken(false) }.getOrNull()
            ?: return@withLock FavoriteCountRefresh.NoAccount

        val mine = catalogIdsOf(favoriteDao.getRefs(key))
        return@withLock when (val result = server.put(token, mine)) {
            is FavoriteCountApiResult.Ok -> {
                val stamp = now()
                countDao.replaceAll(result.counts.map { (id, n) -> RecipeFavoriteCount(serverId = id, count = n, refreshedAt = stamp) })
                FavoriteCountRefresh.Updated(result.counts.size)
            }
            // The numbers already stored stay as they are; the next start tries again.
            FavoriteCountApiResult.Offline -> FavoriteCountRefresh.Failed("offline")
            FavoriteCountApiResult.Unauthorized -> FavoriteCountRefresh.Failed("unauthorized")
            FavoriteCountApiResult.RateLimited -> FavoriteCountRefresh.Failed("rate limited")
            FavoriteCountApiResult.ServerUnavailable -> FavoriteCountRefresh.Failed("server unavailable")
            is FavoriteCountApiResult.Failed -> FavoriteCountRefresh.Failed(result.reason)
        }
    }

    /** Clears the cached numbers (an account is deleted, the phone data is erased). */
    suspend fun clear() = countDao.clear()

    private companion object {
        /** "s:42" -> 42. A user's own recipe ("u:<uuid>") has no server id and is left out. */
        fun catalogIdsOf(refs: List<String>): List<Long> =
            refs.mapNotNull { ref -> ref.removePrefix("s:").takeIf { it != ref }?.toLongOrNull() }
                .filter { it > 0 }
    }
}

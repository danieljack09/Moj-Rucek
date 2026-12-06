package com.mojrucek.app.repository

import com.mojrucek.app.data.dao.FavoriteCountDao
import com.mojrucek.app.data.dao.FavoriteDao
import com.mojrucek.app.data.entity.RecipeFavorite
import com.mojrucek.app.data.entity.RecipeFavoriteCount
import com.mojrucek.app.session.FavoriteCountApiResult
import com.mojrucek.app.session.FavoriteCountServer
import com.mojrucek.app.session.IdTokenSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Favourite refs of one owner, in memory. Only the two reads the repository uses need to work. */
private class FakeFavoriteDao(private val refsByOwner: Map<String, List<String>>) : FavoriteDao {
    override fun observeRefs(ownerUid: String): Flow<List<String>> = MutableStateFlow(refsByOwner[ownerUid].orEmpty())
    override suspend fun getRefs(ownerUid: String): List<String> = refsByOwner[ownerUid].orEmpty()
    override suspend fun upsert(favorite: RecipeFavorite) = Unit
    override suspend fun remove(ownerUid: String, recipeRef: String) = Unit
    override suspend fun removeAll(ownerUid: String) = Unit
}

private class FakeCountDao : FavoriteCountDao {
    val rows = MutableStateFlow<List<RecipeFavoriteCount>>(emptyList())
    var replaceCalls = 0

    override fun observeCount(serverId: Long): Flow<Int?> = rows.map { list -> list.firstOrNull { it.serverId == serverId }?.count }
    override fun observeAll(): Flow<List<RecipeFavoriteCount>> = rows
    override suspend fun getCount(serverId: Long): Int? = rows.value.firstOrNull { it.serverId == serverId }?.count
    override suspend fun upsertAll(counts: List<RecipeFavoriteCount>) {
        rows.value = (rows.value.filterNot { old -> counts.any { it.serverId == old.serverId } } + counts).sortedBy { it.serverId }
    }
    override suspend fun clear() { rows.value = emptyList() }
    override suspend fun replaceAll(counts: List<RecipeFavoriteCount>) {
        replaceCalls += 1
        clear()
        if (counts.isNotEmpty()) upsertAll(counts)
    }
}

private class FakeServer(var answer: FavoriteCountApiResult) : FavoriteCountServer {
    var sent: List<Long>? = null
    var puts = 0
    override suspend fun put(idToken: String, serverRecipeIds: List<Long>): FavoriteCountApiResult {
        puts += 1
        sent = serverRecipeIds
        return answer
    }
    override suspend fun get(idToken: String): FavoriteCountApiResult = answer
}

private class FakeTokens(private val token: String?, override val currentUid: String? = "uid-A") : IdTokenSource {
    override suspend fun idToken(forceRefresh: Boolean): String? = token
}

private fun ownerOf(key: String) = CurrentOwner.following(MutableStateFlow(key))

private fun repo(
    refs: List<String> = emptyList(),
    owner: String = "uid-A",
    token: String? = "tok",
    answer: FavoriteCountApiResult = FavoriteCountApiResult.Ok(emptyMap()),
    countDao: FakeCountDao = FakeCountDao(),
    server: FakeServer = FakeServer(answer)
): Triple<FavoriteCountRepository, FakeServer, FakeCountDao> {
    val repository = FavoriteCountRepository(
        favoriteDao = FakeFavoriteDao(mapOf(owner to refs)),
        countDao = countDao,
        server = server,
        tokens = FakeTokens(token),
        owner = ownerOf(owner),
        now = { 1_000L }
    )
    return Triple(repository, server, countDao)
}

class FavoriteCountRepositoryTest {

    @Test fun `only catalog recipes are sent, the user's own never leave the phone`() = runTest {
        val (repository, server, _) = repo(refs = listOf("s:77", "u:uuid-1", "s:8", "u:uuid-2"))
        repository.refresh()
        assertEquals(listOf(77L, 8L), server.sent)
    }

    @Test fun `an account with no favourites still asks, so it gets the numbers`() = runTest {
        val (repository, server, _) = repo(refs = listOf("u:uuid-1"))
        repository.refresh()
        assertEquals(emptyList<Long>(), server.sent)
        assertEquals(1, server.puts)
    }

    @Test fun `a ref that is neither form is left out instead of being sent as a wrong id`() = runTest {
        val (repository, server, _) = repo(refs = listOf("s:77", "nonsense", "s:", "s:abc", "s:-3", "s:0"))
        repository.refresh()
        assertEquals(listOf(77L), server.sent)
    }

    @Test fun `the counts that come back are stored`() = runTest {
        val (repository, _, countDao) = repo(
            refs = listOf("s:77"),
            answer = FavoriteCountApiResult.Ok(mapOf(77L to 12, 8L to 3))
        )
        val result = repository.refresh()
        assertEquals(FavoriteCountRefresh.Updated(2), result)
        assertEquals(12, countDao.getCount(77L))
        assertEquals(3, countDao.getCount(8L))
        assertEquals(1_000L, countDao.rows.value.first().refreshedAt)
    }

    @Test fun `the server's answer replaces the old numbers, it does not add to them`() = runTest {
        val countDao = FakeCountDao()
        val server = FakeServer(FavoriteCountApiResult.Ok(mapOf(77L to 12, 8L to 3)))
        val (repository, _, _) = repo(refs = listOf("s:77"), countDao = countDao, server = server)
        repository.refresh()
        // Recipe 8 lost its last favourite: it must disappear, not stay at 3.
        server.answer = FavoriteCountApiResult.Ok(mapOf(77L to 13))
        repository.refresh()
        assertEquals(13, countDao.getCount(77L))
        assertEquals(null, countDao.getCount(8L))
    }

    @Test fun `a failed refresh keeps the numbers already stored`() = runTest {
        val countDao = FakeCountDao()
        val server = FakeServer(FavoriteCountApiResult.Ok(mapOf(77L to 12)))
        val (repository, _, _) = repo(refs = listOf("s:77"), countDao = countDao, server = server)
        repository.refresh()
        for (failure in listOf(
            FavoriteCountApiResult.Offline,
            FavoriteCountApiResult.Unauthorized,
            FavoriteCountApiResult.RateLimited,
            FavoriteCountApiResult.ServerUnavailable,
            FavoriteCountApiResult.Failed("whatever")
        )) {
            server.answer = failure
            assertTrue("$failure", repository.refresh() is FavoriteCountRefresh.Failed)
            assertEquals(12, countDao.getCount(77L))
        }
        assertEquals(1, countDao.replaceCalls)   // only the one successful refresh wrote anything
    }

    @Test fun `nobody signed in - nothing is sent at all`() = runTest {
        for (key in listOf(OwnerKeys.SIGNED_OUT, OwnerKeys.UNOWNED)) {
            val (repository, server, _) = repo(refs = listOf("s:77"), owner = key)
            assertEquals(FavoriteCountRefresh.NoAccount, repository.refresh())
            assertEquals(0, server.puts)
        }
    }

    @Test fun `no sign-in token - nothing is sent at all`() = runTest {
        val (repository, server, _) = repo(refs = listOf("s:77"), token = null)
        assertEquals(FavoriteCountRefresh.NoAccount, repository.refresh())
        assertEquals(0, server.puts)
    }

    @Test fun `the count of one recipe can be watched and is null until the server has been asked`() = runTest {
        val (repository, _, _) = repo(refs = listOf("s:77"), answer = FavoriteCountApiResult.Ok(mapOf(77L to 5)))
        assertEquals(null, repository.observeCount(77L).first())
        repository.refresh()
        assertEquals(5, repository.observeCount(77L).first())
        assertEquals(null, repository.observeCount(999L).first())
    }

    @Test fun `clear removes the cached numbers`() = runTest {
        val (repository, _, countDao) = repo(refs = listOf("s:77"), answer = FavoriteCountApiResult.Ok(mapOf(77L to 5)))
        repository.refresh()
        repository.clear()
        assertEquals(emptyList<RecipeFavoriteCount>(), countDao.rows.value)
    }
}

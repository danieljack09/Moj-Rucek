package com.mojrucek.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.mojrucek.app.data.entity.RecipeFavoriteCount
import kotlinx.coroutines.flow.Flow

/**
 * How many people favourited each catalog recipe. Not per account: the same numbers for whoever is
 * signed in, so no read here names an owner.
 */
@Dao
interface FavoriteCountDao {

    /** The number for one server recipe, or null while the phone has not been told yet. */
    @Query("SELECT count FROM recipe_favorite_counts WHERE serverId = :serverId")
    fun observeCount(serverId: Long): Flow<Int?>

    @Query("SELECT * FROM recipe_favorite_counts")
    fun observeAll(): Flow<List<RecipeFavoriteCount>>

    @Query("SELECT count FROM recipe_favorite_counts WHERE serverId = :serverId")
    suspend fun getCount(serverId: Long): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(counts: List<RecipeFavoriteCount>)

    @Query("DELETE FROM recipe_favorite_counts")
    suspend fun clear()

    /**
     * The server's answer is the whole truth, so the old numbers go and the new ones take their place in one
     * step. (Replacing row by row would leave a recipe nobody favourites any more sitting at its old number.)
     */
    @Transaction
    suspend fun replaceAll(counts: List<RecipeFavoriteCount>) {
        clear()
        if (counts.isNotEmpty()) upsertAll(counts)
    }
}

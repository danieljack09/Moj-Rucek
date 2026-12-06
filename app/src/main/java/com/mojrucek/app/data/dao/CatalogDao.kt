package com.mojrucek.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.mojrucek.app.data.entity.CatalogCollection
import com.mojrucek.app.data.entity.CatalogIngredient
import com.mojrucek.app.data.entity.CatalogRecipeCollection
import kotlinx.coroutines.flow.Flow

@Dao
interface CatalogDao {

    @Query("SELECT * FROM catalog_ingredients ORDER BY name COLLATE NOCASE ASC")
    fun observeIngredients(): Flow<List<CatalogIngredient>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertIngredient(ingredient: CatalogIngredient)

    @Query("DELETE FROM catalog_ingredients WHERE serverId = :serverId")
    suspend fun deleteIngredient(serverId: Long)

    @Query("SELECT * FROM catalog_collections ORDER BY sortOrder")
    fun observeCollections(): Flow<List<CatalogCollection>>

    @Query("DELETE FROM catalog_collections")
    suspend fun clearCollections()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCollections(collections: List<CatalogCollection>)

    /** The server ids of the recipes in one group. */
    @Query("SELECT serverId FROM catalog_recipe_collections WHERE collectionKey = :key")
    fun observeServerIdsIn(key: String): Flow<List<Long>>

    @Query("DELETE FROM catalog_recipe_collections WHERE serverId = :serverId")
    suspend fun clearRecipeCollections(serverId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRecipeCollections(links: List<CatalogRecipeCollection>)

    /** How many catalog ingredients are here. Zero means the catalog was never downloaded, or it was lost. */
    @Query("SELECT COUNT(*) FROM catalog_ingredients")
    suspend fun countIngredients(): Int
}

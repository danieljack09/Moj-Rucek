package com.mojrucek.app.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One group of recipes from the server ("Месо", "Посно", ...), shown as a tile on the Recipes screen. Replaced as a whole at every sync. */
@Entity(tableName = "catalog_collections")
data class CatalogCollection(
    @PrimaryKey val collectionKey: String,
    val name: String,
    val subtitle: String?,
    val sortOrder: Int,
    /** Address of the tile's picture on the server ("/cimg/meso-0123456789abcdef.jpg"), or null. */
    val imageUrl: String?
)

/** A server recipe being in a group. A recipe may be in several, so the pair is the key. */
@Entity(tableName = "catalog_recipe_collections", primaryKeys = ["serverId", "collectionKey"], indices = [Index("collectionKey")])
data class CatalogRecipeCollection(
    val serverId: Long,
    val collectionKey: String
)

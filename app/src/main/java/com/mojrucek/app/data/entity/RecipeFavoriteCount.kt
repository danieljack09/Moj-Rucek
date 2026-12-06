package com.mojrucek.app.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * How many people have a CATALOG recipe in their favourites, as the server last told us
 * (`GET`/`PUT /api/favorites`). A number, nothing else: the server never says who, and the app never asks.
 *
 * Kept on the phone only so the number is there straight away, offline included, instead of appearing a
 * moment after every screen opens. It is not the user's data: it is not per account, it is never backed up
 * and it is never part of the sync snapshot — the next refresh simply replaces it.
 *
 * Only recipes from the server are here. A recipe the user wrote themselves exists on this phone alone, so
 * it has no count and the screens show none.
 */
@Entity(tableName = "recipe_favorite_counts")
data class RecipeFavoriteCount(
    /** The recipe's id on the server (the same number on every phone). */
    @PrimaryKey val serverId: Long,
    /** How many accounts have it in favourites; never negative. */
    val count: Int,
    /** When this phone received the number, for debugging a stale-looking count. */
    val refreshedAt: Long = System.currentTimeMillis()
)

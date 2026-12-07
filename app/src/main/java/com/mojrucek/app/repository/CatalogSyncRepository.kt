package com.mojrucek.app.repository

import android.content.Context
import androidx.room.withTransaction
import com.mojrucek.app.data.AppDatabase
import com.mojrucek.app.data.entity.CatalogCollection
import com.mojrucek.app.data.entity.CatalogIngredient
import com.mojrucek.app.data.entity.CatalogRecipeCollection
import com.mojrucek.app.data.entity.IngredientCategory
import com.mojrucek.app.data.entity.Recipe
import com.mojrucek.app.data.entity.RecipeCategory
import com.mojrucek.app.data.entity.RecipeIngredient
import com.mojrucek.app.data.entity.newUuid
import com.mojrucek.app.session.ServerConfig
import com.mojrucek.app.domain.unit.MeasurementUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.net.URL

sealed interface SyncResult {
    data class Success(val ingredients: Int, val recipes: Int) : SyncResult
    data class Failure(val reason: String) : SyncResult
}

/**
 * Pulls the catalog (ingredient list + recipes) from the admin server into Room.
 * The server is the source of truth: whatever it holds is what the app shows.
 * Incremental via `since`; deletions on the server delete here too.
 */
class CatalogSyncRepository(
    context: Context,
    private val database: AppDatabase,
    private val images: RecipeImageCache? = null
) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val catalogDao = database.catalogDao()
    private val recipeDao = database.recipeDao()

    /** The synced ingredient list; empty until the first successful sync. */
    fun observeIngredients(): kotlinx.coroutines.flow.Flow<List<CatalogIngredient>> = catalogDao.observeIngredients()

    /** The recipe groups (the tiles on the Recipes screen); empty until the first sync that brings them. */
    fun observeCollections(): kotlinx.coroutines.flow.Flow<List<CatalogCollection>> = catalogDao.observeCollections()

    /** The server ids of the recipes that are in the group [key]. */
    fun observeServerIdsIn(key: String): kotlinx.coroutines.flow.Flow<List<Long>> = catalogDao.observeServerIdsIn(key)

    /**
     * Downloads the catalog. [full] ignores the remembered marker and asks for everything: the sync the user asks for
     * does that, so a catalog that got out of step with the marker can always be put right from the app.
     *
     * The marker alone is not enough to decide. It is remembered per install and survives signing in or out, an account
     * switch and account deletion, while the rows it describes may be gone; then an incremental answer is empty and the
     * recipes could never come back. So an empty catalog here also asks for everything, whatever the marker says.
     */
    suspend fun sync(full: Boolean = false): SyncResult = withContext(Dispatchers.IO) {
        try {
            val missingLocally = recipeDao.countServerRecipes() == 0 || catalogDao.countIngredients() == 0
            // Recipe groups arrived with a later version of the app: until one sync has brought them, ask for everything once,
            // otherwise the recipes that were already here would never be told which group they are in.
            val groupsNotSeenYet = !prefs.getBoolean(KEY_GROUPS_SEEN, false)
            // The same for the kitchen items ("Исто така ќе ти треба"): the recipes already here learn theirs from one full sync.
            val equipmentNotSeenYet = !prefs.getBoolean(KEY_EQUIPMENT_SEEN, false)
            val since = if (full || missingLocally || groupsNotSeenYet || equipmentNotSeenYet) 0L else prefs.getLong(KEY_SINCE, 0L)
            val body = download("$CATALOG_URL?since=$since")
            val catalog = json.decodeFromString<CatalogResponse>(body)
            apply(catalog)
            // Fetch the new pictures now, so the recipes show them offline too (a failure is simply tried again when one is shown).
            images?.prefetch(
                (catalog.recipes.filter { !it.deleted }.mapNotNull { it.imageUrl } + (catalog.collections?.mapNotNull { it.imageUrl } ?: emptyList()))
                    .map { ServerConfig.BASE_URL + it }
            )
            prefs.edit().putLong(KEY_SINCE, catalog.serverTime).apply {
                if (catalog.collections != null) putBoolean(KEY_GROUPS_SEEN, true)   // an older server says nothing about groups
                if (since == 0L) putBoolean(KEY_EQUIPMENT_SEEN, true)                  // a full answer: every recipe came with its items
            }.apply()
            SyncResult.Success(catalog.ingredients.size, catalog.recipes.size)
        } catch (e: Exception) {
            SyncResult.Failure(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Applies a catalog answer as if it had just been downloaded (used by tests; does not remember a sync time). */
    internal suspend fun applyForTest(body: String) = apply(json.decodeFromString<CatalogResponse>(body))

    private fun download(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.requestMethod = "GET"
            check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun apply(catalog: CatalogResponse) = database.withTransaction {
        // The list of groups always comes whole: what it holds is what the screen shows. (Absent = an older server: leave as it is.)
        catalog.collections?.let { list ->
            catalogDao.clearCollections()
            catalogDao.insertCollections(list.map { CatalogCollection(it.key, it.name, it.subtitle, it.sortOrder, it.imageUrl) })
        }
        for (i in catalog.ingredients) {
            if (i.deleted) {
                catalogDao.deleteIngredient(i.id)
            } else {
                catalogDao.upsertIngredient(
                    CatalogIngredient(
                        serverId = i.id,
                        name = i.name,
                        normalizedName = i.name.trim().lowercase(),
                        category = IngredientCategory.fromStorageName(i.category),
                        defaultUnit = MeasurementUnit.fromStorageName(i.defaultUnit)
                    )
                )
            }
        }

        for (r in catalog.recipes) {
            val existing = recipeDao.findByServerId(r.id)
            if (r.deleted) {
                existing?.let { recipeDao.deleteRecipe(it) }
                catalogDao.clearRecipeCollections(r.id)
                continue
            }
            val recipe = Recipe(
                id = existing?.id ?: 0,
                name = r.name,
                // The description, steps, notes and tags of a server recipe are NOT kept in the recipes table, even if the
                // server still sends them: they exist only while the server has unlocked them (UnlockedRecipeDetail).
                description = null,
                servings = r.servings,
                prepTimeMinutes = r.prepTimeMinutes,
                cookTimeMinutes = r.cookTimeMinutes,
                instructionSteps = emptyList(),
                category = RecipeCategory.fromStorageName(r.category),
                tags = emptyList(),
                notes = null,
                // Kitchen items are public like the ingredients. An older server sends none: keep what is here.
                equipment = r.equipment ?: existing?.equipment ?: emptyList(),
                // A server recipe's picture is the one the server names (or none); it is fetched and kept by RecipeImageCache.
                imageUri = r.imageUrl?.let { PictureFocus.attach(ServerConfig.BASE_URL + it, r.imageFocusX, r.imageFocusY) },
                isFavorite = existing?.isFavorite ?: false,
                isUserCreated = false,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                serverId = r.id,
                uuid = existing?.uuid ?: newUuid()
            )
            val recipeId = if (existing == null) recipeDao.insertRecipe(recipe) else {
                recipeDao.updateRecipe(recipe)
                existing.id
            }
            // Which groups the recipe is in (absent = an older server: leave as it is).
            r.collections?.let { keys ->
                catalogDao.clearRecipeCollections(r.id)
                catalogDao.insertRecipeCollections(keys.distinct().map { CatalogRecipeCollection(r.id, it) })
            }
            recipeDao.replaceIngredients(
                recipeId,
                r.ingredients.mapIndexed { index, line ->
                    RecipeIngredient(
                        recipeId = recipeId,
                        name = line.name,
                        normalizedName = RecipeIngredient.normalize(line.name),
                        quantity = line.quantity,
                        unit = MeasurementUnit.fromStorageName(line.unit),
                        notes = line.notes,
                        sortOrder = index
                    )
                }
            )
        }
    }

    @Serializable
    private data class CatalogResponse(
        val serverTime: Long,
        val ingredients: List<ServerIngredient> = emptyList(),
        val recipes: List<ServerRecipe> = emptyList(),
        /** All the recipe groups, every time; null when the server is an older one that has none. */
        val collections: List<ServerCollection>? = null
    )

    @Serializable
    private data class ServerCollection(
        val key: String,
        val name: String = "",
        val subtitle: String? = null,
        val sortOrder: Int = 0,
        val imageUrl: String? = null
    )

    @Serializable
    private data class ServerIngredient(
        val id: Long,
        val name: String = "",
        val category: String = "",
        val defaultUnit: String = "",
        val deleted: Boolean = false
    )

    @Serializable
    private data class ServerRecipe(
        val id: Long,
        val name: String = "",
        val description: String? = null,
        val servings: Int = 3,
        val prepTimeMinutes: Int = 0,
        val cookTimeMinutes: Int = 0,
        val category: String? = null,
        val tags: List<String> = emptyList(),
        val instructionSteps: List<String> = emptyList(),
        val notes: String? = null,
        val ingredients: List<ServerLine> = emptyList(),
        /** "Исто така ќе ти треба:" kitchen items, no amounts; null from an older server. */
        val equipment: List<String>? = null,
        /** Address of the recipe's picture on the server (e.g. "/img/12-0123456789abcdef.jpg"), or null. */
        val imageUrl: String? = null,
        /** Which point of the picture stays in view when it is cropped: 0 = left/top edge, 0.5 = middle, 1 = right/bottom edge. */
        val imageFocusX: Float? = null,
        val imageFocusY: Float? = null,
        /** The keys of the groups the recipe is in; null from an older server. */
        val collections: List<String>? = null,
        val deleted: Boolean = false
    )

    @Serializable
    private data class ServerLine(
        val name: String,
        val quantity: Double,
        val unit: String,
        val notes: String? = null
    )

    private companion object {
        const val CATALOG_URL = "${ServerConfig.BASE_URL}/api/catalog"
        const val PREFS = "catalog_sync"
        const val KEY_SINCE = "since"
        const val KEY_GROUPS_SEEN = "groups_seen"
        const val KEY_EQUIPMENT_SEEN = "equipment_seen"
    }
}

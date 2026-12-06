package com.mojrucek.app.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Upgrades a realistic version-5 database to version 6: the table for the favourite counts must appear and be
 * empty (the numbers are a cache the server fills at the next start), and nothing else may change — the user's
 * own favourites in particular, which are a different table and really are their data.
 * Uses a throw-away database file, never the app's real data.
 */
@RunWith(AndroidJUnit4::class)
class Migration5To6InstrumentedTest {

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private val dbName = "migration-5-6-test"

    @After fun deleteTestDatabase() {
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName)
    }

    private fun recipe(db: SupportSQLiteDatabase, id: Int, name: String, serverId: Int?, own: Boolean) {
        db.execSQL(
            "INSERT INTO recipes (id, name, description, servings, prepTimeMinutes, cookTimeMinutes, instructionSteps, category, tags, notes, " +
                "imageUri, isFavorite, isUserCreated, createdAt, serverId, updatedAt, ownerUid, uuid, deletedAt, dirty) VALUES " +
                "($id, '$name', NULL, 4, 20, 90, '[]', 'GRAV_I_LEKJA', '[]', NULL, NULL, 0, " +
                "${if (own) 1 else 0}, 1000, ${serverId ?: "NULL"}, 1000, '${if (own) "uid-A" else ""}', 'uuid-$id', NULL, 1)"
        )
    }

    private fun createV5(): SupportSQLiteDatabase {
        val db = helper.createDatabase(dbName, 5)
        recipe(db, 1, "Од сервер", 77, own = false)
        recipe(db, 2, "Мојата мусака", null, own = true)
        db.execSQL("INSERT INTO recipe_favorites VALUES ('uid-A','s:77',5000,NULL,1)")
        db.execSQL("INSERT INTO recipe_favorites VALUES ('uid-A','u:uuid-2',5000,NULL,1)")
        db.execSQL("INSERT INTO catalog_ingredients VALUES (5,'Сол','сол','ZACINI','GRAM')")
        return db
    }

    private fun migrate(): SupportSQLiteDatabase {
        createV5().close()
        return helper.runMigrationsAndValidate(dbName, 6, true, AppDatabase.MIGRATION_5_6)
    }

    private fun SupportSQLiteDatabase.scalar(sql: String): Long = query(sql).use { it.moveToFirst(); it.getLong(0) }

    @Test fun theCountsTableExists_isEmpty_andMatchesTheSchema() {
        // runMigrationsAndValidate throws if the table does not match the exported schema 6.json.
        val db = migrate()
        assertEquals(0L, db.scalar("SELECT COUNT(*) FROM recipe_favorite_counts"))
    }

    @Test fun aNumberCanBeStoredAndReadBack() {
        val db = migrate()
        db.execSQL("INSERT INTO recipe_favorite_counts (serverId, count, refreshedAt) VALUES (77, 12, 9000)")
        assertEquals(12L, db.scalar("SELECT count FROM recipe_favorite_counts WHERE serverId = 77"))
        // The same recipe twice is one row: the server id is the key.
        db.execSQL("INSERT OR REPLACE INTO recipe_favorite_counts (serverId, count, refreshedAt) VALUES (77, 13, 9100)")
        assertEquals(1L, db.scalar("SELECT COUNT(*) FROM recipe_favorite_counts"))
        assertEquals(13L, db.scalar("SELECT count FROM recipe_favorite_counts WHERE serverId = 77"))
    }

    @Test fun theUsersOwnFavouritesAreUntouched() {
        val db = migrate()
        assertEquals(2L, db.scalar("SELECT COUNT(*) FROM recipe_favorites WHERE ownerUid = 'uid-A'"))
        assertEquals(1L, db.scalar("SELECT COUNT(*) FROM recipe_favorites WHERE recipeRef = 's:77'"))
        assertEquals(1L, db.scalar("SELECT COUNT(*) FROM recipe_favorites WHERE recipeRef = 'u:uuid-2'"))
    }

    @Test fun everythingElseSurvives() {
        val db = migrate()
        assertEquals(2L, db.scalar("SELECT COUNT(*) FROM recipes"))
        assertEquals(1L, db.scalar("SELECT COUNT(*) FROM catalog_ingredients"))
    }
}

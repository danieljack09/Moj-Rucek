package com.mojrucek.app.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Version 7 to 8 gives every recipe an empty kitchen-item list; the recipe itself stays. Uses a throw-away database. */
@RunWith(AndroidJUnit4::class)
class Migration7To8InstrumentedTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)
    private val dbName = "migration-7-8-test"
    @After fun cleanUp() { InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName) }

    @Test fun recipesGetAnEmptyList_andKeepTheirData() {
        helper.createDatabase(dbName, 7).apply {
            execSQL(
                "INSERT INTO recipes (id, name, servings, prepTimeMinutes, cookTimeMinutes, instructionSteps, tags, isFavorite, " +
                    "isUserCreated, createdAt, updatedAt, ownerUid, uuid, dirty) VALUES (1, 'Мусака', 4, 10, 40, '[]', '[]', 0, 1, 0, 0, '', 'u-1', 1)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(dbName, 8, true, AppDatabase.MIGRATION_7_8)
        db.query("SELECT name, equipment FROM recipes WHERE id = 1").use {
            it.moveToFirst()
            assertEquals("Мусака", it.getString(0))
            assertEquals("[]", it.getString(1))
        }
    }
}

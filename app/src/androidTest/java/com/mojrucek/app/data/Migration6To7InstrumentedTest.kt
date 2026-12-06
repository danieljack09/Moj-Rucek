package com.mojrucek.app.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Version 6 to 7 adds the two empty group tables; everything that was there stays. Uses a throw-away database. */
@RunWith(AndroidJUnit4::class)
class Migration6To7InstrumentedTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)
    private val dbName = "migration-6-7-test"
    @After fun cleanUp() { InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(dbName) }

    @Test fun groupTablesAppearEmpty_andOldDataSurvives() {
        helper.createDatabase(dbName, 6).apply {
            execSQL("INSERT INTO catalog_ingredients VALUES (5,'Сол','сол','ZACINI','GRAM')")
            close()
        }
        val db = helper.runMigrationsAndValidate(dbName, 7, true, AppDatabase.MIGRATION_6_7)
        fun n(t: String) = db.query("SELECT COUNT(*) FROM $t").use { it.moveToFirst(); it.getLong(0) }
        assertEquals(0L, n("catalog_collections"))
        assertEquals(0L, n("catalog_recipe_collections"))
        assertEquals(1L, n("catalog_ingredients"))
        db.execSQL("INSERT INTO catalog_recipe_collections VALUES (5,'meso')")
        db.execSQL("INSERT INTO catalog_recipe_collections VALUES (5,'posno')")
        assertEquals(2L, n("catalog_recipe_collections"))
    }
}

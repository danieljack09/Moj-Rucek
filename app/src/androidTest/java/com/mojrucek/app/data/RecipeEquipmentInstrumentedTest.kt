package com.mojrucek.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mojrucek.app.repository.CatalogSyncRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** "Исто така ќе ти треба:" kitchen items come with the catalog, are kept as they are, and never become ingredients. */
@RunWith(AndroidJUnit4::class)
class RecipeEquipmentInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var sync: CatalogSyncRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        sync = CatalogSyncRepository(context, db)
    }

    @After fun tearDown() { db.close() }

    /** [equipment] is the JSON value of the field, or null to leave the field out (an older server). */
    private fun catalog(equipment: String?) = """{"serverTime":1,"ingredients":[],"recipes":[{"id":4,"name":"Пастрмка во фолија",
        "servings":2,"ingredients":[{"name":"Пастрмка","quantity":2.0,"unit":"PIECE"}]${equipment?.let { ",\"equipment\":$it" } ?: ""},
        "deleted":false}]}"""

    @Test fun theItemsArrive_andAreNotIngredients() = runBlocking {
        sync.applyForTest(catalog("""["Алуминиумска фолија","Хартија за печење"]"""))
        val r = db.recipeDao().getAllWithIngredientsOnce("").single { it.recipe.serverId == 4L }
        assertEquals(listOf("Алуминиумска фолија", "Хартија за печење"), r.recipe.equipment)
        assertEquals(listOf("Пастрмка"), r.ingredients.map { it.name })
    }

    @Test fun aChangedList_replacesIt_andAnEmptyOneClearsIt() = runBlocking {
        sync.applyForTest(catalog("""["Алуминиумска фолија"]"""))
        sync.applyForTest(catalog("""["Стапчиња за раженчиња"]"""))
        assertEquals(listOf("Стапчиња за раженчиња"), db.recipeDao().findByServerId(4)!!.equipment)
        sync.applyForTest(catalog("[]"))
        assertEquals(emptyList<String>(), db.recipeDao().findByServerId(4)!!.equipment)
    }

    @Test fun anOlderServerThatSendsNoField_keepsWhatIsHere() = runBlocking {
        sync.applyForTest(catalog("""["Алуминиумска фолија"]"""))
        sync.applyForTest(catalog(null))
        assertEquals(listOf("Алуминиумска фолија"), db.recipeDao().findByServerId(4)!!.equipment)
    }
}

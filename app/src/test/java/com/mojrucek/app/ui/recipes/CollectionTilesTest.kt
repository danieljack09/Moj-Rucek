package com.mojrucek.app.ui.recipes

import com.mojrucek.app.data.entity.CatalogCollection
import org.junit.Assert.assertEquals
import org.junit.Test

class CollectionTilesTest {
    private fun group(key: String, order: Int, name: String = key) = CatalogCollection(key, name, "под $name", order, null)

    @Test fun allRecipesIsAlwaysThereAndLast() {
        assertEquals(listOf(ALL_RECIPES_KEY), collectionTiles(emptyList()).map { it.key })
        val tiles = collectionTiles(listOf(group("posno", 2), group("meso", 1)))
        assertEquals(listOf("meso", "posno", ALL_RECIPES_KEY), tiles.map { it.key })
        assertEquals("Сите рецепти", tiles.last().name)
    }

    @Test fun theAllTileTakesItsNamePictureFromTheServer_andStaysLast() {
        val tiles = collectionTiles(listOf(group(ALL_RECIPES_KEY, 9, "Целата збирка").copy(imageUrl = "/cimg/all-0123456789abcdef.jpg"), group("meso", 1)))
        assertEquals(listOf("meso", ALL_RECIPES_KEY), tiles.map { it.key })
        assertEquals("Целата збирка", tiles.last().name)
        assertEquals("/cimg/all-0123456789abcdef.jpg", tiles.last().imageUrl)
    }

    @Test fun nameSubtitleAndPictureComeFromTheGroup() {
        val tile = collectionTiles(listOf(CatalogCollection("riba", "Риба", "Свежо", 3, "/cimg/riba-0123456789abcdef.jpg"))).first()
        assertEquals(CollectionTileUi("riba", "Риба", "Свежо", "/cimg/riba-0123456789abcdef.jpg"), tile)
    }
}

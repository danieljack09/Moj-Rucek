package com.mojrucek.app.ui.recipes

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Restaurant
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mojrucek.app.data.entity.CatalogCollection
import com.mojrucek.app.repository.CatalogSyncRepository
import com.mojrucek.app.session.ServerConfig
import com.mojrucek.app.ui.components.AppFab
import com.mojrucek.app.ui.components.OutlinePillButton
import com.mojrucek.app.ui.components.ScreenHeader
import com.mojrucek.app.ui.components.tabListBottomPadding
import com.mojrucek.app.ui.theme.MojRucekTheme
import com.mojrucek.app.ui.theme.Spacing
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The key that opens the whole recipe list instead of one group. */
const val ALL_RECIPES_KEY = "all"

/** One tile of the Recipes screen. */
data class CollectionTileUi(val key: String, val name: String, val subtitle: String?, val imageUrl: String?)

/** What the tiles are: the groups from the server in their order, then "Сите рецепти" which is always there. */
fun collectionTiles(groups: List<CatalogCollection>): List<CollectionTileUi> {
    // The server sends the "all recipes" tile like a group (so its name and picture can be set in the admin); an older server does not, then the plain one is used.
    val all = groups.firstOrNull { it.collectionKey == ALL_RECIPES_KEY }
    return groups.filter { it.collectionKey != ALL_RECIPES_KEY }.sortedBy { it.sortOrder }
        .map { CollectionTileUi(it.collectionKey, it.name, it.subtitle, it.imageUrl) } +
        CollectionTileUi(ALL_RECIPES_KEY, all?.name ?: "Сите рецепти", if (all != null) all.subtitle else "Целата колекција на рецепти.", all?.imageUrl)
}

class RecipeCollectionsViewModel(catalog: CatalogSyncRepository) : ViewModel() {
    val tiles: StateFlow<List<CollectionTileUi>> =
        catalog.observeCollections().map { collectionTiles(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), collectionTiles(emptyList()))
}

/** What opens when the Recipes tab is tapped: the groups (Месо, Посно, ...) as pictures, and "Сите рецепти". */
@Composable
fun RecipeCollectionsScreen(
    viewModel: RecipeCollectionsViewModel,
    onOpen: (String) -> Unit,
    onAddRecipe: () -> Unit,
    onSuggestRecipe: () -> Unit
) {
    val tiles by viewModel.tiles.collectAsState()
    Scaffold(floatingActionButton = { AppFab(onClick = onAddRecipe, contentDescription = "Нов рецепт") }) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            ScreenHeader(title = "Рецепти", modifier = Modifier.padding(horizontal = Spacing.screenHorizontal))
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = Spacing.screenHorizontal, top = 8.dp, end = Spacing.screenHorizontal,
                    bottom = tabListBottomPadding(padding, withFab = true)
                ),
                horizontalArrangement = Arrangement.spacedBy(Spacing.betweenCards),
                verticalArrangement = Arrangement.spacedBy(Spacing.betweenSections)
            ) {
                items(tiles, key = { it.key }) { tile -> CollectionTile(tile, onClick = { onOpen(tile.key) }) }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinePillButton("Предложи рецепт", onClick = onSuggestRecipe, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun CollectionTile(tile: CollectionTileUi, onClick: () -> Unit) {
    val photo = rememberAssetPhoto(tile.imageUrl?.let { ServerConfig.BASE_URL + it })
    Column(Modifier.clickable(role = Role.Button, onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.35f).clip(MaterialTheme.shapes.large).background(MojRucekTheme.colors.greenContainer),
            contentAlignment = Alignment.Center
        ) {
            if (photo != null) {
                Image(photo, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Outlined.Restaurant, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            tile.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }
        )
        tile.subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

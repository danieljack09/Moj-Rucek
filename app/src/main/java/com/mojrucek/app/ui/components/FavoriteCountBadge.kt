package com.mojrucek.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.mojrucek.app.domain.text.MkPlural
import com.mojrucek.app.ui.theme.MojRucekTheme

/**
 * How many people have this recipe in favourites, as a small pill meant to sit next to the heart button
 * (same 40dp height and greenContainer fill as [CircleIconButton], so the row stays one shape).
 *
 * A number only: who favourited a recipe is never known to the app. Shows nothing at all for 0 or for a
 * recipe with no number yet — an empty space reads better than a lonely "0" that may simply be unknown.
 *
 * Four digits and up are shortened ("1.2к"), so a popular recipe cannot push the buttons off the screen.
 */
@Composable
fun FavoriteCountBadge(
    count: Int?,
    modifier: Modifier = Modifier,
    containerColor: Color = MojRucekTheme.colors.greenContainer,
    contentColor: Color = MojRucekTheme.colors.darkOlive
) {
    if (count == null || count <= 0) return
    val spoken = "${MkPlural.people(count)} го имаат ова во омилени"
    Box(
        modifier = modifier
            .height(40.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .height(28.dp)
                .defaultMinSize(minWidth = 40.dp)
                .background(containerColor, CircleShape)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
        ) {
            Icon(
                Icons.Filled.Favorite,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.height(12.dp)
            )
            Text(
                shortCount(count),
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

/** 0–999 as they are; from a thousand up one decimal and "к" (1.2к), from a million "м". */
internal fun shortCount(count: Int): String = when {
    count < 1_000 -> count.toString()
    count < 1_000_000 -> shortened(count / 1_000.0, "к")
    else -> shortened(count / 1_000_000.0, "м")
}

private fun shortened(value: Double, suffix: String): String {
    val rounded = (value * 10).toInt() / 10.0            // one decimal, always rounded down: never claims more
    val text = if (rounded >= 10 || rounded % 1.0 == 0.0) rounded.toInt().toString()
    else rounded.toString().replace('.', ',')            // Macedonian writes the decimal with a comma
    return text + suffix
}

@Preview
@Composable
private fun FavoriteCountBadgePreview() {
    PreviewSurface {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FavoriteCountBadge(count = 1)
            FavoriteCountBadge(count = 42)
            FavoriteCountBadge(count = 1234)
            FavoriteCountBadge(count = 0)        // shows nothing
            FavoriteCountBadge(count = null)     // shows nothing
        }
    }
}

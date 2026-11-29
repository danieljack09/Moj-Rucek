package com.mojrucek.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mojrucek.app.ui.theme.MojRucekTheme

/**
 * Spec item 3: a 40dp greenContainer circle with a 20dp darkOlive icon, centred
 * in a 48dp touch target. [containerColor] and [iconTint] can be overridden, e.g.
 * a background-coloured circle over a recipe image well, or an accent heart.
 */
@Composable
fun CircleIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MojRucekTheme.colors.greenContainer,
    iconTint: Color = MojRucekTheme.colors.darkOlive,
    circleSize: Dp = 40.dp,
    /** A soft ring that keeps spreading out from the button, to draw the eye (off when the phone has animations switched off). */
    pulse: Boolean = false
) {
    val interactionSource = remember { MutableInteractionSource() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val motionAllowed = remember {
        android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
    val pulsing = pulse && motionAllowed && enabled
    val accent = MaterialTheme.colorScheme.primary
    val phase = if (pulsing) {
        androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.tween(2000, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                androidx.compose.animation.core.RepeatMode.Restart
            ),
            label = "pulsePhase"
        ).value
    } else 0f
    Box(
        modifier = modifier
            .size(48.dp)
            .drawBehind {
                if (pulsing) {
                    val base = circleSize.toPx() / 2f
                    for (offset in listOf(0f, 0.5f)) {        // two rings, half a turn apart
                        val p = (phase + offset) % 1f
                        drawCircle(
                            color = accent.copy(alpha = 0.5f * (1f - p)),
                            radius = base + base * 0.75f * p,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx())
                        )
                    }
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(circleSize)
                .clip(CircleShape)
                .background(containerColor)
                .indication(interactionSource, ripple()),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = contentDescription,
                tint = if (!enabled) iconTint.copy(alpha = 0.38f) else if (pulsing) accent else iconTint,
                modifier = Modifier.size(circleSize / 2)
            )
        }
    }
}

@LightDarkPreviews
@Composable
private fun CircleIconButtonPreview() {
    PreviewSurface {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CircleIconButton(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Назад", onClick = {})
            CircleIconButton(Icons.Outlined.Add, contentDescription = "Додади", onClick = {})
            CircleIconButton(Icons.Outlined.Settings, contentDescription = "Поставки", onClick = {})
            CircleIconButton(Icons.Outlined.Settings, contentDescription = "Поставки", onClick = {}, enabled = false)
        }
    }
}

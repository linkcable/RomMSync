package com.rommsync.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * Controller/D-pad focus treatment: a bright 2dp ring plus a subtle zoom on the focused item.
 * Touch users never see it (focus only moves via keys), so it costs nothing on touch.
 *
 * Pass the same [interactionSource] to the clickable/Card so focus state is shared.
 */
fun Modifier.dpadFocusRing(
    interactionSource: MutableInteractionSource,
    shape: Shape = RoundedCornerShape(20.dp),
    scaleFocused: Float = 1.03f,
): Modifier = composed {
    val focused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) scaleFocused else 1f, label = "focusScale")
    val ring = MaterialTheme.colorScheme.primary
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .border(width = if (focused) 2.dp else 0.dp, color = if (focused) ring else Color.Transparent, shape = shape)
}

@Composable
fun rememberFocusSource() = remember { MutableInteractionSource() }

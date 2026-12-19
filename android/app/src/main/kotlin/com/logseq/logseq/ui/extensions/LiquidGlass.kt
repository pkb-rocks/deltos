package com.logseq.logseq.ui.extensions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Flat e-paper chrome surface: opaque high-contrast fill with a crisp 1 dp outline.
 * Backdrop blur capture (Haze) and drop shadows are intentionally disabled on Android
 * to avoid ghosting and unnecessary offscreen passes on e-paper displays.
 */
@Composable
fun Modifier.logseqLiquidGlass(
    shape: RoundedCornerShape,
    @Suppress("UNUSED_PARAMETER") elevation: Dp = 0.dp,
    showOutline: Boolean = true,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val outline = if (showOutline) {
        Modifier.border(1.dp, colors.onSurface.copy(alpha = 0.24f), shape)
    } else {
        Modifier
    }
    return this
        .clip(shape)
        .background(colors.surfaceContainerLowest, shape)
        .then(outline)
}

@Composable
fun LogseqLiquidGlassSurface(
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.logseqLiquidGlass(shape, elevation), content = content)
}

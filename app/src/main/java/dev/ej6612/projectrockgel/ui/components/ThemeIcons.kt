package dev.ej6612.projectrockgel.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * Animated sun and moon icons for the Light and Dark theme buttons on the
 * Profile screen (SRS 6.2.1).
 *
 * Each icon plays a short animation when its button is selected, and is
 * still otherwise. The animation starts and ends on the same picture, so
 * nothing jumps when it begins or ends. Compose follows the phone's
 * "animation scale" setting, so with animations turned off (an
 * accessibility option) the icons simply don't move.
 *
 * Both are decorative: the button's text says what it is.
 */

private const val ANIMATION_MS = 700
private val DEFAULT_SIZE = 18.dp // the size Material uses for segmented button icons

/**
 * How far through the animation the icon is, from 0 to 1, and 1 at rest.
 * It plays when [selected] turns true, not when the screen first opens.
 */
@Composable
private fun selectionProgress(selected: Boolean): Float {
    val progress = remember { Animatable(1f) }
    var wasSelected by remember { mutableStateOf(selected) }
    LaunchedEffect(selected) {
        if (selected && !wasSelected) {
            // 0 looks the same as 1, so restarting isn't visible.
            progress.snapTo(0f)
            progress.animateTo(1f, tween(ANIMATION_MS, easing = FastOutSlowInEasing))
        }
        wasSelected = selected
    }
    return progress.value
}

/**
 * A sun. When selected, its rays turn an eighth of a circle while drawing
 * in and back out, and its centre swells a little.
 */
@Composable
fun AnimatedSunIcon(
    selected: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = DEFAULT_SIZE,
    color: Color = LocalContentColor.current
) {
    val progress = selectionProgress(selected)
    Canvas(modifier.size(size)) {
        val radius = this.size.minDimension / 2
        // 0 at rest, 1 halfway through: for changes that go and come back.
        val swing = sin(PI * progress).toFloat()

        drawCircle(color, radius = radius * 0.3f * (1 + 0.2f * swing))

        val stroke = radius * 0.16f
        val inner = radius * 0.5f
        val rayLength = radius * 0.36f * (1 - 0.5f * swing)
        // Eight rays a 45° turn apart, so turning by 45° ends where it began.
        rotate(45f * progress) {
            repeat(8) { i ->
                val angle = i * PI / 4
                val dx = cos(angle).toFloat()
                val dy = sin(angle).toFloat()
                drawLine(
                    color,
                    start = center + Offset(dx, dy) * inner,
                    end = center + Offset(dx, dy) * (inner + rayLength),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}

/**
 * A crescent moon. When selected, it rocks and swells a little, and two
 * small stars twinkle beside it.
 */
@Composable
fun AnimatedMoonIcon(
    selected: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = DEFAULT_SIZE,
    color: Color = LocalContentColor.current
) {
    val progress = selectionProgress(selected)
    Canvas(
        modifier
            .size(size)
            // Drawn on its own layer, so clearing the shadow below cuts
            // only the moon and not what is behind the button.
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    ) {
        val radius = this.size.minDimension / 2
        val swing = sin(PI * progress).toFloat()

        rotate(-20f * swing) {
            val moonRadius = radius * 0.72f * (1 + 0.1f * swing)
            val moonCentre = center + Offset(-radius * 0.08f, radius * 0.08f)
            drawCircle(color, radius = moonRadius, center = moonCentre)
            // The shadow that cuts the crescent out of the full circle.
            val shadowOffset = moonRadius * 0.55f
            drawCircle(
                Color.Black,
                radius = moonRadius * 0.82f,
                center = moonCentre + Offset(shadowOffset, -shadowOffset),
                blendMode = BlendMode.Clear
            )
        }

        // Stars, only while the animation plays.
        if (swing > 0f) {
            val star = color.copy(alpha = color.alpha * swing)
            drawCircle(
                star,
                radius = radius * 0.12f * swing,
                center = center + Offset(radius * 0.62f, -radius * 0.55f)
            )
            drawCircle(
                star,
                radius = radius * 0.08f * swing,
                center = center + Offset(radius * 0.85f, -radius * 0.2f)
            )
        }
    }
}

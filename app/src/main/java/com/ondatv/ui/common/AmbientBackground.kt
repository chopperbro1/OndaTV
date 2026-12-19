package com.ondatv.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaBackground

/**
 * The app backdrop: a near-black fill lit from the top left.
 *
 * OndaTV's own treatment: a soft glow in the accent colour — or, in the
 * guide, the focused channel's logo colour — rising from the top-left corner
 * where the screen's navigation and titles sit, darkened towards the bottom
 * so the content stays legible. Drawn with gradients rather than a runtime
 * blur, so it costs nothing per frame.
 *
 * The constants are laid out on a 1920-wide 16:9 design canvas and scaled to
 * whatever the panel actually is, so the glow lands in the same place on a
 * 1080p set as on a 4K one.
 *
 * [tint] is the logo colour of the focused channel where there is one, and
 * null elsewhere, which paints the accent. It crossfades over 0.5s, keyed on
 * the colour.
 */
@Composable
fun AmbientBackground(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val glowTint by animateColorAsState(
        targetValue = tint ?: OndaAccent,
        animationSpec = tween(durationMillis = 500),
        label = "ambientGlow",
    )

    Box(modifier.clipToBounds()) {
        // The same drawing as [ambientBackground]; it used to be a second copy
        // here, without that one's guard against a zero-width first frame,
        // where a gradient of radius zero is rejected outright.
        Canvas(Modifier.fillMaxSize()) { drawAmbient(glowTint) }
        content()
    }
}

/** Width of the design canvas the constants below are laid out on. */
private const val CANVAS_WIDTH = 1920f

/** Centre of the glow, towards the top-left corner. */
private const val GLOW_CENTER_X = 420f
private const val GLOW_CENTER_Y = 180f

/**
 * The glow's bounding ellipse — wide and a little flattened, so the light
 * spreads along the top edge before it reaches the content below.
 */
private const val GLOW_WIDTH = 1700f
private const val GLOW_HEIGHT = 1400f

/** Peak strength of the glow. */
private const val GLOW_OPACITY = 0.42f

/**
 * Strength by distance from the centre: a bright core that fades gradually,
 * then drops away quickly at the rim so the glow has no visible edge.
 */
private val GLOW_FALLOFF: List<Pair<Float, Float>> = listOf(
    1f to 0f,
    0.98f to 0.22f,
    0.85f to 0.42f,
    0.62f to 0.58f,
    0.38f to 0.72f,
    0.15f to 0.85f,
    0f to 1f,
)

/**
 * The same backdrop as a modifier, for a screen that already has its own
 * layout root and only wants the fill replaced.
 *
 * Drawn behind the content rather than wrapped around it, so adding it to a
 * screen is a one-line change and cannot disturb that screen's focus tree.
 */
fun Modifier.ambientBackground(tint: Color? = null): Modifier =
    drawBehind { drawAmbient(tint ?: OndaAccent) }

/** The shared drawing, so the composable and the modifier cannot diverge. */
private fun DrawScope.drawAmbient(tint: Color) {
    drawRect(OndaBackground)

    // The design canvas is 1920 wide; everything below is in its
    // coordinates, multiplied by this.
    val s = size.width / CANVAS_WIDTH
    val cx = GLOW_CENTER_X * s
    val cy = GLOW_CENTER_Y * s
    // GLOW_WIDTH x GLOW_HEIGHT is the ellipse's full extent; the gradient
    // runs from the centre to its edge, so the radii are half of each.
    val rx = (GLOW_WIDTH / 2f) * s
    val ry = (GLOW_HEIGHT / 2f) * s
    if (rx <= 0f || ry <= 0f) return

    val stops = GLOW_FALLOFF.map { (strength, location) ->
        location to tint.copy(alpha = GLOW_OPACITY * strength)
    }.toTypedArray()

    // Compose has no elliptical gradient, so the circular one is drawn in a
    // space squashed vertically about the glow's centre.
    withTransform({ scale(scaleX = 1f, scaleY = ry / rx, pivot = Offset(cx, cy)) }) {
        drawCircle(
            brush = Brush.radialGradient(
                colorStops = stops,
                center = Offset(cx, cy),
                radius = rx,
            ),
            radius = rx,
            center = Offset(cx, cy),
        )
    }

    drawRect(
        Brush.verticalGradient(
            colorStops = arrayOf(
                0f to OndaBackground.copy(alpha = 0.10f),
                0.45f to OndaBackground.copy(alpha = 0.65f),
                0.75f to OndaBackground.copy(alpha = 0.92f),
                1f to OndaBackground,
            )
        )
    )
}

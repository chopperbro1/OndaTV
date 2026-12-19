package com.ondatv.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaFocusRing
import com.ondatv.ui.theme.OndaHairline
import com.ondatv.ui.theme.OndaRadius

/**
 * Makes a composable a focusable, clickable card.
 *
 * On a TV there is no pointer, so this bundles the things every card needs
 * and that are easy to get subtly wrong on their own:
 *
 *  - [clickable] with no indication — Compose maps DPAD_CENTER and Enter to a
 *    click on the focused element, and the default ripple is a touch idiom
 *    that looks wrong on a ten-foot interface. `clickable` is itself the
 *    card's focus target (focusable whenever the device is not in touch
 *    mode, which a D-pad device never is), so no separate `focusable` is
 *    added: a second, nested focus target would be what the D-pad lands on,
 *    and the highlight below would then never see `isFocused`;
 *  - [onFocusChanged], placed before `clickable` so it observes exactly that
 *    focus target and the card can draw its own highlight.
 */
fun Modifier.focusableCard(
    onFocusChanged: (Boolean) -> Unit,
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = this
    .onFocusChanged { onFocusChanged(it.isFocused) }
    .clickable(
        interactionSource = null,
        indication = null,
        enabled = enabled,
        onClick = onClick,
    )

/**
 * The focus ring.
 *
 * Two device-pixel-independent points wide: a 1.dp border disappears on a
 * 1080p panel viewed from across a room, which is the whole failure mode this
 * is meant to prevent.
 */
@Composable
fun Modifier.focusBorder(color: Color, radius: Int = 10): Modifier =
    border(width = OndaFocus.ringWidth, color = color, shape = RoundedCornerShape(radius.dp))

/** Subtle 1dp hairline border used on resting cards, inputs and grouped panels. */
fun Modifier.hairlineBorder(
    color: Color = OndaHairline,
    shape: Shape = RoundedCornerShape(OndaRadius.lg),
): Modifier = border(width = OndaFocus.hairlineWidth, color = color, shape = shape)

/**
 * Animated focus ring over an optional resting hairline border.
 *
 * Keeping the hairline at 1dp and cross-fading the 2dp ring on top avoids
 * any layout or subpixel stroke jump while giving every focusable surface the
 * same crisp, smooth transition.
 */
@Composable
fun Modifier.focusRing(
    focused: Boolean,
    shape: Shape = RoundedCornerShape(OndaRadius.lg),
    restingColor: Color = OndaHairline,
    focusedColor: Color = OndaFocusRing,
): Modifier {
    val ringColorState = animateColorAsState(
        targetValue = if (focused) focusedColor else Color.Transparent,
        animationSpec = tween(durationMillis = OndaFocus.durationMillis),
        label = "focusRing",
    )
    return this.drawWithContent {
        drawContent()
        if (restingColor != Color.Transparent) {
            val strokePx = OndaFocus.hairlineWidth.toPx()
            val w = size.width - strokePx
            val h = size.height - strokePx
            if (w > 0f && h > 0f) {
                val inset = strokePx / 2f
                val outline = shape.createOutline(Size(w, h), layoutDirection, this)
                translate(inset, inset) {
                    drawOutline(
                        outline = outline,
                        color = restingColor,
                        style = Stroke(width = strokePx),
                    )
                }
            }
        }
        val ringColor = ringColorState.value
        if (ringColor.alpha > 0f) {
            val strokePx = OndaFocus.ringWidth.toPx()
            val w = size.width - strokePx
            val h = size.height - strokePx
            if (w > 0f && h > 0f) {
                val inset = strokePx / 2f
                val outline = shape.createOutline(Size(w, h), layoutDirection, this)
                translate(inset, inset) {
                    drawOutline(
                        outline = outline,
                        color = ringColor,
                        style = Stroke(width = strokePx),
                    )
                }
            }
        }
    }
}

/**
 * Lets the D-pad leave a text field.
 *
 * `BasicTextField` handles DPAD_UP and DPAD_DOWN itself, to move the caret
 * between lines. On a phone that is invisible — a touch user taps the next
 * field — but on a TV the D-pad is the only way to move, so focus enters the
 * first field and never comes out: the remaining fields and the submit button
 * become unreachable and the screen cannot be completed at all.
 *
 * Up and down are therefore intercepted before the field sees them and turned
 * into focus moves. This is a preview handler because the field consumes the
 * event in its own key handler, so an ordinary `onKeyEvent` would run too
 * late. Left and right are deliberately left alone: those move the caret
 * within the line, which is what a single-line field should do.
 *
 * `moveFocus` returns false when there is nothing in that direction; the event
 * is then reported unhandled so the system can act on it (scroll, or leave the
 * screen) rather than being silently swallowed.
 */
@Composable
fun Modifier.dpadFieldEscape(): Modifier {
    val focusManager = LocalFocusManager.current
    return onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
            else -> false
        }
    }
}

/**
 * Takes focus as soon as this element first appears.
 *
 * A screen that opens with nothing focused looks broken on a TV: key events
 * are delivered to the focused element, so until the viewer happens to press
 * a direction key and seed focus, OK does nothing at all and the app reads as
 * frozen. Every screen needs some element to claim focus on arrival, and it
 * should be the one the viewer most likely wants — the Play button, not the
 * first thing in layout order.
 *
 * [key] re-requests when it changes, for content that arrives after the first
 * composition.
 */
@Composable
fun Modifier.autoFocus(key: Any? = Unit): Modifier {
    val requester = remember { FocusRequester() }
    LaunchedEffect(key) {
        // Can throw if the node is not attached yet or has already gone.
        runCatching { requester.requestFocus() }
    }
    return focusRequester(requester)
}

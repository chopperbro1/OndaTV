package com.ondatv.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.focusable
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.focus.onFocusChanged
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaGlass
import com.ondatv.ui.theme.OndaInk
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaMetrics
import com.ondatv.ui.theme.OndaOnSurface
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceVariant

/**
 * The card focus lift.
 *
 * Cards do not take a border or change colour on focus: they scale up
 * and drop a shadow, and that is all. Artwork carries enough colour of its
 * own; a border on top of it competes with the picture.
 */
@Composable
fun focusScale(focused: Boolean, scale: Float = OndaFocus.cardScale): Float {
    val value by animateFloatAsState(
        targetValue = if (focused) scale else 1f,
        animationSpec = tween(durationMillis = OndaFocus.durationMillis),
        label = "focusScale",
    )
    return value
}

/**
 * The lift itself: scale outside, shadow inside.
 *
 * The order matters. Drawing the shadow inside the scale means it is
 * rendered once and then scaled with the layer, rather than re-blurred on
 * every frame of the focus animation. In a Compose chain the outer modifier
 * comes first, so `scale` leads and the shadow is drawn inside it.
 */
@Composable
fun Modifier.focusLift(
    focused: Boolean,
    scale: Float = OndaFocus.cardScale,
    elevation: androidx.compose.ui.unit.Dp = OndaFocus.cardShadow,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(OndaMetrics.cornerRadius),
): Modifier = this
    .scale(focusScale(focused, scale))
    .shadow(
        elevation = if (focused) elevation else 0.dp,
        shape = shape,
        clip = false,
    )

/**
 * The scale half of the lift, for a card whose shadow belongs to its artwork.
 *
 * Compose shadows the *shape* it is handed, not the rendered silhouette, so
 * a shadow on the whole card — image and caption together — paints a dark
 * slab behind the transparent caption. The card therefore scales as a unit
 * and the shadow is attached to the opaque artwork alone.
 */
@Composable
fun Modifier.focusLiftScaleOnly(focused: Boolean, scale: Float = OndaFocus.cardScale): Modifier =
    this.scale(focusScale(focused, scale))

/** The artwork-only shadow that completes [focusLiftScaleOnly]. */

fun Modifier.artworkShadow(
    focused: Boolean,
    elevation: androidx.compose.ui.unit.Dp = OndaFocus.cardShadow,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(OndaMetrics.cornerRadius),
): Modifier = this.shadow(
    elevation = if (focused) elevation else 0.dp,
    shape = shape,
    clip = false,
)

/**
 * A glass button.
 *
 * The focus idiom for anything that is not a card: resting, a translucent
 * wash over the backdrop; focused, a **solid white fill with black text**.
 * Not an accent-coloured highlight — white is the strongest contrast against
 * the dark backdrop, and keeping the accent out of focus states leaves it
 * free to mark selection and live content.
 */
@Composable
fun GlassButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillWidth: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(OndaMetrics.cornerRadius)
    val background by animateColorAsState(
        targetValue = if (focused) Color.White else OndaGlass,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "glassFill",
    )
    val foreground by animateColorAsState(
        targetValue = if (focused) Color.Black else OndaOnSurface,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "glassText",
    )

    Box(
        modifier
            .focusLift(focused, OndaFocus.buttonScale, OndaFocus.buttonShadow, shape)
            .height(OndaMetrics.buttonHeight)
            .let { if (fillWidth) it.fillMaxWidth() else it.defaultMinSize(minWidth = 96.dp) }
            .clip(shape)
            .background(background)
            .focusableCard(
                onFocusChanged = { focused = it },
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            color = if (enabled) foreground else foreground.copy(alpha = 0.4f),
            maxLines = 1,
        )
    }
}

/** A poster tile: 2:3 artwork with the title beneath. */
@Composable
fun PosterCard(
    title: String,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    progress: Float? = null,
    rating: Double? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(OndaMetrics.cornerRadius)

    Column(
        modifier = modifier
            .width(OndaMetrics.posterWidth)
            .focusLiftScaleOnly(focused, OndaFocus.cardScale)
            .focusableCard(
                onFocusChanged = { focused = it },
                onClick = onClick,
            )
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .artworkShadow(focused, OndaFocus.cardShadow, shape)
                .clip(shape)
                .background(OndaSurfaceVariant)
        ) {
            ArtworkImage(
                url = imageUrl,
                contentDescription = title,
                modifier = Modifier.fillMaxSize(),
            )
            // The rating sits on the artwork rather than in the caption so the
            // row can be scanned by eye without reading any of it.
            if (rating != null && rating > 0.0) {
                RatingPill(
                    rating = rating,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp),
                )
            }
            if (progress != null && progress > 0f) {
                ProgressStripe(
                    progress = progress,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        // Enough air that the label's ascenders clear the focus scale of the
        // artwork above it, without detaching the label from its card.
        Spacer(Modifier.height(9.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = OndaOnSurface,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = OndaOnSurfaceMuted,
            )
        }
    }
}

/**
 * A score, as a pill over artwork.
 *
 * Dark and translucent rather than accent-coloured: it has to stay legible
 * over a poster whose top-right corner could be any colour at all, and an
 * accent fill competes with the focus ring for attention.
 */
@Composable
fun RatingPill(rating: Double, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.66f))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = null,
            tint = OndaAccent,
            modifier = Modifier.size(9.dp),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            // One decimal: providers send everything from "7" to
            // "7.8000000000000007", and the extra digits are noise.
            text = "%.1f".format(rating),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/**
 * A channel tile: the 16:9 card, logo-forward, with the current
 * programme underneath.
 */
@Composable
fun ChannelCard(
    name: String,
    logoUrl: String?,
    modifier: Modifier = Modifier,
    channelNumber: Int? = null,
    nowTitle: String? = null,
    nowProgress: Float? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(OndaMetrics.cornerRadius)

    Column(
        modifier = modifier
            .width(OndaMetrics.episodeWidth)
            // 1.06 rather than 1.08: the larger cards use the gentler lift.
            .focusLiftScaleOnly(focused, OndaFocus.largeCardScale)
            .focusableCard(
                onFocusChanged = { focused = it },
                onClick = onClick,
            )
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(OndaMetrics.episodeStillHeight)
                .artworkShadow(focused, OndaFocus.cardShadow, shape)
                .clip(shape)
                .background(OndaSurface)
        ) {
            // A channel logo is usually a transparent PNG with its own padding,
            // so it is fitted rather than cropped — cropping decapitates them.
            ArtworkImage(
                url = logoUrl,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                fallback = {
                    Text(
                        text = name.take(2).uppercase(),
                        style = MaterialTheme.typography.headlineSmall,
                        color = OndaOnSurfaceMuted,
                    )
                },
            )
            if (channelNumber != null) {
                Text(
                    text = channelNumber.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = OndaOnSurfaceMuted,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp),
                )
            }
            if (nowProgress != null) {
                ProgressStripe(
                    progress = nowProgress,
                    color = OndaLive,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = OndaOnSurface,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            // An em dash rather than an empty string keeps the row heights
            // equal, so focus moving along a row does not make it jitter.
            text = nowTitle ?: "—",
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = OndaOnSurfaceMuted,
        )
    }
}

/** A thin progress bar, used for watch progress and for the live programme. */
@Composable
fun ProgressStripe(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(3.dp)
            .background(Color.Black.copy(alpha = 0.55f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(3.dp)
                .background(color)
        )
    }
}

/**
 * Artwork with a graceful empty state.
 *
 * Provider artwork URLs are frequently dead, so a failure has to look
 * deliberate rather than like a broken screen. [fallback] draws in place of
 * the image on error or when there is no URL at all.
 */
@Composable
fun ArtworkImage(
    url: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    fallback: (@Composable () -> Unit)? = null,
) {
    var failed by remember(url) { mutableStateOf(false) }

    if (url.isNullOrBlank() || failed) {
        Box(
            // `Color.white.opacity(0.08)` is the empty well cards use.
            modifier.background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            if (fallback != null) {
                fallback()
            } else {
                Text(
                    text = contentDescription?.take(1)?.uppercase().orEmpty(),
                    style = MaterialTheme.typography.headlineSmall,
                    color = OndaOnSurfaceMuted,
                    textAlign = TextAlign.Center,
                )
            }
        }
        return
    }

    AsyncImage(
        model = url,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
        onError = { failed = true },
    )
}

/**
 * Section heading above a rail.
 *
 * Section labels are small, uppercase and semibold with a wide tracking,
 * so they read as signposts rather than competing with card titles.
 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = OndaOnSurfaceMuted,
        letterSpacing = androidx.compose.ui.unit.TextUnit(
            1.2f,
            androidx.compose.ui.unit.TextUnitType.Sp,
        ),
        modifier = modifier.padding(bottom = 10.dp),
    )
}

/** A centred message for an empty or failed state. */
@Composable
fun StatusMessage(
    text: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.headlineSmall,
            color = OndaOnSurface,
            textAlign = TextAlign.Center,
        )
        if (detail != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyLarge,
                color = OndaOnSurfaceMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(OndaMetrics.contentMaxWidth),
            )
        }
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            action()
        }
    }
}

/** A small "LIVE" badge. */
@Composable
fun LiveBadge(modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(4.dp))
            .background(OndaLive)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(5.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = "LIVE",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
        )
    }
}

/** Kept for call sites that size a grid cell; the poster width. */
val POSTER_WIDTH = OndaMetrics.posterWidth
val CHANNEL_WIDTH = OndaMetrics.episodeWidth

/** Dark text for anything drawn on a focused white surface. */
val OnFocusFill = OndaInk

/**
 * Builds a card's caption from whatever facts exist, dropping the rest.
 *
 * Providers fill these fields unevenly — a title may have a year and no
 * genre, or neither — so the caption is assembled rather than templated;
 * a template leaves "2024 · " or a bare separator on screen.
 */
fun cardMeta(vararg parts: String?): String? =
    parts.mapNotNull { part -> part?.trim()?.takeIf { it.isNotEmpty() } }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(" · ")

/**
 * The first genre only.
 *
 * Xtream panels commonly return a whole pipe- or comma-separated list
 * ("Action, Adventure, Science Fiction"), which does not fit a 120dp card and
 * tells the viewer little more than its first entry does.
 */
fun primaryGenre(genre: String?): String? =
    genre?.split(',', '|', '/')
        ?.firstOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

/** Keys that start editing a [TvTextField] and open the on-screen keyboard. */
private val KEYBOARD_OPEN_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/**
 * A text field that behaves on a TV.
 *
 * `BasicTextField` rather than the Material one because the TV Material
 * library ships no text field, and because the focus highlight has to be the
 * loud border treatment used everywhere else in the app rather than a thin
 * underline nobody can see from a sofa.
 */
@Composable
fun TvTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = true,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
) {
    // The frame and the text input are two focus targets. The D-pad stops on
    // the frame; the input can take focus only while [editing], which OK turns
    // on. A Compose text field starts an input session, and so opens the
    // keyboard, the moment it is focused (foundation 1.7 ignores
    // showKeyboardOnFocus on this BasicTextField), so passing through a field
    // with the D-pad used to cover half the screen with a keyboard.
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val fieldRequester = remember { FocusRequester() }
    val frameRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            if (runCatching { fieldRequester.requestFocus() }.isFailure) editing = false
        }
    }

    Column(modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = OndaOnSurfaceMuted,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(OndaSurface)
                .focusBorder(if (focused) Color.White else Color.Transparent)
                .focusRequester(frameRequester)
                .onFocusChanged { focused = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    // OK on the frame starts editing. While editing, OK on the
                    // input reopens a keyboard that Back has closed.
                    if (event.type == KeyEventType.KeyUp && event.key in KEYBOARD_OPEN_KEYS) {
                        if (editing) keyboard?.show() else if (enabled) editing = true
                    }
                    false
                }
                .clickable(enabled = enabled) { editing = true }
                .focusable(enabled = enabled)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaOnSurfaceMuted.copy(alpha = 0.6f),
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                ),
                cursorBrush = SolidColor(Color.White),
                visualTransformation = if (isPassword) {
                    PasswordVisualTransformation()
                } else {
                    androidx.compose.ui.text.input.VisualTransformation.None
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = keyboardType,
                    imeAction = imeAction,
                    // Provider URLs and usernames are case-sensitive, and TV
                    // keyboards love to capitalise the first character.
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusProperties { canFocus = editing }
                    .focusRequester(fieldRequester)
                    .onPreviewKeyEvent { event ->
                        // Back with the keyboard already closed (an open
                        // keyboard takes Back itself). The text field's own
                        // handling clears focus altogether, leaving a screen
                        // that ignores the remote; stop editing and keep focus
                        // on this field's frame instead.
                        if (event.key != Key.Back) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyUp) {
                            editing = false
                            runCatching { frameRequester.requestFocus() }
                        }
                        true
                    }
                    .dpadFieldEscape()
                    .onFocusChanged { if (!it.isFocused && editing) editing = false },
            )
        }
    }
}

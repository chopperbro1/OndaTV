package com.ondatv.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.ondatv.ui.theme.OndaAccent
import com.ondatv.ui.theme.OndaAccentBorder
import com.ondatv.ui.theme.OndaAccentSoft
import com.ondatv.ui.theme.OndaBackground
import com.ondatv.ui.theme.OndaFocus
import com.ondatv.ui.theme.OndaGlass
import com.ondatv.ui.theme.OndaHairline
import com.ondatv.ui.theme.OndaHairlineStrong
import com.ondatv.ui.theme.OndaInk
import com.ondatv.ui.theme.OndaLive
import com.ondatv.ui.theme.OndaLiveSoft
import com.ondatv.ui.theme.OndaMetrics
import com.ondatv.ui.theme.OndaOnSurface
import com.ondatv.ui.theme.OndaOnSurfaceMuted
import com.ondatv.ui.theme.OndaOnSurfaceSecondary
import com.ondatv.ui.theme.OndaOnSurfaceSubtle
import com.ondatv.ui.theme.OndaRadius
import com.ondatv.ui.theme.OndaScrims
import com.ondatv.ui.theme.OndaSpacing
import com.ondatv.ui.theme.OndaSurface
import com.ondatv.ui.theme.OndaSurfaceElevated
import com.ondatv.ui.theme.OndaSurfaceVariant

/**
 * The card focus lift.
 *
 * Cards lift smoothly on focus with a subtle scale, shadow, and crisp
 * hairline-to-white ring so focus is unmistakable across the room without
 * bouncing or lagging a held D-pad.
 */
@Composable
private fun rememberFocusScale(focused: Boolean, scale: Float = OndaFocus.cardScale): State<Float> =
    animateFloatAsState(
        targetValue = if (focused) scale else 1f,
        animationSpec = tween(durationMillis = OndaFocus.durationMillis, easing = FastOutSlowInEasing),
        label = "focusScale",
    )

@Composable
fun focusScale(focused: Boolean, scale: Float = OndaFocus.cardScale): Float =
    rememberFocusScale(focused, scale).value

/**
 * The lift itself: scale outside, shadow inside.
 *
 * The order matters. Drawing the shadow inside the scale means it is
 * rendered once and then scaled with the layer, rather than re-blurred on
 * every frame of the focus animation. In a Compose chain the outer modifier
 * comes first, so `graphicsLayer` leads and the shadow is drawn inside it.
 */
@Composable
fun Modifier.focusLift(
    focused: Boolean,
    scale: Float = OndaFocus.cardScale,
    elevation: Dp = OndaFocus.cardShadow,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(OndaMetrics.cornerRadius),
): Modifier {
    val scaleState = rememberFocusScale(focused, scale)
    return this
        .graphicsLayer {
            val s = scaleState.value
            scaleX = s
            scaleY = s
        }
        .shadow(
            elevation = if (focused) elevation else 0.dp,
            shape = shape,
            clip = false,
        )
}

/**
 * The scale half of the lift, for a card whose shadow belongs to its artwork.
 *
 * Compose shadows the *shape* it is handed, not the rendered silhouette, so
 * a shadow on the whole card — image and caption together — paints a dark
 * slab behind the transparent caption. The card therefore scales as a unit
 * and the shadow is attached to the opaque artwork alone.
 */
@Composable
fun Modifier.focusLiftScaleOnly(focused: Boolean, scale: Float = OndaFocus.cardScale): Modifier {
    val scaleState = rememberFocusScale(focused, scale)
    return this.graphicsLayer {
        val s = scaleState.value
        scaleX = s
        scaleY = s
    }
}

/** The artwork-only shadow that completes [focusLiftScaleOnly]. */
fun Modifier.artworkShadow(
    focused: Boolean,
    elevation: Dp = OndaFocus.cardShadow,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(OndaMetrics.cornerRadius),
): Modifier = this.shadow(
    elevation = if (focused) elevation else 0.dp,
    shape = shape,
    clip = false,
)

/** Visual emphasis for [OndaButton]. */
enum class OndaButtonVariant {
    /** Accent-tinted resting fill for primary actions (Play, Watch live, Connect). */
    Primary,
    /** Translucent glass fill for secondary actions. */
    Secondary,
    /** Distinct selected state for option pills in Settings. */
    Selected,
    /** Subtle coral tint for destructive actions (Remove playlist). */
    Destructive,
}

/**
 * Unified TV action button built on `androidx.tv.material3.Button`.
 *
 * Keeps TV Material's native focus, click and accessibility semantics while
 * unifying every button across the app under OndaTV's dark-glass resting
 * surfaces, hairline borders, and high-contrast solid white focused state.
 */
@Composable
fun OndaButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    variant: OndaButtonVariant = OndaButtonVariant.Secondary,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape(OndaRadius.md)
    val containerColor = when (variant) {
        OndaButtonVariant.Primary -> OndaAccentSoft
        OndaButtonVariant.Secondary -> OndaGlass
        OndaButtonVariant.Selected -> OndaAccentSoft
        OndaButtonVariant.Destructive -> OndaLiveSoft
    }
    val restingBorderColor = when (variant) {
        OndaButtonVariant.Primary -> OndaAccentBorder
        OndaButtonVariant.Secondary -> OndaHairlineStrong
        OndaButtonVariant.Selected -> OndaAccentBorder
        OndaButtonVariant.Destructive -> OndaLive.copy(alpha = 0.42f)
    }
    val contentColor = when (variant) {
        OndaButtonVariant.Destructive -> OndaLive
        else -> OndaOnSurface
    }

    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = ButtonDefaults.shape(shape = shape),
        scale = ButtonDefaults.scale(focusedScale = OndaFocus.buttonScale),
        colors = ButtonDefaults.colors(
            containerColor = containerColor,
            contentColor = contentColor,
            focusedContainerColor = Color.White,
            focusedContentColor = OndaInk,
            pressedContainerColor = Color.White.copy(alpha = 0.88f),
            pressedContentColor = OndaInk,
            disabledContainerColor = OndaGlass.copy(alpha = 0.04f),
            disabledContentColor = OndaOnSurfaceSubtle,
        ),
        border = ButtonDefaults.border(
            border = Border(
                border = BorderStroke(OndaFocus.hairlineWidth, restingBorderColor),
                shape = shape,
            ),
            focusedBorder = Border(
                border = BorderStroke(OndaFocus.ringWidth, Color.White),
                shape = shape,
            ),
            pressedBorder = Border(
                border = BorderStroke(OndaFocus.ringWidth, Color.White),
                shape = shape,
            ),
            disabledBorder = Border(
                border = BorderStroke(OndaFocus.hairlineWidth, OndaHairline.copy(alpha = 0.05f)),
                shape = shape,
            ),
        ),
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Subtle geometric wave mark for OndaTV.
 *
 * Purely visual (no text, no semantics) so it can anchor headers without
 * altering visible labels or accessibility trees.
 */
@Composable
fun OndaMark(
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
) {
    val shape = RoundedCornerShape(size * 0.28f)
    Box(
        modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(OndaAccent.copy(alpha = 0.22f), OndaSurfaceElevated),
                )
            )
            .hairlineBorder(OndaAccentBorder, shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(size * 0.2f)) {
            val w = this.size.width
            val h = this.size.height
            val stroke = Stroke(width = (size.toPx() * 0.09f).coerceAtLeast(1.8f), cap = StrokeCap.Round)

            val upper = Path().apply {
                moveTo(0f, h * 0.42f)
                cubicTo(w * 0.30f, h * 0.06f, w * 0.70f, h * 0.78f, w, h * 0.42f)
            }
            val lower = Path().apply {
                moveTo(w * 0.08f, h * 0.74f)
                cubicTo(w * 0.36f, h * 0.42f, w * 0.68f, h * 1.02f, w * 0.92f, h * 0.72f)
            }
            drawPath(path = upper, color = OndaAccent, style = stroke)
            drawPath(path = lower, color = Color.White.copy(alpha = 0.85f), style = stroke)
        }
    }
}

/**
 * An indeterminate spinner shared between loading states and player buffering.
 *
 * Hand-drawn because `tv-material` ships no progress indicator and pulling in
 * all of `compose-material3` for one arc is not worth the method count.
 */
@Composable
fun OndaSpinner(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    strokeWidth: Dp = 2.5.dp,
    color: Color = OndaAccent,
) {
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "angle",
    )
    Canvas(modifier.size(size)) {
        val stroke = strokeWidth.toPx()
        val inset = stroke / 2f
        val arcSize = Size(this.size.width - stroke, this.size.height - stroke)
        drawArc(
            color = color.copy(alpha = 0.20f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawArc(
            color = color,
            startAngle = angle,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

/** A grouped dark-glass container card for Settings and Onboarding sections. */
@Composable
fun OndaSurfaceCard(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(horizontal = 22.dp, vertical = 18.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(OndaRadius.lg)
    Column(
        modifier = modifier
            .clip(shape)
            .background(OndaSurface.copy(alpha = 0.84f))
            .hairlineBorder(OndaHairline, shape)
            .padding(padding),
        content = content,
    )
}

/** A subtle 1dp hairline divider between rows inside a surface card. */
@Composable
fun OndaDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(OndaHairline)
    )
}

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
        targetValue = if (focused) OndaInk else OndaOnSurface,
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
            .focusRing(focused = focused, shape = shape, restingColor = OndaHairlineStrong)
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
    val titleColor by animateColorAsState(
        targetValue = if (focused) OndaOnSurface else OndaOnSurfaceSecondary,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "posterTitle",
    )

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
            // Subtle edge sheen keeps dark posters distinct from the backdrop.
            Box(Modifier.fillMaxSize().background(OndaScrims.cardSheen))
            // The rating sits on the artwork rather than in the caption so the
            // row can be scanned by eye without reading any of it.
            if (rating != null && rating > 0.0) {
                RatingPill(
                    rating = rating,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }
            if (progress != null && progress > 0f) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(28.dp)
                        .background(OndaScrims.artworkBottom)
                )
                ProgressStripe(
                    progress = progress,
                    color = OndaAccent,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            // Drawn last so the focus ring sits cleanly over artwork and overlays.
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRing(focused = focused, shape = shape, restingColor = OndaHairline)
            )
        }
        // Enough air that the label's ascenders clear the focus scale of the
        // artwork above it, without detaching the label from its card.
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = titleColor,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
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
    val shape = RoundedCornerShape(OndaRadius.xs)
    Row(
        modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.72f))
            .hairlineBorder(Color.White.copy(alpha = 0.14f), shape)
            .padding(horizontal = 6.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Star,
            contentDescription = null,
            tint = OndaAccent,
            modifier = Modifier.size(10.dp),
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
    val titleColor by animateColorAsState(
        targetValue = if (focused) OndaOnSurface else OndaOnSurfaceSecondary,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "channelTitle",
    )

    Column(
        modifier = modifier
            .width(OndaMetrics.episodeWidth)
            // Gentler lift for wider 16:9 tiles so neighbours are never crowded.
            .focusLiftScaleOnly(focused, OndaFocus.largeCardScale)
            .focusableCard(
                onFocusChanged = { focused = it },
                onClick = onClick,
            )
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .artworkShadow(focused, OndaFocus.cardShadow, shape)
                .clip(shape)
                .background(ChannelCardBgBrush)
        ) {
            // A channel logo is usually a transparent PNG with its own padding,
            // so it is fitted rather than cropped — cropping decapitates them.
            ArtworkImage(
                url = logoUrl,
                contentDescription = name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(14.dp),
                fallback = {
                    Text(
                        text = name.take(2).uppercase(),
                        style = MaterialTheme.typography.headlineSmall,
                        color = OndaOnSurfaceMuted,
                    )
                },
            )
            if (channelNumber != null) {
                val badgeShape = RoundedCornerShape(OndaRadius.xs)
                Text(
                    text = channelNumber.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = OndaOnSurfaceSecondary,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp)
                        .clip(badgeShape)
                        .background(OndaBackground.copy(alpha = 0.65f))
                        .hairlineBorder(OndaHairline, badgeShape)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (nowProgress != null) {
                ProgressStripe(
                    progress = nowProgress,
                    color = OndaLive,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .focusRing(focused = focused, shape = shape, restingColor = OndaHairline)
            )
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = name,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = titleColor,
        )
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (nowProgress != null) {
                Box(
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(OndaLive)
                )
                Spacer(Modifier.width(5.dp))
            }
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
}

/** A thin progress bar, used for watch progress and for the live programme. */
@Composable
fun ProgressStripe(
    progress: Float,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    height: Dp = 3.dp,
) {
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(Color.White.copy(alpha = 0.20f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .height(height)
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
            modifier.background(ArtworkFallbackBrush),
            contentAlignment = Alignment.Center,
        ) {
            if (fallback != null) {
                fallback()
            } else {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(OndaGlass)
                        .hairlineBorder(OndaHairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = contentDescription?.take(1)?.uppercase().orEmpty(),
                        style = MaterialTheme.typography.titleLarge,
                        color = OndaOnSurfaceMuted,
                        textAlign = TextAlign.Center,
                    )
                }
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
 * Section heading above a rail or settings block.
 *
 * Small, uppercase and semibold with wide tracking, anchored by a slender
 * teal bar so sections read as crisp signposts without competing with titles.
 */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(12.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(OndaAccent)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = OndaOnSurfaceMuted,
            letterSpacing = androidx.compose.ui.unit.TextUnit(
                1.3f,
                androidx.compose.ui.unit.TextUnitType.Sp,
            ),
        )
    }
}

/** A centred message for an empty, loading, or failed state. */
@Composable
fun StatusMessage(
    text: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = OndaAccent,
    action: (@Composable () -> Unit)? = null,
) {
    val isLoadingState = text == "Loading…" || text == "Searching…"
    val isSplash = text == "OndaTV"

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = OndaSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when {
            isSplash -> {
                OndaMark(size = 52.dp)
                Spacer(Modifier.height(16.dp))
            }
            isLoadingState -> {
                Box(
                    Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(OndaSurfaceElevated)
                        .hairlineBorder(OndaHairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    OndaSpinner(size = 28.dp)
                }
                Spacer(Modifier.height(16.dp))
            }
            icon != null -> {
                Box(
                    Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(OndaSurfaceElevated)
                        .hairlineBorder(OndaHairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        if (text.isNotEmpty()) {
            Text(
                text = text,
                style = MaterialTheme.typography.headlineSmall,
                color = OndaOnSurface,
                textAlign = TextAlign.Center,
            )
        }
        if (detail != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyLarge,
                color = OndaOnSurfaceMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = OndaMetrics.contentMaxWidth),
            )
        }
        if (action != null) {
            Spacer(Modifier.height(22.dp))
            action()
        }
    }
}

/** A small "LIVE" badge with a calm pulsing indicator dot. */
@Composable
fun LiveBadge(modifier: Modifier = Modifier) {
    val pulse = rememberInfiniteTransition(label = "livePulse")
    val dotAlphaState = pulse.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "liveDotAlpha",
    )
    Row(
        modifier
            .clip(LiveBadgeShape)
            .background(OndaLive)
            .border(0.5.dp, Color.White.copy(alpha = 0.25f), LiveBadgeShape)
            .padding(horizontal = 7.dp, vertical = 2.5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(5.dp)
                .graphicsLayer { alpha = dotAlphaState.value }
                .clip(CircleShape)
                .background(Color.White)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = "LIVE",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            letterSpacing = androidx.compose.ui.unit.TextUnit(
                0.8f,
                androidx.compose.ui.unit.TextUnitType.Sp,
            ),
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

    val shape = RoundedCornerShape(OndaRadius.md)
    val fill by animateColorAsState(
        targetValue = if (focused || editing) OndaSurfaceElevated else OndaSurface,
        animationSpec = tween(OndaFocus.durationMillis),
        label = "fieldFill",
    )
    val labelColor by animateColorAsState(
        targetValue = when {
            editing -> OndaAccent
            focused -> OndaOnSurface
            else -> OndaOnSurfaceMuted
        },
        animationSpec = tween(OndaFocus.durationMillis),
        label = "fieldLabel",
    )

    Column(modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = labelColor,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(fill)
                .focusRing(
                    focused = focused || editing,
                    shape = shape,
                    restingColor = OndaHairlineStrong,
                    focusedColor = if (editing) OndaAccent else Color.White,
                )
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
                .padding(horizontal = 16.dp, vertical = 13.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = OndaOnSurfaceSubtle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
                cursorBrush = SolidColor(OndaAccent),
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

private val ChannelCardBgBrush: Brush = Brush.verticalGradient(listOf(OndaSurfaceElevated, OndaSurface))
private val ArtworkFallbackBrush: Brush = Brush.linearGradient(listOf(OndaSurfaceVariant, OndaSurface))
private val LiveBadgeShape = RoundedCornerShape(OndaRadius.xs)

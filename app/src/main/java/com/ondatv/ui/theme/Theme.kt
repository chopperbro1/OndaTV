package com.ondatv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

/*
 * OndaTV's design system: palette, type scale, metrics and focus behaviour.
 *
 * Sizes are in dp and sp against the 960 x 540 dp layout an Android TV
 * reports at 1080p, so a value here is roughly one physical size on any set.
 * The type scale sits a little above the smallest legible size for a
 * ten-foot screen, and the spacing is generous enough that focus movement
 * stays readable from the sofa.
 *
 * Dark-only: the app is mostly watched in dim rooms, and artwork reads best
 * against a deep backdrop.
 */

// ---------------------------------------------------------------- colours

/**
 * The backdrop: a near-black with a faint green-teal cast, so the accent
 * glow above it reads as part of the same family rather than a stain.
 */
val OndaBackground = Color(0xFF0C1210)

/** Resting cards and settings surfaces, one step lighter than the backdrop. */
val OndaSurface = Color(0xFF151D1A)

/** A card one step up from [OndaSurface], for artwork wells and empty tiles. */
val OndaSurfaceVariant = Color(0xFF22302B)

/**
 * The accent: a sea-teal, chosen to stay clear of the blue most TV launchers
 * use so OndaTV's highlights are recognisably its own, and bright enough to
 * hold contrast against [OndaBackground].
 */
val OndaAccent = Color(0xFF35C4B5)

/** Dark text that sits on a focused (near-white) surface. */
val OndaInk = Color(0xFF0E1713)

/** Its quieter companion, for secondary text on a focused surface. */
val OndaInkSecondary = Color(0xFF3D4A44)

/** Text on an accent-filled pill — a deep teal rather than flat black. */
val OndaOnAccent = Color(0xFF03211C)

/** Live-now indicator: a warm coral that contrasts with the teal accent. */
val OndaLive = Color(0xFFFF6B57)

val OndaOnSurface = Color(0xFFFFFFFF)

/**
 * Secondary text is white at reduced opacity rather than a separate grey, so
 * it picks up whatever tint the backdrop has underneath it.
 */
val OndaOnSurfaceMuted = Color(0xFFFFFFFF).copy(alpha = 0.65f)

/**
 * The focused-card fill: almost opaque white, so focus is unmistakable from
 * across a room, with a softer white edge.
 */
val OndaFocusFill = Color(0xFFFFFFFF).copy(alpha = 0.97f)
val OndaFocusBorder = Color(0xFFFFFFFF).copy(alpha = 0.5f)

/**
 * The resting fill of a glass button. A live blur of what is behind it
 * would cost a pass per frame; against a backdrop this dark a light
 * translucent wash looks the same and costs nothing.
 */
val OndaGlass = Color(0xFFFFFFFF).copy(alpha = 0.10f)

private val OndaColorScheme = darkColorScheme(
    primary = OndaAccent,
    onPrimary = OndaOnAccent,
    secondary = OndaAccent,
    background = OndaBackground,
    onBackground = OndaOnSurface,
    surface = OndaSurface,
    onSurface = OndaOnSurface,
    surfaceVariant = OndaSurfaceVariant,
    onSurfaceVariant = OndaOnSurfaceMuted,
    error = OndaLive,
)

// ------------------------------------------------------------- typography

/**
 * OndaTV's type scale.
 *
 * Card and body text sits at 11-13sp, screen titles at 23-30sp and the hero
 * title at 44sp. Line heights add about six sp throughout, which keeps
 * two-line descriptions open without pushing rails below the fold.
 */
private val OndaTypography = androidx.tv.material3.Typography(
    // Hero title on the detail screens.
    displayLarge = TextStyle(fontSize = 44.sp, lineHeight = 50.sp, fontWeight = FontWeight.Bold),
    // Screen title.
    headlineLarge = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
    // Settings page title.
    headlineMedium = TextStyle(fontSize = 25.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold),
    // Section heading.
    headlineSmall = TextStyle(fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold),
    // Card titles and settings rows.
    titleSmall = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    // Status and body copy.
    bodyLarge = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    // A card's secondary line.
    bodyMedium = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    // Fine print and tertiary metadata.
    bodySmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    // The small uppercase section label.
    labelMedium = TextStyle(fontSize = 10.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold),
)

@Composable
fun OndaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OndaColorScheme,
        typography = OndaTypography,
        content = content,
    )
}

// ---------------------------------------------------------------- metrics

/**
 * Layout metrics.
 *
 * The horizontal inset doubles as the overscan margin (5% of the 960 dp
 * width), so content and the title-safe area share one edge.
 */
object OndaMetrics {
    /** Title-safe horizontal inset. */
    val horizontalInset = 48.dp
    /** Gap between top-level sections. */
    val sectionSpacing = 32.dp
    /** Gap between cards in a rail. */
    val railSpacing = 16.dp
    /** The hero, tall enough to feel cinematic while the first rail peeks below it. */
    val heroHeight = 420.dp
    /** Bottom padding of the hero info band. */
    val heroBottomInset = 36.dp

    /** The 2:3 poster card. */
    val posterWidth = 132.dp
    val posterHeight = 198.dp
    /** The 16:9 episode / channel card. */
    val episodeWidth = 208.dp
    val episodeStillHeight = 117.dp
    /** Cast card and its avatar. */
    val castWidth = 112.dp
    val castAvatar = 88.dp

    /** Corner radius shared by cards and buttons. */
    val cornerRadius = 12.dp
    /** The height of a glass button. */
    val buttonHeight = 44.dp
    /** The guide's channel column. */
    val railWidth = 184.dp
    /** One guide row. */
    val rowHeight = 40.dp

    /** Settings row radius and padding. */
    val rowCornerRadius = 10.dp
    val rowHPadding = 14.dp
    val rowVPadding = 9.dp
    /** The settings content and detail column widths. */
    val contentMaxWidth = 420.dp
    val detailMaxWidth = 460.dp
}

/**
 * Focus animation and lift.
 *
 * A focused element grows slightly and lifts on a soft shadow; larger cards
 * grow a little less so they do not crowd their neighbours. The animation is
 * long enough to read as motion but short enough not to lag a held D-pad.
 */
object OndaFocus {
    const val cardScale = 1.05f
    const val largeCardScale = 1.04f
    const val buttonScale = 1.05f
    const val durationMillis = 220
    val cardShadow = 8.dp
    val cardShadowY = 6.dp
    val buttonShadow = 12.dp
    val buttonShadowY = 7.dp
}

/**
 * Overscan inset.
 *
 * Horizontally this is [OndaMetrics.horizontalInset]; vertically it keeps the
 * margin Google TV's quality guidelines ask for.
 */
object Overscan {
    val horizontal = OndaMetrics.horizontalInset
    val vertical = 30.dp
}

package com.mahfalalu.bubblesmanager

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Bubbles O² visual foundation.
 *
 * Centralizes brand tokens so future screens share the same visual language.
 * The palette is intentionally restrained: deep teal for trust and control,
 * warm orange for action, and cool neutral surfaces for long work sessions.
 */
internal object BubblesDesign {
    val ink = Color(0xFF102F35)
    val navy = Color(0xFF123C46)
    val teal = Color(0xFF176B70)
    val tealBright = Color(0xFF25858A)
    val orange = Color(0xFFFFA94D)
    val orangeSoft = Color(0xFFFFF1E2)
    val canvas = Color(0xFFF3F6F5)
    val surface = Color(0xFFFFFFFF)
    val surfaceSoft = Color(0xFFEAF0EF)
    val outline = Color(0xFFD9E2E0)
    val muted = Color(0xFF647775)
    val success = Color(0xFF267A58)
    val warning = Color(0xFFAD6B16)
    val danger = Color(0xFFB54747)

    val colors = lightColorScheme(
        primary = teal,
        onPrimary = Color.White,
        primaryContainer = Color(0xFFDCEFED),
        onPrimaryContainer = navy,
        secondary = navy,
        onSecondary = Color.White,
        tertiary = orange,
        onTertiary = ink,
        background = canvas,
        onBackground = ink,
        surface = surface,
        onSurface = ink,
        surfaceVariant = surfaceSoft,
        onSurfaceVariant = muted,
        outline = outline,
        error = danger
    )

    val shapes = Shapes(
        extraSmall = RoundedCornerShape(8.dp),
        small = RoundedCornerShape(12.dp),
        medium = RoundedCornerShape(18.dp),
        large = RoundedCornerShape(24.dp),
        extraLarge = RoundedCornerShape(30.dp)
    )
}

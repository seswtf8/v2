package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val TacticalDarkScheme = darkColorScheme(
    primary = CyanAccent,
    onPrimary = Color(0xFF002026),
    primaryContainer = CyanContainer,
    onPrimaryContainer = CyanAccent,
    secondary = AmberAccent,
    onSecondary = Color(0xFF2B1900),
    secondaryContainer = AmberContainer,
    onSecondaryContainer = AmberAccent,
    tertiary = EmeraldSuccess,
    onTertiary = Color(0xFF00240E),
    error = CrimsonDanger,
    onError = Color.White,
    background = TacticalBg,
    onBackground = TextPrimary,
    surface = TacticalSurface,
    onSurface = TextPrimary,
    surfaceVariant = TacticalSurfaceVariant,
    onSurfaceVariant = TextSecondary,
    outline = TacticalCardBorder
)

private val TacticalLightScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC3F0FA),
    onPrimaryContainer = Color(0xFF001F25),
    secondary = LightSecondary,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE0B2),
    onSecondaryContainer = Color(0xFF2D1900),
    tertiary = Color(0xFF0E8A41),
    error = Color(0xFFD11F3E),
    background = LightBg,
    onBackground = Color(0xFF101824),
    surface = LightSurface,
    onSurface = Color(0xFF101824),
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = Color(0xFF445368),
    outline = Color(0xFFC5D2E3)
)

val TacticalShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp)
)

@Composable
fun TacticalVisionTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) TacticalDarkScheme else TacticalLightScheme,
        typography = TacticalTypography,
        shapes = TacticalShapes,
        content = content
    )
}

package com.aoe1920.capyfi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

data class CapyFiColors(
    val background: Color,
    val card: Color,
    val divider: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val secondaryButton: Color,
    val statusConnected: Color,
    val statusSkipped: Color,
    val statusError: Color,
    val pausedContainer: Color,
    val errorContainer: Color
)

private val LightCapyFiColors = CapyFiColors(
    background = Color(0xFFF6F8F6),
    card = Color(0xFFFFFFFF),
    divider = Color(0xFFE5EBE6),
    primary = Color(0xFF1B6E3A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD8F3DF),
    onPrimaryContainer = Color(0xFF0B3D1E),
    textPrimary = Color(0xFF1A1F1C),
    textSecondary = Color(0xFF5A655E),
    secondaryButton = Color(0xFFE5EBE6),
    statusConnected = Color(0xFF1B6E3A),
    statusSkipped = Color(0xFF7B857E),
    statusError = Color(0xFFB3261E),
    pausedContainer = Color(0xFFE8ECE9),
    errorContainer = Color(0xFFF9DEDC)
)

private val DarkCapyFiColors = CapyFiColors(
    background = Color(0xFF0F1511),
    card = Color(0xFF18201B),
    divider = Color(0xFF263029),
    primary = Color(0xFF7DD89B),
    onPrimary = Color(0xFF083319),
    primaryContainer = Color(0xFF1D3B27),
    onPrimaryContainer = Color(0xFFC9F2D4),
    textPrimary = Color(0xFFE2E8E3),
    textSecondary = Color(0xFF9BA89E),
    secondaryButton = Color(0xFF222B25),
    statusConnected = Color(0xFF7DD89B),
    statusSkipped = Color(0xFF8C978F),
    statusError = Color(0xFFF2B8B5),
    pausedContainer = Color(0xFF202823),
    errorContainer = Color(0xFF4F1D1B)
)

private val LightColorScheme = lightColorScheme(
    primary = LightCapyFiColors.primary,
    onPrimary = LightCapyFiColors.onPrimary,
    primaryContainer = LightCapyFiColors.primaryContainer,
    onPrimaryContainer = LightCapyFiColors.onPrimaryContainer,
    background = LightCapyFiColors.background,
    onBackground = LightCapyFiColors.textPrimary,
    surface = LightCapyFiColors.card,
    onSurface = LightCapyFiColors.textPrimary,
    onSurfaceVariant = LightCapyFiColors.textSecondary,
    outlineVariant = LightCapyFiColors.divider,
    error = LightCapyFiColors.statusError,
    errorContainer = LightCapyFiColors.errorContainer
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkCapyFiColors.primary,
    onPrimary = DarkCapyFiColors.onPrimary,
    primaryContainer = DarkCapyFiColors.primaryContainer,
    onPrimaryContainer = DarkCapyFiColors.onPrimaryContainer,
    background = DarkCapyFiColors.background,
    onBackground = DarkCapyFiColors.textPrimary,
    surface = DarkCapyFiColors.card,
    onSurface = DarkCapyFiColors.textPrimary,
    onSurfaceVariant = DarkCapyFiColors.textSecondary,
    outlineVariant = DarkCapyFiColors.divider,
    error = DarkCapyFiColors.statusError,
    errorContainer = DarkCapyFiColors.errorContainer
)

val LocalCapyFiColors = staticCompositionLocalOf { LightCapyFiColors }

object CapyFiTheme {
    val colors: CapyFiColors
        @Composable
        get() = LocalCapyFiColors.current
}

@Composable
fun CapyFiAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) DarkCapyFiColors else LightCapyFiColors
    val scheme = if (darkTheme) DarkColorScheme else LightColorScheme

    CompositionLocalProvider(LocalCapyFiColors provides palette) {
        MaterialTheme(
            colorScheme = scheme,
            content = content
        )
    }
}

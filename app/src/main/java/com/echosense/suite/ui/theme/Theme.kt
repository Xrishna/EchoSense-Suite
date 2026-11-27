package com.echosense.suite.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val EchoSenseColorScheme = darkColorScheme(
    primary = CyanAccent,
    onPrimary = ZincCanvas,
    primaryContainer = CyanMuted,
    onPrimaryContainer = ZincTextPrimary,
    secondary = EmeraldAccent,
    onSecondary = ZincCanvas,
    tertiary = AmberAccent,
    onTertiary = ZincCanvas,
    error = RoseAlert,
    onError = ZincCanvas,
    background = ZincCanvas,
    onBackground = ZincTextPrimary,
    surface = ZincSurface,
    onSurface = ZincTextPrimary,
    surfaceVariant = ZincSurfaceElevated,
    onSurfaceVariant = ZincTextSecondary,
    outline = ZincBorder,
    outlineVariant = ZincMuted,
)

@Composable
fun EchoSenseTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EchoSenseColorScheme,
        typography = EchoSenseTypography,
        content = content,
    )
}

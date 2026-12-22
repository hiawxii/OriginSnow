package com.originsnow.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val FrostDarkColorScheme = darkColorScheme(
    primary = Color(0xFF9CD3FF),
    onPrimary = Color(0xFF003352),
    primaryContainer = Color(0xFF004B74),
    onPrimaryContainer = Color(0xFFD0E9FF),
    secondary = Color(0xFFB7C9D9),
    onSecondary = Color(0xFF21323F),
    secondaryContainer = Color(0xFF384957),
    onSecondaryContainer = Color(0xFFD3E5F5),
    tertiary = Color(0xFFCBBEE9),
    onTertiary = Color(0xFF33294B),
    background = Color(0xFF0F1419),
    onBackground = Color(0xFFDFE3E9),
    surface = Color(0xFF0F1419),
    onSurface = Color(0xFFDFE3E9),
    surfaceVariant = Color(0xFF1C232B),
    onSurfaceVariant = Color(0xFFC0C7D0)
)

private val FrostLightColorScheme = lightColorScheme(
    primary = Color(0xFF006496),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFE6FF),
    onPrimaryContainer = Color(0xFF001E31),
    secondary = Color(0xFF50606F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD3E5F6),
    onSecondaryContainer = Color(0xFF0C1D2A),
    tertiary = Color(0xFF63587C),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6FAFE),
    onBackground = Color(0xFF171C21),
    surface = Color(0xFFF6FAFE),
    onSurface = Color(0xFF171C21),
    surfaceVariant = Color(0xFFDFE6EE),
    onSurfaceVariant = Color(0xFF414850)
)

@Composable
fun OriginSnowTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && darkTheme -> dynamicDarkColorScheme(context)
        dynamicColor && !darkTheme -> dynamicLightColorScheme(context)
        darkTheme -> FrostDarkColorScheme
        else -> FrostLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

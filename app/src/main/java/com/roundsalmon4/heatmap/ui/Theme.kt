package com.roundsalmon4.heatmap.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val HeatmapColorScheme = lightColorScheme(
    primary = Color(0xFF1565C0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E5FF),
    onPrimaryContainer = Color(0xFF0B2B57),
    secondary = Color(0xFF00796B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC9F0E8),
    onSecondaryContainer = Color(0xFF00332D),
    background = Color(0xFFF4F6F8),
    onBackground = Color(0xFF1B1F24),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1B1F24),
    surfaceVariant = Color(0xFFE7ECF2),
    onSurfaceVariant = Color(0xFF46515C),
    outline = Color(0xFFB7C0CA)
)

@Composable
fun HeatmapTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HeatmapColorScheme,
        content = content
    )
}

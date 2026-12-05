package com.voltstage.game.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object VoltColors {
    val Canvas = Color(0xFF090D14)
    val SurfaceCard = Color(0xFF111722)
    val SurfaceElevated = Color(0xFF182230)
    val Border = Color(0xFF1E293B)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val Emerald = Color(0xFF00D4AA)
    val Cyan = Color(0xFF38BDF8)
    val Amber = Color(0xFFF59E0B)
    val Coral = Color(0xFFEF4444)
}

private val VoltDarkScheme = darkColorScheme(
    primary = VoltColors.Emerald,
    onPrimary = Color(0xFF052018),
    secondary = VoltColors.Cyan,
    onSecondary = Color(0xFF031D26),
    background = VoltColors.Canvas,
    onBackground = VoltColors.TextPrimary,
    surface = VoltColors.SurfaceCard,
    onSurface = VoltColors.TextPrimary,
    surfaceVariant = VoltColors.SurfaceElevated,
    onSurfaceVariant = VoltColors.TextSecondary,
    outline = VoltColors.Border,
    error = VoltColors.Coral
)

@Composable
fun VoltStageTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VoltDarkScheme,
        content = content
    )
}

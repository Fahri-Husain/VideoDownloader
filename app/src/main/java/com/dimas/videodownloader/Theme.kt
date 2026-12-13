package com.dimas.videodownloader

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AppBackground = Color(0xFF151316)
val HeaderBackground = Color(0xFF100E10)
private val CardBackground = Color(0xFF211F23)

private val AppColors = darkColorScheme(
    primary = Color.White,
    onPrimary = AppBackground,
    background = AppBackground,
    onBackground = Color.White,
    surface = AppBackground,
    onSurface = Color.White,
    surfaceVariant = CardBackground,
    onSurfaceVariant = Color(0xFFC9C6CC),
    surfaceContainerHighest = CardBackground,
    secondaryContainer = Color(0xFF39363C),
    outline = Color(0xFF6B676F)
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AppColors, content = content)
}

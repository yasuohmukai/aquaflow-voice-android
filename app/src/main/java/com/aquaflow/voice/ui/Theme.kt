package com.aquaflow.voice.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AquaBackground = Color(0xFF070D19)
val AquaSurface = Color(0xFF0F172A)
val AquaCard = Color(0xFF152039)
val AquaCyan = Color(0xFF00E5FF)
val AquaSky = Color(0xFF38BDF8)
val AquaViolet = Color(0xFFA855F7)
val AquaEmerald = Color(0xFF10B981)
val AquaTextPrimary = Color(0xFFF8FAFC)
val AquaTextSecondary = Color(0xFF94A3B8)

private val AquaDarkColorScheme = darkColorScheme(
    primary = AquaCyan,
    onPrimary = Color(0xFF031525),
    secondary = AquaSky,
    tertiary = AquaViolet,
    background = AquaBackground,
    onBackground = AquaTextPrimary,
    surface = AquaSurface,
    onSurface = AquaTextPrimary,
    surfaceVariant = AquaCard,
    onSurfaceVariant = AquaTextSecondary
)

@Composable
fun AquaFlowTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AquaDarkColorScheme,
        content = content
    )
}

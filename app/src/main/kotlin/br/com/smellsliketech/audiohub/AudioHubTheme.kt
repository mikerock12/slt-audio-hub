package br.com.smellsliketech.audiohub

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// SLT brand identity: high-contrast obsidian black + vibrant SLT orange (§9)
private val SltDarkColors = darkColorScheme(
    primary = Color(0xFFFF6D00),
    onPrimary = Color(0xFF140900),
    secondary = Color(0xFFFFAB40),
    onSecondary = Color(0xFF1F1200),
    background = Color(0xFF0E1012),
    onBackground = Color(0xFFF1F3F5),
    surface = Color(0xFF181B1F),
    onSurface = Color(0xFFF1F3F5),
    surfaceVariant = Color(0xFF23272E),
    onSurfaceVariant = Color(0xFFCED4DA)
)

private val SltLightColors = lightColorScheme(
    primary = Color(0xFFE65100),
    onPrimary = Color.White,
    secondary = Color(0xFFFF6D00),
    onSecondary = Color.White,
    background = Color(0xFFF8F9FA),
    onBackground = Color(0xFF141618),
    surface = Color.White,
    onSurface = Color(0xFF141618)
)

@Composable
fun SltAudioHubTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) SltDarkColors else SltLightColors,
        content = content
    )
}

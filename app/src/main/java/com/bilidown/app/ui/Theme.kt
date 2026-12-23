package com.bilidown.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFFFB7299),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDDE8),
    onPrimaryContainer = Color(0xFF4A0B22),
    secondary = Color(0xFF00AEEC),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD8F3FF),
    onSecondaryContainer = Color(0xFF00344B),
    background = Color(0xFFF6F7FA),
    onBackground = Color(0xFF16181D),
    surface = Color.White,
    onSurface = Color(0xFF16181D),
    surfaceVariant = Color(0xFFEFF1F5),
    onSurfaceVariant = Color(0xFF5D6472),
    outline = Color(0xFFC9CFDA),
    outlineVariant = Color(0xFFE5E8EF),
    error = Color(0xFFD93025),
    onError = Color.White,
    errorContainer = Color(0xFFFFE4E1),
    onErrorContainer = Color(0xFF5C0A06)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF86A8),
    onPrimary = Color(0xFF4A0B22),
    primaryContainer = Color(0xFF6E1A35),
    onPrimaryContainer = Color(0xFFFFDDE8),
    secondary = Color(0xFF5BCBFF),
    onSecondary = Color(0xFF00344B),
    secondaryContainer = Color(0xFF004E6B),
    onSecondaryContainer = Color(0xFFD8F3FF),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFE7E9EF),
    surface = Color(0xFF171A20),
    onSurface = Color(0xFFE7E9EF),
    surfaceVariant = Color(0xFF232730),
    onSurfaceVariant = Color(0xFFA9AFBC),
    outline = Color(0xFF3A404C),
    outlineVariant = Color(0xFF2B303A),
    error = Color(0xFFFF8A7D),
    onError = Color(0xFF5C0A06),
    errorContainer = Color(0xFF5C1B16),
    onErrorContainer = Color(0xFFFFDAD5)
)

@Composable
fun BiliDownTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}

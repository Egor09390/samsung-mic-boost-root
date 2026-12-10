package com.egor.micboost.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val AccentGreen = Color(0xFF4CAF50)
val AccentBlue = Color(0xFF42A5F5)
val AccentAmber = Color(0xFFFFB300)
val AccentRed = Color(0xFFEF5350)

private val FallbackDarkColors = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF002F65),
    primaryContainer = Color(0xFF1A3A5F),
    onPrimaryContainer = Color(0xFFD6E3FF),
    secondary = Color(0xFF80CBC4),
    surface = Color(0xFF121417),
    background = Color(0xFF121417),
    surfaceVariant = Color(0xFF1E2228),
)

private val FallbackLightColors = lightColorScheme(
    primary = Color(0xFF1A73E8),
    primaryContainer = Color(0xFFD3E3FD),
    surfaceVariant = Color(0xFFF1F3F4),
)

@Composable
fun MicBoostTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) FallbackDarkColors else FallbackLightColors
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

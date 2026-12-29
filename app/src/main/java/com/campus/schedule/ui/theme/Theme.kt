package com.campus.schedule.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = CampusGreen,
    secondary = CampusBlue,
    background = CampusBgLight,
    surface = Color.White,
    surfaceVariant = Color(0xFFE8F0E9)
)

private val DarkColors = darkColorScheme(
    primary = CampusGreenDark,
    secondary = CampusBlue,
    background = CampusBgDark,
    surface = CampusSurfaceDark,
    surfaceVariant = Color(0xFF2A342E)
)

/**
 * 应用主题。darkMode: 0=跟随系统 1=浅色 2=深色
 */
@Composable
fun CampusTheme(darkMode: Int, content: @Composable () -> Unit) {
    val dark = when (darkMode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        content = content
    )
}

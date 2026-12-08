package com.bench.tanaw.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Blue = Color(0xFF3B82F6)
val Bg = Color(0xFF0F1115)
val Panel = Color(0xFF181B22)
val Line = Color(0xFF2A2F3A)

private val dark = darkColorScheme(
    primary = Blue,
    background = Bg,
    surface = Panel,
    surfaceVariant = Panel,
    outline = Line,
)

private val light = lightColorScheme(primary = Blue)

@Composable
fun TanawTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else dark, content = content)
}

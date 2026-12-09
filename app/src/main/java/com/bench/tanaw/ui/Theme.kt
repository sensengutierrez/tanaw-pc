package com.bench.tanaw.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri

val Blue = Color(0xFF3B82F6)
val Bg = Color(0xFF0F1115)
val PanelBase = Color(0xFF181B22)
val Line = Color(0xFF2A2F3A)

/** Panel/surface colour honouring the user's transparency setting. */
val Panel: Color
    @Composable get() = PanelBase.copy(alpha = Settings.panelAlpha)

private val dark = darkColorScheme(
    primary = Blue,
    background = Bg,
    surface = PanelBase,
    surfaceVariant = PanelBase,
    outline = Line,
)

private val light = lightColorScheme(primary = Blue)

@Composable
fun TanawTheme(content: @Composable () -> Unit) {
    val scheme = when (Settings.theme) {
        ThemeMode.LIGHT -> light
        ThemeMode.DARK -> dark
        ThemeMode.SYSTEM -> if (isSystemInDarkTheme()) dark else light
    }
    MaterialTheme(colorScheme = scheme) {
        Box(Modifier.fillMaxSize().background(scheme.background)) {
            WallpaperBackground()
            content()
        }
    }
}

/** Draws the user's chosen wallpaper behind the whole app, if one is set. */
@Composable
private fun WallpaperBackground() {
    val uri = Settings.wallpaperUri ?: return
    val context = LocalContext.current
    val bmp by produceState<ImageBitmap?>(initialValue = null, uri) {
        value = runCatching {
            context.contentResolver.openInputStream(uri.toUri())!!.use {
                BitmapFactory.decodeStream(it)!!.asImageBitmap()
            }
        }.getOrNull()
    }
    bmp?.let {
        Image(it, null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

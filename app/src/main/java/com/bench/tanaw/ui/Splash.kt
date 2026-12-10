package com.bench.tanaw.ui

import androidx.compose.animation.core.EaseOutBack
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * A clear launch animation so it's obvious the app is opening: a solid backdrop,
 * two expanding "signal" rings, and the logo that pops in (overshoot) and the
 * name that fades up under it.
 */
@Composable
fun SplashOverlay() {
    var appear by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appear = true }

    // Logo pops in with an overshoot so the motion is easy to see.
    val logoScale by animateFloatAsState(if (appear) 1f else 0.3f, tween(700, easing = EaseOutBack), label = "logo")
    val logoAlpha by animateFloatAsState(if (appear) 1f else 0f, tween(400), label = "logoA")
    val nameAlpha by animateFloatAsState(if (appear) 1f else 0f, tween(500, delayMillis = 350), label = "name")
    val nameY by animateFloatAsState(if (appear) 0f else 24f, tween(600, delayMillis = 350, easing = FastOutSlowInEasing), label = "nameY")

    // Two expanding rings radiating from the logo, like a broadcast signal.
    val ring = rememberInfiniteTransition(label = "ring")
    val r1 by ring.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "r1")
    val r2 by ring.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, 800, LinearEasing), RepeatMode.Restart), label = "r2")

    Box(Modifier.fillMaxSize().background(Bg), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(260.dp)) {
            val cx = size.width / 2f; val cy = size.height / 2f
            val maxR = size.minDimension / 2f
            for (p in listOf(r1, r2)) {
                drawCircle(
                    color = Blue,
                    radius = maxR * p,
                    center = androidx.compose.ui.geometry.Offset(cx, cy),
                    alpha = (1f - p) * 0.5f,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 6f),
                )
            }
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.graphicsLayer { scaleX = logoScale; scaleY = logoScale; alpha = logoAlpha }) {
                Logo(size = 104.dp)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                "TanawPC",
                style = MaterialTheme.typography.headlineSmall,
                color = Blue,
                modifier = Modifier.graphicsLayer { alpha = nameAlpha; translationY = nameY * density },
            )
        }
    }
}

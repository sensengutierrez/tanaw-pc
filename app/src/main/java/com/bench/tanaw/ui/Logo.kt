package com.bench.tanaw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The TanawPC mark drawn in Compose: an eye whose pupil is a screen. */
@Composable
fun Logo(size: Dp = 28.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        fun at(x: Float, y: Float) = Offset(x * s, y * s)
        val eye = Path().apply {
            moveTo(0.08f * s, 0.5f * s)
            quadraticBezierTo(0.5f * s, 0.14f * s, 0.92f * s, 0.5f * s)
            quadraticBezierTo(0.5f * s, 0.86f * s, 0.08f * s, 0.5f * s)
            close()
        }
        drawPath(eye, Color.White)
        drawRoundRect(
            color = Bg,
            topLeft = at(0.34f, 0.36f),
            size = Size(0.32f * s, 0.24f * s),
            cornerRadius = CornerRadius(0.04f * s, 0.04f * s),
        )
        drawRect(color = Blue, topLeft = at(0.38f, 0.40f), size = Size(0.24f * s, 0.14f * s))
    }
}

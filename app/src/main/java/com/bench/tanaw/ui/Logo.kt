package com.bench.tanaw.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The TanawPC mark drawn in Compose: a watching eye whose pupil is a live
 * 'play' triangle, with a remote-signal arc in the upper right.
 * Coordinates are a 0..1 fraction of the drawn size (mapped from 512-space).
 */
@Composable
fun Logo(size: Dp = 28.dp, modifier: Modifier = Modifier) {
    val irisColor = Color(0xFF2F6BFF)
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        fun p(x: Float) = x * s
        fun at(x: Float, y: Float) = Offset(x * s, y * s)

        // eye: white almond
        val eye = Path().apply {
            moveTo(p(0.1445f), p(0.5f))
            quadraticBezierTo(p(0.5f), p(0.1953f), p(0.8555f), p(0.5f))
            quadraticBezierTo(p(0.5f), p(0.8047f), p(0.1445f), p(0.5f))
            close()
        }
        drawPath(eye, Color.White)

        // iris
        drawCircle(irisColor, radius = p(0.1953f), center = at(0.5f, 0.5f))

        // pupil as a 'play' mark
        val play = Path().apply {
            moveTo(p(0.4609f), p(0.4102f))
            lineTo(p(0.5977f), p(0.5f))
            lineTo(p(0.4609f), p(0.5898f))
            close()
        }
        drawPath(play, Color(0xFFF4F9FF))

        // remote / live signal (top-right), centre at (0.7305, 0.3828)
        val stroke = Stroke(width = p(0.0332f), cap = StrokeCap.Round)
        fun arc(radius: Float, start: Float, sweep: Float) {
            val r = p(radius)
            val c = at(0.7305f, 0.3828f)
            drawArc(
                color = Color.White,
                startAngle = start,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(c.x - r, c.y - r),
                size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
                style = stroke,
            )
        }
        arc(0.0938f, -90f, 90f)   // inner
        arc(0.1523f, -106.5f, 123f) // outer
        drawCircle(Color.White, radius = p(0.0264f), center = at(0.7305f, 0.3828f))
    }
}

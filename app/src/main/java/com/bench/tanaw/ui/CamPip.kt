package com.bench.tanaw.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Floating PC-webcam window: drag it anywhere on the screen, tap "–" to shrink
 * it to a small round bubble, tap the bubble to bring the picture back.
 */
@Composable
fun BoxScope.CamPip(cam: Bitmap, description: String) {
    BoxWithConstraints(Modifier.matchParentSize()) {
        val density = LocalDensity.current
        val maxW = with(density) { maxWidth.toPx() }
        val maxH = with(density) { maxHeight.toPx() }
        val margin = with(density) { 10.dp.toPx() }
        // Start top-right (as before); -1 = not placed yet.
        var x by rememberSaveable { mutableFloatStateOf(-1f) }
        var y by rememberSaveable { mutableFloatStateOf(-1f) }
        var mini by rememberSaveable { mutableStateOf(false) }
        var size by androidx.compose.runtime.remember { mutableStateOf(IntSize.Zero) }
        fun clamp() {
            if (size == IntSize.Zero) return
            x = x.coerceIn(0f, (maxW - size.width).coerceAtLeast(0f))
            y = y.coerceIn(0f, (maxH - size.height).coerceAtLeast(0f))
        }
        val drag = Modifier.pointerInput(Unit) {
            detectDragGestures { change, d ->
                change.consume()
                x += d.x; y += d.y
                clamp()
            }
        }
        Box(
            Modifier
                .offset { IntOffset(x.coerceAtLeast(0f).roundToInt(), y.coerceAtLeast(0f).roundToInt()) }
                .onSizeChanged {
                    size = it
                    if (x < 0f) { x = maxW - it.width - margin; y = margin }
                    clamp()
                },
        ) {
            if (mini) {
                Box(
                    Modifier
                        .size(52.dp)
                        .background(Color(0xEE2563EB), CircleShape)
                        .then(drag)
                        .pointerInput(Unit) { detectTapGestures(onTap = { mini = false }) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Default.Videocam, tr("Ipakita ang camera ng PC", "Show PC camera"), tint = Color.White)
                }
            } else {
                Column(
                    Modifier
                        .width(with(density) { (maxW * 0.36f).toDp() })
                        .background(Color(0xCC000000), RoundedCornerShape(8.dp))
                        .then(drag)
                        .padding(3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(
                        bitmap = cam.asImageBitmap(),
                        contentDescription = description,
                        modifier = Modifier.fillMaxWidth(),
                        contentScale = ContentScale.FillWidth,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            tr("📷 Camera ng PC", "📷 PC camera"),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                        IconButton(onClick = { mini = true }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Remove, tr("Paliitin", "Minimize"), tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}


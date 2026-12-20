package app.twinkmapper.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import app.twinkmapper.core.EffectCatalog
import app.twinkmapper.core.EffectRenderer
import app.twinkmapper.core.PreviewLayout

/**
 * Предпросмотр эффекта: точки гирлянды на тёмном фоне, цвета считаются так же, как на ленте (см. EffectPreview.kt в core).
 * [renderer] можно подставить свой (генератор эффектов), по умолчанию берётся встроенный эффект [index].
 * При [animate] = false рисуется один кадр (для миниатюр в меню). [contrast] усиливает шум, см. [EffectCatalog.renderer].
 */
@Composable
fun EffectPreview(
    index: Int,
    scale: Int,
    speed: Int,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    cols: Int = 10,
    rows: Int = 7,
    contrast: Int = 100,
    renderer: EffectRenderer = remember(index, contrast) { EffectCatalog.renderer(index, contrast) },
) {
    val layout = remember(cols, rows) { PreviewLayout.grid(cols, rows) }
    val colors = remember(layout) { IntArray(layout.size) }
    var phase by remember(renderer) { mutableIntStateOf(0) }
    val speedNow by rememberUpdatedState(speed)

    if (animate) {
        LaunchedEffect(renderer) {
            val frameNs = EffectCatalog.FRAME_MS * 1_000_000L
            var last = withFrameNanos { it }
            var acc = 0L
            while (true) {
                val now = withFrameNanos { it }
                acc += now - last
                last = now
                val frames = (acc / frameNs).toInt()
                if (frames > 0) {
                    acc -= frames * frameNs
                    phase = EffectCatalog.advance(phase, speedNow, frames.coerceAtMost(10))
                }
            }
        }
    }

    Canvas(modifier) {
        renderer.render(layout, scale, phase, colors)
        val pad = size.minDimension * (if (animate) 0.08f else 0.1f)
        val w = size.width - 2 * pad
        val h = size.height - 2 * pad
        fun pos(k: Int) = Offset(pad + layout.x[k] / 255f * w, pad + layout.y[k] / 255f * h)

        drawRoundRect(Color(0xFF101014), cornerRadius = CornerRadius(size.minDimension * 0.08f))
        if (animate) {
            val wire = Path().apply {
                moveTo(pos(0).x, pos(0).y)
                for (k in 1 until layout.size) lineTo(pos(k).x, pos(k).y)
            }
            drawPath(wire, Color(0xFF2A2A33), style = Stroke(width = 1.5f))
        }
        val r = (minOf(w / (cols - 1).coerceAtLeast(1), h / (rows - 1).coerceAtLeast(1)) * 0.36f).coerceAtLeast(1.5f)
        for (k in 0 until layout.size) drawCircle(Color(colors[k]), r, pos(k))
    }
}

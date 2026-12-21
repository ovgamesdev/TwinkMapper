package app.twinkmapper.ui

import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.cos
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
 * [realLayout] - настоящая раскладка ленты (координаты, как на ленте): точки рисуются по ней с одинаковым масштабом
 * по осям; без неё берётся условная сетка [cols] x [rows]. [keepPhase]: не начинать анимацию заново при смене [renderer].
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
    realLayout: PreviewLayout? = null,
    keepPhase: Boolean = false,
) {
    val grid = remember(cols, rows) { PreviewLayout.grid(cols, rows) }
    val layout = realLayout ?: grid
    val colors = remember(layout) { IntArray(layout.size) }
    // при смене эффекта анимация начинается с нуля; в редакторе (keepPhase) правки идут без скачка кадра
    val phaseKey: Any = if (keepPhase) Unit else renderer
    var phase by remember(phaseKey) { mutableIntStateOf(0) }
    val speedNow by rememberUpdatedState(speed)

    if (animate) {
        LaunchedEffect(phaseKey) {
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

    var yaw by remember { mutableFloatStateOf(0f) }
    // всё, что зависит только от раскладки, не пересчитывается и не создаётся заново на каждом кадре
    val minX = remember(layout) { layout.x.min() }
    val minY = remember(layout) { layout.y.min() }
    val spanX = remember(layout) { maxOf(1, layout.x.max() - minX).toFloat() }
    val spanY = remember(layout) { maxOf(1, layout.y.max() - minY).toFloat() }
    val radius = remember(layout) {
        val z = layout.z
        if (z == null) 0f else (0 until layout.size).maxOf { hypot(layout.x[it] - 128f, z[it] - 128f) }
    }
    val depth = remember(layout) { FloatArray(layout.size) }
    val wire = remember { Path() }
    val turn = if (layout.z == null) Modifier else Modifier.pointerInput(Unit) {
        detectHorizontalDragGestures { change, dx ->
            change.consume()
            yaw -= dx * 0.01f
        }
    }
    Canvas(modifier.then(turn)) {
        renderer.render(layout, scale, phase, colors)
        val pad = size.minDimension * (if (animate) 0.08f else 0.1f)
        val w = size.width - 2 * pad
        val h = size.height - 2 * pad
        // у настоящей раскладки масштаб один по обеим осям, фигура по центру; у сетки - на весь холст
        val fit = if (realLayout != null) minOf(w / spanX, h / spanY) else 0f
        // 3D: поворот вокруг ствола; глубина нужна для порядка и яркости точек
        val z = layout.z
        val sinYaw = sin(yaw)
        val cosYaw = cos(yaw)
        if (z != null) for (k in 0 until layout.size) depth[k] = (layout.x[k] - 128) * sinYaw + (z[k] - 128) * cosYaw
        val fit3 = if (z == null) 0f else minOf(w / maxOf(1f, 2 * radius), h / spanY)
        fun pos(k: Int) = if (z != null) {
            Offset(
                pad + w / 2 + ((layout.x[k] - 128) * cosYaw - (z[k] - 128) * sinYaw) * fit3,
                pad + (h - spanY * fit3) / 2 + (minY + spanY - layout.y[k]) * fit3,
            )
        } else if (realLayout != null) {
            Offset(
                pad + (w - spanX * fit) / 2 + (layout.x[k] - minX) * fit,
                pad + (h - spanY * fit) / 2 + (layout.y[k] - minY) * fit,
            )
        } else {
            Offset(pad + layout.x[k] / 255f * w, pad + layout.y[k] / 255f * h)
        }

        drawRoundRect(Color(0xFF101014), cornerRadius = CornerRadius(size.minDimension * 0.08f))
        if (animate) {
            wire.rewind()
            for (k in 0 until layout.size) {
                val p = pos(k)
                if (k == 0) wire.moveTo(p.x, p.y) else wire.lineTo(p.x, p.y)
            }
            drawPath(wire, Color(0xFF2A2A33), style = Stroke(width = 1.5f))
        }
        val r = if (realLayout != null) {
            // радиус по среднему расстоянию между светодиодами: площадь фигуры на число точек
            (kotlin.math.sqrt(spanX * fit * spanY * fit / layout.size.coerceAtLeast(1)) * 0.3f).coerceIn(2f, 14f)
        } else {
            (minOf(w / (cols - 1).coerceAtLeast(1), h / (rows - 1).coerceAtLeast(1)) * 0.36f).coerceAtLeast(1.5f)
        }
        // плоскую раскладку по глубине сортировать незачем
        val order: Iterable<Int> = if (z == null) 0 until layout.size else (0 until layout.size).sortedBy { depth[it] }
        for (k in order) {
            val alpha = if (z == null) 1f else (0.65f + depth[k] / 300f).coerceIn(0.3f, 1f)
            drawCircle(Color(colors[k]).copy(alpha = alpha), r, pos(k))
        }
    }
}

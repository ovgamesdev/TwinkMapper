package app.twinkmapper.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.dp
import app.twinkmapper.core.Tree3D

class Camera3D {
    var yaw by mutableFloatStateOf(0f)
    var pitch by mutableFloatStateOf(0.15f)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)
    fun set(y: Float, p: Float) { yaw = y; pitch = p }
}

/**
 * Модель: палец крутит её. Касание выбирает точку ([onSelect]). Если задан [onDrag], перетаскивание
 * выбранной точки двигает её: смещение от начала жеста в единицах модели.
 */
@Composable
fun Tree3DView(
    tree: Tree3D,
    modifier: Modifier = Modifier.fillMaxWidth().height(420.dp),
    camera: Camera3D = remember { Camera3D() },
    selected: Int? = null,
    onSelect: (Int?) -> Unit = {},
    onDrag: ((Float, Float) -> Unit)? = null,
    onDragEnd: () -> Unit = {},
) {
    val mid = remember(tree.points.size) { tree.middle() }
    val now by rememberUpdatedState(tree)
    val sel by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    val move by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onDragEnd)
    fun places(w: Float, h: Float): List<Offset> {
        val k = minOf(w, h) / 300f * camera.zoom
        val c = Offset(w / 2, h / 2) + camera.pan
        return now.project(camera.yaw, camera.pitch, mid).map { c + Offset(it.x * k, it.y * k) }
    }
    Canvas(
        modifier.clipToBounds().background(Color(0xFF101418))
            .pointerInput(Unit) {
                detectTapGestures { tap ->
                    val at = places(size.width.toFloat(), size.height.toFloat())
                    val depth = now.project(camera.yaw, camera.pitch, mid)
                    select(at.indices.filter { (at[it] - tap).getDistance() < 20.dp.toPx() }.maxByOrNull { depth[it].depth })
                }
            }
            // один палец - поворот или перенос выбранной точки, два - приближение и сдвиг
            .pointerInput(Unit) {
                awaitEachGesture {
                    val start = awaitFirstDown(requireUnconsumed = false).position
                    val i = sel
                    val onPoint = move != null && i != null && i in now.points.indices &&
                        (places(size.width.toFloat(), size.height.toFloat())[i] - start).getDistance() < 40.dp.toPx()
                    var total = Offset.Zero
                    var active = false
                    var moving = false
                    var pinched = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        if (fingers == 0) break
                        if (fingers >= 2) {
                            if (moving) end()
                            moving = false
                            pinched = true
                            val old = camera.zoom
                            val zoom = (old * event.calculateZoom()).coerceIn(1f, 8f)
                            // точка между пальцами остаётся на месте
                            val focus = event.calculateCentroid(useCurrent = false) - Offset(size.width / 2f, size.height / 2f)
                            camera.zoom = zoom
                            camera.pan = if (zoom == 1f) Offset.Zero
                                else focus + (camera.pan - focus) * (zoom / old) + event.calculatePan()
                            event.changes.forEach { it.consume() }
                        } else if (!pinched) {
                            val change = event.changes.first { it.pressed }
                            val drag = change.positionChange()
                            total += drag
                            if (!active && total.getDistance() > viewConfiguration.touchSlop) {
                                active = true
                                moving = onPoint
                            }
                            if (!active) continue
                            change.consume()
                            if (moving) {
                                val k = minOf(size.width, size.height) / 300f * camera.zoom
                                move?.invoke(total.x / k, total.y / k)
                            } else {
                                camera.set(camera.yaw - drag.x * 0.008f, (camera.pitch + drag.y * 0.008f).coerceIn(-1.5708f, 1.5708f))
                            }
                        }
                    }
                    if (moving) end()
                }
            },
    ) {
        val screen = tree.project(camera.yaw, camera.pitch, mid)
        val at = places(size.width, size.height)
        screen.indices.sortedBy { screen[it].depth }.forEach { i ->
            val near = ((screen[i].depth + 128f) / 256f).coerceIn(0f, 1f)
            val color = if (tree.points[i].doubtful) Color.White else Color.hsv(i * 300f / screen.size, 1f, 1f)
            if (i > 0) drawLine(color.copy(alpha = 0.1f + 0.3f * near), at[i - 1], at[i], 1.dp.toPx())
            drawCircle(color.copy(alpha = 0.25f + 0.75f * near), (1.5f + 1.5f * near).dp.toPx(), at[i])
        }
        selected?.let { s ->
            for (i in s - 1..s + 1) if (i in at.indices) {
                drawCircle(Color.White, (if (i == s) 9 else 5).dp.toPx(), at[i], style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

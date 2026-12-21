package app.twinkmapper.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.twinkmapper.core.Tree3D

class Camera3D {
    var yaw by mutableFloatStateOf(0f)
    var pitch by mutableFloatStateOf(0.15f)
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
        val k = minOf(w, h) / 300f
        return now.project(camera.yaw, camera.pitch, mid).map { Offset(w / 2 + it.x * k, h / 2 + it.y * k) }
    }
    Canvas(
        modifier.background(Color(0xFF101418))
            .pointerInput(Unit) {
                detectTapGestures { tap ->
                    val at = places(size.width.toFloat(), size.height.toFloat())
                    val depth = now.project(camera.yaw, camera.pitch, mid)
                    select(at.indices.filter { (at[it] - tap).getDistance() < 20.dp.toPx() }.maxByOrNull { depth[it].depth })
                }
            }
            .pointerInput(Unit) {
                var moving = false
                var total = Offset.Zero
                detectDragGestures(
                    onDragStart = { start ->
                        val i = sel
                        total = Offset.Zero
                        moving = move != null && i != null && i in now.points.indices &&
                            (places(size.width.toFloat(), size.height.toFloat())[i] - start).getDistance() < 40.dp.toPx()
                    },
                    onDragEnd = { if (moving) end() },
                    onDragCancel = { if (moving) end() },
                ) { change, drag ->
                    change.consume()
                    if (moving) {
                        total += drag
                        val k = minOf(size.width, size.height) / 300f
                        move?.invoke(total.x / k, total.y / k)
                    } else {
                        camera.set(camera.yaw - drag.x * 0.008f, (camera.pitch + drag.y * 0.008f).coerceIn(-1.5708f, 1.5708f))
                    }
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

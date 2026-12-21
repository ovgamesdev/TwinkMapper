package app.twinkmapper.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.twinkmapper.core.Tree3D

/** Вращаемая пальцем модель: по горизонтали - вокруг ствола, по вертикали - наклон. */
@Composable
fun Tree3DView(tree: Tree3D) {
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0.15f) }
    Canvas(
        Modifier.fillMaxWidth().height(420.dp).background(Color(0xFF101418))
            .pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    yaw -= drag.x * 0.008f
                    pitch = (pitch + drag.y * 0.008f).coerceIn(-1.5f, 1.5f)
                }
            },
    ) {
        val screen = tree.project(yaw, pitch)
        val scale = minOf(size.width, size.height) / 300f
        val at = screen.map { Offset(size.width / 2 + it.x * scale, size.height / 2 + it.y * scale) }
        // дальние рисуются первыми и бледнее
        screen.indices.sortedBy { screen[it].depth }.forEach { i ->
            val near = ((screen[i].depth + 128f) / 256f).coerceIn(0f, 1f)
            val color = if (tree.points[i].doubtful) Color.White else Color.hsv(i * 300f / screen.size, 1f, 1f)
            if (i > 0) drawLine(color.copy(alpha = 0.1f + 0.3f * near), at[i - 1], at[i], 1.dp.toPx())
            drawCircle(color.copy(alpha = 0.25f + 0.75f * near), (1.5f + 1.5f * near).dp.toPx(), at[i])
        }
    }
}

package app.twinkmapper.ui

import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.delay
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.LedMapper

internal const val FLAT_SEND_WARNING = "Плоская карта заменит 3D на ленте: объёмные эффекты выключатся. Отправить?"

/** Нижняя панель карты: просмотр или кнопки редактирования. */
@Composable
fun MapPanel(vm: MainViewModel, camera: Camera3D, onScan: () -> Unit) {
    val strip = vm.active ?: return
    vm.viewYaw = camera.yaw
    vm.viewPitch = camera.pitch
    val tree = vm.tree3d
    val show3d = tree != null && !vm.photoView
    val busy = vm.sending || vm.processing || vm.scanChecking
    var confirmFlat by remember { mutableStateOf(false) }
    if (confirmFlat) {
        ConfirmDialog(
            text = FLAT_SEND_WARNING,
            onYes = { confirmFlat = false; vm.send() },
            onDismiss = { confirmFlat = false },
        )
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        val led = vm.selectedLed
        val breaks = remember(tree) { tree?.longLinks()?.size ?: 0 }
        LaunchedEffect(vm.highlightOn, led, strip.id) {
            if (!vm.highlightOn) return@LaunchedEffect
            if (led == null) vm.sendHighlight(null)
            while (led != null) {
                vm.sendHighlight(led)
                delay(2000)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = vm.highlightOn, onClick = vm::toggleHighlight, label = { Text("Подсветка") })
            val filled = if (show3d) tree?.points?.count { it.filled } ?: 0 else 0
            val info = if (led == null) listOfNotNull(
                    "○ $filled".takeIf { filled > 0 },
                    "разрывов: $breaks".takeIf { show3d && breaks > 0 },
                ).joinToString(" · ")
                else "№$led" + if (show3d && tree?.points?.getOrNull(led)?.filled == true) " · достроен" else ""
            Text(info, Modifier.weight(1f))
            if (!vm.editing && tree != null && vm.image != null) {
                TextButton(onClick = { vm.photoView = !vm.photoView }) { Text(if (show3d) "Фото" else "3D") }
            }
        }
        if (vm.editing) {
            var menu by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = vm::undo, enabled = vm.canUndo) { Text("Отменить") }
                OutlinedButton(onClick = vm::redo, enabled = vm.canRedo) { Text("Вернуть") }
                Button(onClick = { vm.finishEdit() }, modifier = Modifier.weight(1f)) { Text("Готово") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Ещё") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Выйти без изменений") },
                            enabled = vm.canUndo,
                            onClick = { menu = false; vm.revertEdit() },
                        )
                    }
                }
            }
            if (show3d) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = vm::placeBetween, enabled = led != null) { Text("Между соседями") }
                    TextButton(onClick = { vm.setFront(camera.yaw); camera.set(0f, camera.pitch) }) { Text("Это перёд") }
                    TextButton(onClick = { camera.set(0f, 0f) }) { Text("Спереди") }
                    TextButton(onClick = { camera.set(1.5708f, 0f) }) { Text("Сбоку") }
                    TextButton(onClick = { camera.set(0f, 1.5708f) }) { Text("Сверху") }
                }
            } else {
                BottomPanel(vm, onScan)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::startEdit, enabled = !busy && (tree != null || vm.image != null)) { Text("Редактировать") }
                val ready = show3d || vm.image != null && LedMapper.coversStrip(vm.anchors, strip.ledCount, strip.skipFirst)
                Button(
                    onClick = {
                        if (tree == null) vm.send() else if (show3d) vm.sendTree3d(tree) else confirmFlat = true
                    },
                    enabled = ready && !busy,
                    modifier = Modifier.weight(1f),
                ) { Text(if (show3d) "Отправить 3D" else "Отправить на ленту") }
            }
            if (vm.sending) OutlinedButton(onClick = vm::cancelSend) { Text("Остановить") }
        }
    }
}

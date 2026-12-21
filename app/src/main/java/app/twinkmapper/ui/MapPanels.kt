package app.twinkmapper.ui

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
    Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        val led = vm.selectedLed
        LaunchedEffect(vm.highlightOn, led, strip.id) {
            if (!vm.highlightOn) return@LaunchedEffect
            if (led == null) vm.sendHighlight(null)
            while (led != null) {
                vm.sendHighlight(led)
                delay(2000)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = vm.highlightOn, onClick = vm::toggleHighlight, label = { Text("Подсветка на ёлке") })
            if (led != null) Text("Светодиод №$led")
        }
        if (tree != null && vm.image != null && !vm.editing) {
            TextButton(onClick = { vm.photoView = !vm.photoView }) { Text(if (show3d) "Показать фото" else "Показать 3D") }
        }
        if (vm.editing) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::undo, enabled = vm.canUndo) { Text("Отменить") }
                OutlinedButton(onClick = vm::redo, enabled = vm.canRedo) { Text("Вернуть") }
                Button(onClick = { vm.finishEdit() }) { Text("Готово") }
            }
            TextButton(onClick = vm::revertEdit, enabled = vm.canUndo) { Text("Выйти без изменений") }
            if (show3d) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { camera.set(0f, 0f) }) { Text("Спереди") }
                    OutlinedButton(onClick = { camera.set(1.5708f, 0f) }) { Text("Сбоку") }
                    OutlinedButton(onClick = { camera.set(0f, 1.5708f) }) { Text("Сверху") }
                }
                OutlinedButton(onClick = vm::placeBetween, enabled = vm.selectedLed != null, modifier = Modifier.fillMaxWidth()) {
                    Text("Поставить между соседями")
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

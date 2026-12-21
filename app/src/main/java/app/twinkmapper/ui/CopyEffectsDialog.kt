package app.twinkmapper.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.GenEffect

/**
 * Копирование своих эффектов на другую ленту. [selected] - эффект, выбранный в списке (null - предлагать только все).
 * Эффекты пишутся в свободные слоты выбранной ленты, её занятые слоты не меняются.
 */
@Composable
fun CopyEffectsDialog(vm: MainViewModel, selected: GenEffect?, onDismiss: () -> Unit) {
    val d = vm.device
    val others = vm.strips.filter { it.id != vm.activeId }
    val mine = d.userFx?.slots?.filterNotNull().orEmpty()
    var targetId by remember { mutableStateOf(others.firstOrNull()?.id) }
    var all by remember { mutableStateOf(selected == null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Копировать на другую ленту") },
        text = {
            Column {
                Text("Лента-получатель", style = MaterialTheme.typography.titleSmall)
                others.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { targetId = s.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = targetId == s.id, onClick = { targetId = s.id })
                        Text("${s.name} (${s.host})")
                    }
                }
                Text("Что копировать", style = MaterialTheme.typography.titleSmall)
                if (selected != null) {
                    Row(Modifier.fillMaxWidth().clickable { all = false }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = !all, onClick = { all = false })
                        Text("Только «${selected.name}»")
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { all = true }, verticalAlignment = Alignment.CenterVertically) {
                    if (selected != null) RadioButton(selected = all, onClick = { all = true })
                    Text("Все свои эффекты (${mine.size})")
                }
                Text(
                    "Эффекты запишутся в свободные слоты той ленты, её занятые слоты не изменятся. " +
                        "Лента должна быть включена и в той же сети.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = targetId != null && !d.transferBusy,
                onClick = {
                    val strip = others.firstOrNull { it.id == targetId }
                    if (strip != null) d.copyEffectsTo(strip, if (all || selected == null) mine else listOf(selected))
                    onDismiss()
                },
            ) { Text("Копировать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

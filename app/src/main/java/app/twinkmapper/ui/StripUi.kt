package app.twinkmapper.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.MapSummary
import app.twinkmapper.core.Strip

/**
 * Короткий переключатель лент для всех вкладок. Выбор переключает всё сразу: настройки, эффекты и карту.
 * Пока идёт отправка или скан, переключатель заблокирован. Если лента одна, строка не показывается.
 */
@Composable
fun StripBar(vm: MainViewModel, modifier: Modifier = Modifier) {
    if (vm.strips.size < 2) return
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        vm.strips.forEach { st ->
            FilterChip(
                selected = st.id == vm.activeId,
                onClick = { vm.selectStrip(st.id) },
                enabled = !vm.busy || st.id == vm.activeId,
                label = { Text(st.name) },
            )
        }
    }
}

/** Состояние карты одной строкой: «Карта: 120 из 120 · отправлена». */
fun mapLine(m: MapSummary?): String = when {
    m == null -> "Карты нет"
    m.sent -> "Карта: ${m.placed} из ${m.total} · отправлена на ленту"
    m.placed == 0 -> "Карта пуста"
    m.complete -> "Карта: ${m.placed} из ${m.total} · не отправлена"
    else -> "Карта: ${m.placed} из ${m.total} точек · не отправлена"
}

/** Что известно про первый светодиод: с прошивки (изменить нельзя) или вручную (старая прошивка). */
fun firstLedLine(s: Strip): String? = when {
    s.firmwareSkipFirst == true -> "первый светодиод отключён (по прошивке)"
    s.firmwareSkipFirst == false -> null
    s.manualSkipFirst -> "первый светодиод отключён (отмечено вручную)"
    else -> null
}

@Composable
fun StripCard(
    strip: Strip,
    selected: Boolean,
    connected: Boolean,
    summary: MapSummary?,
    uploaded: String?,
    line3d: String?,
    enabled: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled && !selected, onClick = onSelect),
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                if (selected) "${strip.name} · выбрана" else strip.name,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                buildString {
                    append(strip.host).append(" · ").append(strip.ledCount).append(" светодиодов")
                    if (selected) append(if (connected) " · на связи" else " · нет связи")
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            firstLedLine(strip)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val kind = uploaded ?: if (summary?.sent == true) "flat" else null
            if (kind != null) {
                Text(
                    if (kind == "3d") "На ленте: 3D-ёлка" else "На ленте: плоская карта (фото)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(line3d ?: mapLine(summary), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row {
                TextButton(onClick = onRename) { Text("Переименовать") }
                TextButton(onClick = onRemove, enabled = enabled) { Text("Удалить") }
            }
        }
    }
}

@Composable
fun RenameStripDialog(strip: Strip, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember(strip.id) { mutableStateOf(strip.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Название ленты") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
fun RemoveStripDialog(strip: Strip, onYes: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Убрать «${strip.name}»?") },
        text = { Text("Лента пропадёт из списка вместе с её картой в приложении. Сама лента и записанные в неё координаты не изменятся. Найти её снова можно поиском.") },
        confirmButton = { TextButton(onClick = onYes) { Text("Убрать") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

package app.twinkmapper.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.twinkmapper.DeviceController
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.GenEditor
import app.twinkmapper.core.GenEffect
import app.twinkmapper.core.GenEngine
import app.twinkmapper.core.GenExamples
import app.twinkmapper.core.GenRenderer
import app.twinkmapper.core.GenShare
import app.twinkmapper.core.GtEffects
import kotlinx.coroutines.delay

/** Как часто освежать черновик: лента держит его 30 секунд после последнего пакета. */
private const val DRAFT_KEEPALIVE_MS = 10_000L

/**
 * Редактор эффекта-генератора. Любая правка сразу уходит на ленту как черновик (в EEPROM не пишется),
 * на ленту в память эффект попадает только по «Сохранить». Предпросмотр считается тем же движком, что и лента.
 */
@Composable
fun GenEditorScreen(vm: MainViewModel) {
    val d = vm.device
    val ed = d.editing ?: return
    val e = ed.effect
    var confirmClose by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (ed.changed) {
            confirmClose = true
        } else {
            d.closeEditing()
        }
    }

    BackHandler { close() }
    // лента показывает черновик 30 секунд после последнего пакета: пока редактор открыт, освежаем его
    // только пока приложение на экране: в фоне Android может запретить сеть (ошибка EPERM)
    @Suppress("DEPRECATION")
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                d.keepDraft() // сразу после возвращения лента снова показывает черновик
                delay(DRAFT_KEEPALIVE_MS)
            }
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (ed.original == null) "Новый эффект" else "Эффект «${ed.original.name}»",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        Text("слот ${ed.slot + 1} из ${d.userFx?.slots?.size ?: GtEffects.SLOTS}", style = MaterialTheme.typography.bodySmall)
    }

    // ---------- предпросмотр ----------
    val real = remember(vm.anchors, vm.image, vm.ledCount, vm.skipFirst, vm.settings.flipY, vm.tree3d, vm.activeId?.let { vm.uploadedKind(it) }) { vm.previewLayout() }
    var useReal by rememberSaveable { mutableStateOf(true) }
    EffectPreview(
        0, e.scale, e.speed, Modifier.fillMaxWidth().height(200.dp),
        renderer = remember(e) { GenRenderer(e) }, realLayout = if (useReal) real else null, keepPhase = true,
    )
    if (real != null) {
        SwitchRow("Раскладка моей ленты", useReal) { useReal = it }
    } else {
        Text(
            "Карта ленты не готова: показана условная сетка.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Text(
        "Правки сразу видны на ленте. В память ленты эффект попадает по кнопке «Сохранить».",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    // ---------- имя и тип ----------
    OutlinedTextField(
        value = e.name,
        onValueChange = { if (GenEditor.nameFits(it)) d.editEffect(e.copy(name = it)) },
        label = { Text("Название (до ${GenEngine.NAME_LEN - 1} байт)") },
        singleLine = true,
        isError = e.name.isBlank(),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GenEditor.TYPE_NAMES.forEachIndexed { t, label ->
            FilterChip(selected = e.type == t, onClick = { d.editEffect(GenEditor.withType(e, t)) }, label = { Text(label) })
        }
    }

    // ---------- параметры формы ----------
    if (GenEditor.hasShape(e.type, GenEditor.lineMode(e))) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GenEditor.SHAPE_NAMES.forEachIndexed { s, label ->
                FilterChip(selected = (e.flags and 3) == s, onClick = { d.editEffect(GenEditor.withShape(e, s)) }, label = { Text(label) })
            }
        }
    }
    if (GenEditor.hasDirection(e.type)) {
        SwitchRow("Обратное направление", (e.flags and GenEditor.FLAG_REVERSE) != 0) { d.editEffect(GenEditor.withReverse(e, it)) }
        if (e.type == 0) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GenEditor.LINE_MODES.forEach { (mode, name) ->
                    FilterChip(selected = GenEditor.lineMode(e) == mode, onClick = { d.editEffect(GenEditor.withLineMode(e, mode)) }, label = { Text(name) })
                }
            }
            val hint = when (GenEditor.lineMode(e)) {
                8 -> "Масштаб - число лучей. Нужна 3D-карта."
                16 -> "Масштаб - число колец."
                32 -> "Масштаб - толщина плоскости. Нужна 3D-карта."
                64 -> "Масштаб - длина хлопьев, у каждого свой цвет из палитры."
                else -> null
            }
            hint?.let { Text(it) }
        }
    }
    if (e.type == GenEngine.NOISE) {
        SwitchRow("Две октавы (детальнее, медленнее)", e.p[0] != 0) { d.editEffect(GenEditor.withParam(e, 0, if (it) 1 else 0)) }
    }
    for (p in GenEditor.params(e.type, GenEditor.lineMode(e))) {
        val value = if (e.type == GenEngine.NOISE) GenEditor.noiseContrast(e) else e.p[p.index]
        SliderRow(p.label, value, p.min, p.max, { d.editEffect(GenEditor.withParam(e, p.index, it)) })
    }
    SliderRow("Масштаб", e.scale, 0, 255, { d.editEffect(e.copy(scale = it)) })
    SliderRow("Скорость", e.speed, 0, 255, { d.editEffect(e.copy(speed = it)) })
    SwitchRow("Избранный (участвует в автосмене)", e.fav) { d.editEffect(e.copy(fav = it)) }

    HorizontalDivider()
    PaletteEditor(d, e)
    HorizontalDivider()

    // ---------- шаблоны и действия ----------
    var templates by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { templates = true }, modifier = Modifier.fillMaxWidth()) { Text("Начать с шаблона") }
        DropdownMenu(expanded = templates, onDismissRequest = { templates = false }) {
            GenExamples.all.forEach { t ->
                DropdownMenuItem(
                    text = { Text(t.name) },
                    leadingIcon = {
                        EffectPreview(
                            0, t.scale, t.speed, Modifier.size(40.dp),
                            animate = false, cols = 6, rows = 6, renderer = remember(t) { GenRenderer(t) },
                        )
                    },
                    // имя и избранное остаются свои, форма, палитра, масштаб и скорость берутся из шаблона
                    onClick = { templates = false; d.editEffect(t.copy(name = e.name, fav = e.fav)) },
                )
            }
        }
    }
    // обмен эффектом строкой: отправить текстом или вставить из буфера обмена
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, GenShare.shareText(e))
                }
                context.startActivity(Intent.createChooser(send, "Поделиться эффектом"))
            },
            enabled = e.isValid(),
            modifier = Modifier.weight(1f),
        ) { Text("Поделиться") }
        OutlinedButton(
            onClick = {
                val fx = GenShare.decode(clipboard.getText()?.text.orEmpty())
                if (fx == null) {
                    Toast.makeText(context, "В буфере обмена нет строки эффекта (GTFX1:...)", Toast.LENGTH_SHORT).show()
                } else {
                    d.editEffect(fx)
                    Toast.makeText(context, "Эффект «${fx.name}» вставлен, проверьте и сохраните", Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.weight(1f),
        ) { Text("Вставить") }
    }
    if (d.editorBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Button(
            onClick = d::saveEditing,
            enabled = GenEditor.canSave(e) && !d.editorBusy,
            modifier = Modifier.weight(1f),
        ) { Text("Сохранить") }
        OutlinedButton(onClick = close, enabled = !d.editorBusy, modifier = Modifier.weight(1f)) { Text("Закрыть") }
    }
    if (ed.original != null) {
        TextButton(onClick = { confirmDelete = true }, enabled = !d.editorBusy, modifier = Modifier.fillMaxWidth()) {
            Text("Удалить эффект", color = MaterialTheme.colorScheme.error)
        }
    }

    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text("Закрыть без сохранения?") },
            text = { Text("Правки будут потеряны, лента вернётся к выбранному эффекту.") },
            confirmButton = { TextButton(onClick = { confirmClose = false; d.closeEditing() }) { Text("Закрыть") } },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("Продолжить правку") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Удалить эффект «${ed.original?.name}»?") },
            text = { Text("Он пропадёт из памяти ленты и из автосмены.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; d.deleteEditing() }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Отмена") } },
        )
    }
}

/** Палитра эффекта: полоса с точками, выбор точки, позиция и цвет по каналам, готовые палитры за основу. */
@Composable
private fun PaletteEditor(d: DeviceController, e: GenEffect) {
    var sel by remember { mutableIntStateOf(0) }
    val i = sel.coerceIn(0, e.points.lastIndex)
    val pt = e.points[i]
    val pal = remember(e.points) { GenEngine.buildPalette(e) }

    Text("Палитра", style = MaterialTheme.typography.titleMedium)
    Canvas(Modifier.fillMaxWidth().height(36.dp)) {
        val steps = 64
        val w = size.width / steps
        for (k in 0 until steps) {
            val c = GenEngine.colorAt(pal, k * 255 / (steps - 1))
            drawRect(Color(0xFF000000.toInt() or c), Offset(k * w, 0f), androidx.compose.ui.geometry.Size(w + 1f, size.height - 8f))
        }
        // метки точек под полосой; выбранная выше остальных
        e.points.forEachIndexed { k, p ->
            val x = p.pos / 255f * size.width
            val top = if (k == i) size.height - 16f else size.height - 8f
            drawRect(
                if (k == i) Color.White else Color.Gray,
                Offset((x - 2f).coerceAtLeast(0f), top),
                androidx.compose.ui.geometry.Size(4f, size.height - top),
            )
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        e.points.forEachIndexed { k, p ->
            FilterChip(
                selected = k == i,
                onClick = { sel = k },
                label = { Text("${k + 1}") },
                leadingIcon = {
                    Box(Modifier.size(14.dp).background(Color(p.r, p.g, p.b)).border(1.dp, MaterialTheme.colorScheme.outline))
                },
            )
        }
        OutlinedButton(
            onClick = { GenEditor.addPoint(e)?.let { (ne, at) -> sel = at; d.editEffect(ne) } },
            enabled = e.points.size < GenEngine.MAX_PTS && GenEditor.addPoint(e) != null,
        ) { Text("+ точка") }
        OutlinedButton(
            onClick = { GenEditor.removePoint(e, i)?.let { sel = (i - 1).coerceAtLeast(0); d.editEffect(it) } },
            enabled = e.points.size > 2,
        ) { Text("Убрать") }
    }
    SliderRow("Позиция точки ${i + 1}", pt.pos, 0, 255, { d.editEffect(GenEditor.setPoint(e, i, pos = it)) })
    SliderRow("Красный", pt.r, 0, 255, { d.editEffect(GenEditor.setPoint(e, i, r = it)) })
    SliderRow("Зелёный", pt.g, 0, 255, { d.editEffect(GenEditor.setPoint(e, i, g = it)) })
    SliderRow("Синий", pt.b, 0, 255, { d.editEffect(GenEditor.setPoint(e, i, b = it)) })

    var builtin by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { builtin = true }, modifier = Modifier.fillMaxWidth()) { Text("Взять палитру встроенного эффекта") }
        DropdownMenu(expanded = builtin, onDismissRequest = { builtin = false }) {
            (0 until BUILTIN_PALETTES).forEach { p ->
                DropdownMenuItem(
                    text = { Text(GtEffects.names[p].removeSuffix("_grad")) },
                    onClick = { builtin = false; sel = 0; d.editEffect(GenEditor.withBuiltinPalette(e, p)) },
                )
            }
        }
    }
}

/** Палитр у встроенных эффектов (ACTIVE_PALETTES в прошивке): названия берутся из первой половины списка эффектов. */
private const val BUILTIN_PALETTES = 11

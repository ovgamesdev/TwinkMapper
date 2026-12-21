package app.twinkmapper.ui

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.Add
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.Anchor
import app.twinkmapper.core.LedMapper
import app.twinkmapper.data.Settings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel) {
    var showSettings by remember { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf(false) }
    var confirmScan by remember { mutableStateOf(false) }
    val startScan: () -> Unit = { if (vm.anchors.isEmpty() && vm.tree3d == null) vm.startScanFlow() else confirmScan = true }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.openImage(uri)
    }
    val openPicker = { picker.launch(arrayOf("image/*")) }

    BackHandler(enabled = vm.editorFullscreen && !vm.scanScreenOpen) { vm.editorFullscreen = false }

    val n = vm.ledCount
    val path = remember(vm.anchors, n) { LedMapper.interpolate(vm.anchors, n) }

    if (vm.scanScreenOpen) {
        ScanScreen(vm)
    } else if (vm.treeOpen) {
        TreeScreen(vm)
    } else if (vm.active == null) {
        NoStripScreen(vm)
    } else {
        val camera = remember { Camera3D() }
        BackHandler(vm.editing) { vm.finishEdit() }
        Scaffold(
            topBar = {
                if (!vm.editorFullscreen) {
                    TopAppBar(
                        title = { Text(vm.active?.name?.let { "Карта: $it" } ?: "Карта светодиодов") },
                        actions = {
                            var addMenu by remember { mutableStateOf(false) }
                            val free = !vm.scanChecking && !vm.processing && !vm.sending
                            androidx.compose.foundation.layout.Box {
                                IconButton(onClick = { addMenu = true }, enabled = free) {
                                    Icon(Icons.Default.Add, contentDescription = "Новая карта")
                                }
                                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                                    DropdownMenuItem(text = { Text("Инструкция") }, onClick = { addMenu = false; vm.helpOpen = true })
                                    DropdownMenuItem(text = { Text("Скан камерой") }, onClick = { addMenu = false; startScan() })
                                    DropdownMenuItem(text = { Text("Ёлка: скан с разных сторон") }, onClick = { addMenu = false; vm.openTree() })
                                    DropdownMenuItem(
                                        text = { Text("Открыть фото") },
                                        onClick = {
                                            addMenu = false
                                            if (vm.anchors.isEmpty() && vm.tree3d == null) openPicker() else confirmOpen = true
                                        },
                                    )
                                }
                            }
                            IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, contentDescription = "Настройки") }
                        },
                    )
                }
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                if (!vm.editorFullscreen) StripBar(vm, Modifier.padding(horizontal = 12.dp))
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val tree = vm.tree3d
                    if (tree != null && !vm.photoView) {
                        Tree3DView(
                            tree,
                            Modifier.fillMaxSize(),
                            camera = camera,
                            selected = vm.selectedLed,
                            onSelect = vm::select,
                            onDrag = if (vm.editing) vm::drag3d else null,
                            onDragEnd = vm::drag3dEnd,
                        )
                        Surface(
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        ) {
                            TextButton(onClick = { vm.editorFullscreen = !vm.editorFullscreen }) {
                                Text(if (vm.editorFullscreen) "Свернуть" else "На весь экран")
                            }
                        }
                    } else if (vm.image == null) {
                        Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("Отсканируйте ленту камерой или откройте фото гирлянды, где видны все светодиоды", textAlign = TextAlign.Center)
                            Button(onClick = startScan, enabled = !vm.scanChecking) { Text("Скан камерой") }
                            OutlinedButton(onClick = openPicker) { Text("Открыть фото") }
                            OutlinedButton(onClick = vm::openTree) { Text("Ёлка: скан с нескольких сторон") }
                        }
                    } else {
                        PhotoCanvas(
                            image = vm.image,
                            anchors = vm.anchors,
                            path = path,
                            selectedLed = vm.selectedLed,
                            onSelect = vm::select,
                            onTapEmpty = { x, y -> if (vm.editing) vm.tapEmpty(x, y) },
                            onMove = { led, x, y -> if (vm.editing) vm.moveAnchor(led, x, y) },
                            onMoveEnd = vm::moveFinished,
                            roiMode = vm.roiMode,
                            roi = vm.roi,
                            onRoi = vm::updateRoi,
                            refitKey = vm.editorFullscreen,
                        )
                        Surface(
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        ) {
                            TextButton(onClick = { vm.editorFullscreen = !vm.editorFullscreen }) {
                                Text(if (vm.editorFullscreen) "Свернуть" else "На весь экран")
                            }
                        }
                    }
                }
                MapPanel(vm, camera, onScan = startScan)
            }
        }
    }

    if (confirmOpen) {
        ConfirmDialog(
            text = "Новое фото сбросит расставленные точки ленты «${vm.active?.name}»." +
                (if (vm.tree3d != null) " Сохранённая 3D-модель с ручными правками будет удалена." else "") + " Продолжить?",
            onYes = { confirmOpen = false; openPicker() },
            onDismiss = { confirmOpen = false },
        )
    }
    if (confirmScan) {
        ConfirmDialog(
            text = "Новый скан заменит расставленные точки и фото ленты «${vm.active?.name}»." +
                (if (vm.tree3d != null) " Сохранённая 3D-модель с ручными правками будет удалена." else "") + " Продолжить?",
            onYes = { confirmScan = false; vm.startScanFlow() },
            onDismiss = { confirmScan = false },
        )
    }
    if (showSettings) {
        SettingsDialog(
            settings = vm.settings,
            onSave = { vm.updateSettings(it); showSettings = false },
            onDismiss = { showSettings = false },
        )
    }
}

/** Лент ещё нет: карту строить не для чего. Ленты ищутся и выбираются на вкладке «Лента». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoStripScreen(vm: MainViewModel) {
    Scaffold(topBar = { TopAppBar(title = { Text("Карта светодиодов") }) }) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text("У каждой ленты своя карта. Сначала найдите ленту в сети.", textAlign = TextAlign.Center)
            Button(onClick = vm.device::search, enabled = !vm.device.searching) { Text("Найти ленты") }
        }
    }
}

/** Шаги между точками, по кругу по нажатию на кнопку. */
private val STEPS = listOf(1, 2, 5, 10)

/**
 * Нижняя панель редактора. Постоянно видно только нужное при расстановке точек: номер, шаг, подсказка, отправка.
 * Остальное (скан, рамка поиска, очистка, подробности) раскрывается кнопкой «Ещё», чтобы фото занимало больше места.
 */
@Composable
internal fun BottomPanel(vm: MainViewModel, onScan: () -> Unit) {
    val s = vm.settings
    val strip = vm.active ?: return
    val n = strip.ledCount
    val skipFirst = strip.skipFirst
    val complete = LedMapper.coversStrip(vm.anchors, n, skipFirst)
    val placed = vm.anchors.count { it.led in 0 until n }
    var confirmClear by remember { mutableStateOf(false) }
    var showShift by remember { mutableStateOf(false) }
    var confirmFlat by remember { mutableStateOf(false) }
    if (confirmFlat) {
        ConfirmDialog(
            text = FLAT_SEND_WARNING,
            onYes = { confirmFlat = false; vm.send() },
            onDismiss = { confirmFlat = false },
        )
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val busy = vm.sending || vm.processing || vm.scanChecking
    val detected = vm.anchors.count { it.kind == Anchor.DETECTED }
    val doubtful = vm.anchors.count { it.kind == Anchor.DOUBTFUL }
    val manual = vm.anchors.count { it.kind == Anchor.MANUAL }

    Surface(tonalElevation = 3.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("№", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(
                    onClick = { vm.changeNextLed(vm.nextLed - 1) },
                    enabled = !vm.sending,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(40.dp),
                ) { Text("−") }
                Text(
                    if (vm.nextLed in 0 until n) "${vm.nextLed}" else "—",
                    modifier = Modifier.widthIn(min = 36.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium,
                )
                OutlinedButton(
                    onClick = { vm.changeNextLed(vm.nextLed + 1) },
                    enabled = !vm.sending,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(40.dp),
                ) { Text("+") }
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = { vm.setStep(STEPS[(STEPS.indexOf(s.step) + 1) % STEPS.size]) },
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) { Text("Шаг ${s.step}") }
                TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (expanded) "Меньше" else "Ещё")
                }
            }

            val hint = when {
                complete && skipFirst -> "Точек: $placed, светодиодов: $n. Первый светодиод отключён, точка №0 не нужна."
                complete -> "Точек: $placed, светодиодов: $n. Между точками — линейно."
                else -> {
                    val need = buildList {
                        if (!skipFirst && vm.anchors.none { it.led == 0 }) add("№0")
                        if (vm.anchors.none { it.led == n - 1 }) add("№${n - 1}")
                    }.joinToString(" и ")
                    "Точек: $placed из $n. Нужна точка для $need."
                }
            }
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = if (complete) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )

            if (vm.processing || vm.scanChecking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    if (vm.processing) "Расшифровываю скан…" else "Проверяю ленту…",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (vm.roiMode) {
                Text("Проведите пальцем по фото, выделяя область с лентой", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::applyRoi, enabled = vm.roi != null) { Text("Искать здесь") }
                    OutlinedButton(onClick = vm::cancelRoi) { Text("Отмена") }
                }
            }

            if (expanded) {
                Column(
                    Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Новая прошивка сама сообщает, отключён ли первый светодиод. Отметка вручную нужна только для старой.
                    if (!strip.skipFirstFromFirmware) {
                        if (!skipFirst && vm.anchors.isNotEmpty() && vm.anchors.none { it.led == 0 }) {
                            OutlinedButton(onClick = { vm.setSkipFirst(true) }, enabled = !busy) {
                                Text("Первый светодиод отключён: пропустить №0")
                            }
                        } else if (strip.manualSkipFirst) {
                            TextButton(onClick = { vm.setSkipFirst(false) }, enabled = !busy) { Text("Вернуть точку №0") }
                        }
                    }

                    if (detected + doubtful > 0) {
                        Text(
                            "Найдено сканом: $detected (зелёные), сомнительных: $doubtful (красные), вручную: $manual (голубые)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onScan, enabled = !busy) {
                            Text(if (vm.hasScanFrames) "Пересканировать" else "Скан камерой")
                        }
                        if (doubtful > 0) {
                            OutlinedButton(onClick = vm::removeDoubtful, enabled = !busy) { Text("Убрать сомнительные ($doubtful)") }
                        }
                    }
                    if (!vm.roiMode && vm.hasScanFrames) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = vm::startRoi, enabled = !busy) { Text("Рамка поиска") }
                            if (vm.roi != null) OutlinedButton(onClick = vm::resetRoi, enabled = !busy) { Text("Без рамки") }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showShift = true }, enabled = vm.anchors.isNotEmpty() && !busy) { Text("Сдвинуть номера…") }
                        OutlinedButton(onClick = { confirmClear = true }, enabled = vm.anchors.isNotEmpty() && !vm.sending) { Text("Очистить все") }
                    }

                    Text(
                        "Лента: ${strip.name} (${strip.host})" + if (vm.mapSent) ". Эта карта уже записана в ленту и после этого не менялась." else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (vm.sending) {
                LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = vm::cancelSend, modifier = Modifier.fillMaxWidth()) { Text("Остановить") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val sel = vm.selectedLed
                    if (sel != null) {
                        OutlinedButton(onClick = vm::deleteSelected) { Text("Удалить №$sel") }
                    }
                    Button(
                        onClick = { if (vm.tree3d == null) vm.send() else confirmFlat = true },
                        enabled = complete && vm.image != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (vm.mapSent) "Отправить ещё раз" else "Отправить на ленту")
                    }
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            text = "Убрать все точки?",
            onYes = { confirmClear = false; vm.clearAll() },
            onDismiss = { confirmClear = false },
        )
    }
    if (showShift) ShiftDialog(vm) { showShift = false }
}

/**
 * Сдвиг номеров всех точек без перестановки: например, на −1, если фото сделано с нулевым светодиодом,
 * а потом он был отключён и точка на нём больше не нужна (она выйдет за ленту и удалится).
 */
@Composable
private fun ShiftDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    var delta by remember { mutableStateOf(if (vm.skipFirst) -1 else 0) }
    val n = vm.ledCount
    val inRange = vm.anchors.filter { it.led in 0 until n }
    val lost = vm.shiftLost(delta)
    val moved = LedMapper.shiftNumbers(vm.anchors, delta, n)
    val step = Modifier.size(40.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Сдвинуть номера") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Все точки получат новые номера, положение на фото не меняется. " +
                        "Например, −1: фото сделано с нулевым светодиодом, а потом его отключили.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedButton(onClick = { delta -= 10 }, contentPadding = PaddingValues(0.dp), modifier = step) { Text("−10") }
                    OutlinedButton(onClick = { delta -= 1 }, contentPadding = PaddingValues(0.dp), modifier = step) { Text("−1") }
                    Text(
                        LedMapper.signed(delta),
                        modifier = Modifier.widthIn(min = 44.dp),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    OutlinedButton(onClick = { delta += 1 }, contentPadding = PaddingValues(0.dp), modifier = step) { Text("+1") }
                    OutlinedButton(onClick = { delta += 10 }, contentPadding = PaddingValues(0.dp), modifier = step) { Text("+10") }
                }
                if (moved.isNotEmpty() && inRange.isNotEmpty()) {
                    Text(
                        "Точки №${inRange.first().led}…№${inRange.last().led} получат номера №${moved.first().led}…№${moved.last().led}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (lost > 0) {
                    Text(
                        "За пределы ленты (№0–№${n - 1}) выйдет и будет удалено точек: $lost",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.shiftNumbers(delta); onDismiss() },
                enabled = delta != 0 && lost < inRange.size,
            ) { Text("Сдвинуть") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
internal fun ConfirmDialog(text: String, onYes: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onYes) { Text("Да") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/**
 * Настройки карты. Всё, что зависит от ленты (адрес, число светодиодов, «первый отключён»), здесь убрано:
 * ленты выбираются на вкладке «Лента», число светодиодов и первый светодиод приложение берёт с прошивки.
 */
@Composable
private fun SettingsDialog(
    settings: Settings,
    onSave: (Settings) -> Unit,
    onDismiss: () -> Unit,
) {
    var interval by remember { mutableStateOf(settings.intervalMs.toString()) }
    var flipY by remember { mutableStateOf(settings.flipY) }
    var scanSlot by remember { mutableStateOf(settings.scanSlotMs.toString()) }
    var scanBri by remember { mutableStateOf(settings.scanBri.toString()) }
    val number = KeyboardOptions(keyboardType = KeyboardType.Number)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки карты") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Общие для всех лент", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(interval, { interval = it.filter(Char::isDigit) }, label = { Text("Пауза между пакетами, мс (60–1000), только для старой прошивки") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(scanSlot, { scanSlot = it.filter(Char::isDigit) }, label = { Text("Слот скана, мс (40–250)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(scanBri, { scanBri = it.filter(Char::isDigit) }, label = { Text("Яркость при скане (1–255)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Верх фото = большой Y", Modifier.weight(1f))
                    Switch(checked = flipY, onCheckedChange = { flipY = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    settings.copy(
                        intervalMs = interval.toIntOrNull() ?: settings.intervalMs,
                        flipY = flipY,
                        scanSlotMs = scanSlot.toIntOrNull() ?: settings.scanSlotMs,
                        scanBri = scanBri.toIntOrNull() ?: settings.scanBri,
                    ),
                )
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

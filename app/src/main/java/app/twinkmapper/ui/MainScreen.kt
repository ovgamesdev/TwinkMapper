package app.twinkmapper.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    val snackbar = remember { SnackbarHostState() }
    var showSettings by remember { mutableStateOf(false) }
    var confirmOpen by remember { mutableStateOf(false) }
    var confirmScan by remember { mutableStateOf(false) }
    val startScan: () -> Unit = { if (vm.anchors.isEmpty()) vm.startScanFlow() else confirmScan = true }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.openImage(uri)
    }
    val openPicker = { picker.launch(arrayOf("image/*")) }

    val msg = vm.message
    LaunchedEffect(msg) {
        if (msg != null) {
            snackbar.showSnackbar(msg, duration = SnackbarDuration.Long)
            vm.messageShown()
        }
    }

    val n = vm.settings.ledCount
    val path = remember(vm.anchors, n) { LedMapper.interpolate(vm.anchors, n) }

    if (vm.scanScreenOpen) {
        ScanScreen(vm)
    } else {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Карта светодиодов") },
                    actions = {
                        TextButton(onClick = startScan, enabled = !vm.scanChecking && !vm.processing && !vm.sending) { Text("Скан") }
                        TextButton(onClick = { if (vm.anchors.isEmpty()) openPicker() else confirmOpen = true }) { Text("Фото") }
                        IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, contentDescription = "Настройки") }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (vm.image == null) {
                        Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("Отсканируйте ленту камерой или откройте фото гирлянды, где видны все светодиоды", textAlign = TextAlign.Center)
                            Button(onClick = startScan, enabled = !vm.scanChecking) { Text("Скан камерой") }
                            OutlinedButton(onClick = openPicker) { Text("Открыть фото") }
                        }
                    } else {
                        PhotoCanvas(
                            image = vm.image,
                            anchors = vm.anchors,
                            path = path,
                            selectedLed = vm.selectedLed,
                            onSelect = vm::select,
                            onTapEmpty = vm::tapEmpty,
                            onMove = vm::moveAnchor,
                            onMoveEnd = vm::moveFinished,
                            roiMode = vm.roiMode,
                            roi = vm.roi,
                            onRoi = vm::updateRoi,
                        )
                    }
                }
                BottomPanel(vm, onScan = startScan)
            }
        }
    }

    if (confirmOpen) {
        ConfirmDialog(
            text = "Новое фото сбросит расставленные точки. Продолжить?",
            onYes = { confirmOpen = false; openPicker() },
            onDismiss = { confirmOpen = false },
        )
    }
    if (confirmScan) {
        ConfirmDialog(
            text = "Новый скан заменит расставленные точки и фото. Продолжить?",
            onYes = { confirmScan = false; vm.startScanFlow() },
            onDismiss = { confirmScan = false },
        )
    }
    if (showSettings) {
        SettingsDialog(
            settings = vm.settings,
            onQuery = { host, port, onResult -> vm.queryLedCount(host, port, onResult) },
            onSave = { vm.updateSettings(it); showSettings = false },
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun BottomPanel(vm: MainViewModel, onScan: () -> Unit) {
    val s = vm.settings
    val n = s.ledCount
    val complete = LedMapper.coversStrip(vm.anchors, n, s.skipFirst)
    val placed = vm.anchors.count { it.led in 0 until n }
    var confirmClear by remember { mutableStateOf(false) }
    val busy = vm.sending || vm.processing || vm.scanChecking
    val detected = vm.anchors.count { it.kind == Anchor.DETECTED }
    val doubtful = vm.anchors.count { it.kind == Anchor.DOUBTFUL }
    val manual = vm.anchors.count { it.kind == Anchor.MANUAL }

    Surface(tonalElevation = 3.dp) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Следующий светодиод №", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { vm.changeNextLed(vm.nextLed - 1) }, enabled = !vm.sending) { Text("−") }
                Text(
                    if (vm.nextLed in 0 until n) "${vm.nextLed}" else "—",
                    modifier = Modifier.widthIn(min = 44.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium,
                )
                OutlinedButton(onClick = { vm.changeNextLed(vm.nextLed + 1) }, enabled = !vm.sending) { Text("+") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Шаг между точками:", style = MaterialTheme.typography.bodyMedium)
                listOf(1, 2, 5, 10).forEach { st ->
                    FilterChip(selected = s.step == st, onClick = { vm.setStep(st) }, label = { Text("$st") })
                }
            }

            val hint = when {
                complete && s.skipFirst -> "Точек: $placed, светодиодов: $n. Первый светодиод отключён, точка №0 не нужна."
                complete -> "Точек: $placed, светодиодов: $n. Между точками — линейно."
                else -> {
                    val need = buildList {
                        if (!s.skipFirst && vm.anchors.none { it.led == 0 }) add("№0")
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

            if (!s.skipFirst && vm.anchors.isNotEmpty() && vm.anchors.none { it.led == 0 }) {
                OutlinedButton(onClick = { vm.setSkipFirst(true) }, enabled = !busy) {
                    Text("Первый светодиод отключён: пропустить №0")
                }
            }

            if (detected + doubtful > 0) {
                Text(
                    "Найдено сканом: $detected (зелёные), сомнительных: $doubtful (красные), вручную: $manual (голубые)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (vm.processing || vm.scanChecking) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    if (vm.processing) "Расшифровываю скан…" else "Проверяю ленту…",
                    style = MaterialTheme.typography.bodySmall,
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
            if (vm.roiMode) {
                Text("Проведите пальцем по фото, выделяя область с лентой", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = vm::applyRoi, enabled = vm.roi != null) { Text("Искать здесь") }
                    OutlinedButton(onClick = vm::cancelRoi) { Text("Отмена") }
                }
            } else if (vm.hasScanFrames) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::startRoi, enabled = !busy) { Text("Рамка поиска") }
                    if (vm.roi != null) OutlinedButton(onClick = vm::resetRoi, enabled = !busy) { Text("Без рамки") }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::deleteSelected, enabled = vm.selectedLed != null && !vm.sending) {
                    Text(if (vm.selectedLed != null) "Удалить №${vm.selectedLed}" else "Удалить точку")
                }
                OutlinedButton(onClick = { confirmClear = true }, enabled = vm.anchors.isNotEmpty() && !vm.sending) { Text("Очистить") }
            }

            if (vm.sending) {
                LinearProgressIndicator(progress = { vm.progress }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = vm::cancelSend, modifier = Modifier.fillMaxWidth()) { Text("Остановить") }
            } else {
                Button(onClick = vm::send, enabled = complete && vm.image != null, modifier = Modifier.fillMaxWidth()) {
                    Text("Отправить на ленту (${s.host})")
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
}

@Composable
private fun ConfirmDialog(text: String, onYes: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onYes) { Text("Да") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun SettingsDialog(
    settings: Settings,
    onQuery: (host: String, port: Int, onResult: (Int) -> Unit) -> Unit,
    onSave: (Settings) -> Unit,
    onDismiss: () -> Unit,
) {
    var host by remember { mutableStateOf(settings.host) }
    var port by remember { mutableStateOf(settings.port.toString()) }
    var count by remember { mutableStateOf(settings.ledCount.toString()) }
    var interval by remember { mutableStateOf(settings.intervalMs.toString()) }
    var flipY by remember { mutableStateOf(settings.flipY) }
    var scanSlot by remember { mutableStateOf(settings.scanSlotMs.toString()) }
    var scanBri by remember { mutableStateOf(settings.scanBri.toString()) }
    var skipFirst by remember { mutableStateOf(settings.skipFirst) }
    val number = KeyboardOptions(keyboardType = KeyboardType.Number)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(host, { host = it }, label = { Text("IP ленты") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("UDP-порт") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(count, { count = it.filter(Char::isDigit) }, label = { Text("Светодиодов") }, singleLine = true, keyboardOptions = number, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { onQuery(host, port.toIntOrNull() ?: settings.port) { count = it.toString() } }) { Text("С ленты") }
                }
                OutlinedTextField(interval, { interval = it.filter(Char::isDigit) }, label = { Text("Пауза между пакетами, мс (60–1000)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(scanSlot, { scanSlot = it.filter(Char::isDigit) }, label = { Text("Слот скана, мс (40–250)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(scanBri, { scanBri = it.filter(Char::isDigit) }, label = { Text("Яркость при скане (1–255)") }, singleLine = true, keyboardOptions = number, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Верх фото = большой Y", Modifier.weight(1f))
                    Switch(checked = flipY, onCheckedChange = { flipY = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Первый светодиод отключён (точка №0 не нужна)", Modifier.weight(1f))
                    Switch(checked = skipFirst, onCheckedChange = { skipFirst = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    settings.copy(
                        host = host,
                        port = port.toIntOrNull() ?: settings.port,
                        ledCount = count.toIntOrNull() ?: settings.ledCount,
                        intervalMs = interval.toIntOrNull() ?: settings.intervalMs,
                        flipY = flipY,
                        scanSlotMs = scanSlot.toIntOrNull() ?: settings.scanSlotMs,
                        scanBri = scanBri.toIntOrNull() ?: settings.scanBri,
                        skipFirst = skipFirst,
                    ),
                )
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

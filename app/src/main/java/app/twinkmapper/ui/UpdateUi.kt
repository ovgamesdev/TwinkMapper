package app.twinkmapper.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.twinkmapper.MainViewModel
import app.twinkmapper.UpdateViewModel

/** Секция внизу вкладки «Лента»: прошивка выбранной ленты и само приложение. */
@Composable
fun UpdateSection(vm: MainViewModel, updates: UpdateViewModel = viewModel()) {
    var confirm by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    val strip = vm.active
    val offer = updates.offer?.takeIf { it.strip.id == strip?.id }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Обновления", style = MaterialTheme.typography.titleMedium)

        // прошивку этого форка узнаём по номеру чипа: у оригинала нет обновления по Wi-Fi
        if (strip != null && strip.hasChipId) {
            if (offer != null) {
                val current = offer.current?.toString() ?: "старая (без номера)"
                Text("Прошивка: $current, на GitHub: ${offer.release.version}")
            }
            if (updates.fwStatus.isNotEmpty()) Text(updates.fwStatus, style = MaterialTheme.typography.bodyMedium)
            if (offer != null && offer.newer) {
                Button(onClick = { confirm = true }, enabled = !updates.fwBusy && !vm.busy) { Text("Обновить прошивку") }
            }
            OutlinedButton(onClick = { updates.checkFirmware(strip) }, enabled = !updates.fwBusy && !vm.busy) {
                Text("Проверить прошивку")
            }
        }

        Text("Приложение: ${updates.appVersion}")
        if (updates.appStatus.isNotEmpty()) Text(updates.appStatus, style = MaterialTheme.typography.bodyMedium)
        updates.appRelease?.let {
            Button(onClick = updates::installApp, enabled = !updates.appBusy) { Text("Обновить до ${it.version}") }
        }
        OutlinedButton(onClick = { updates.checkApp() }, enabled = !updates.appBusy) { Text("Проверить приложение") }
    }

    if (confirm && offer != null) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Прошивка ${offer.release.version}") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "Сборка с GitHub рассчитана на ленту на D1 (GPIO5), как в оригинале, и не содержит пароля обновления по Wi-Fi. " +
                            "Если лента подключена к другому пину, после прошивки она не засветится: прошейте свою сборку с нужным LED_PIN. " +
                            "Если вы собирали прошивку со своими настройками, они не сохранятся. " +
                            "Сеть, карта и эффекты останутся.\n\n${offer.release.notes}",
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { confirm = false; updates.flash(null) { vm.device.refresh() } }) { Text("Прошить") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } },
        )
    }

    if (updates.passwordNeeded) {
        AlertDialog(
            onDismissRequest = updates::cancelPassword,
            title = { Text("Пароль обновления") },
            text = {
                Column {
                    Text(updates.fwStatus)
                    OutlinedTextField(
                        password, { password = it },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { updates.flash(password) { vm.device.refresh() } },
                    enabled = password.isNotEmpty(),
                ) { Text("Прошить") }
            },
            dismissButton = { TextButton(onClick = updates::cancelPassword) { Text("Отмена") } },
        )
    }
}

/** Окна поверх всех вкладок: ход прошивки (его нельзя закрыть) и новая версия при запуске. */
@Composable
fun UpdateDialogs(updates: UpdateViewModel = viewModel()) {
    val progress = updates.fwProgress
    if (updates.fwBusy && progress != null) {
        val view = LocalView.current
        DisposableEffect(Unit) {
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = false }
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Обновление прошивки") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${updates.fwStatus}\n${(progress * 100).toInt()}%")
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {},
        )
    }
    val release = updates.appRelease
    if (updates.promptOpen && release != null) {
        AlertDialog(
            onDismissRequest = { updates.promptOpen = false },
            title = { Text("Доступна версия ${release.version}") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) { Text(release.notes) }
            },
            confirmButton = {
                TextButton(onClick = { updates.promptOpen = false; updates.installApp() }) { Text("Обновить") }
            },
            dismissButton = { TextButton(onClick = { updates.promptOpen = false }) { Text("Позже") } },
        )
    }
}

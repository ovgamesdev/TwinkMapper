package app.twinkmapper.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.twinkmapper.core.WifiClient
import app.twinkmapper.core.WifiNet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Кнопка появляется, только когда телефон подключён к точке самой ленты. */
@Composable
fun WifiSetup() {
    // saveable: кнопка стоит в ленивом списке и не должна пропадать после прокрутки туда и обратно
    var available by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(open) {
        while (!open) {
            available = withContext(Dispatchers.IO) { WifiClient.available() }
            delay(3000)
        }
    }
    if (available) Button(onClick = { open = true }) { Text("Настроить Wi-Fi ленты") }
    if (open) WifiDialog { open = false }
}

@Composable
private fun WifiDialog(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var nets by remember { mutableStateOf(emptyList<WifiNet>()) }
    var chosen by remember { mutableStateOf<WifiNet?>(null) }
    var pass by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }

    fun run(text: String, block: suspend () -> Unit) = scope.launch {
        busy = true
        status = text
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            status = e.message ?: "Ошибка связи"
        }
        busy = false
    }

    fun scan() = run("Лента ищет сети…") {
        nets = withContext(Dispatchers.IO) { WifiClient.scan() }
        status = if (nets.isEmpty()) "Сети не найдены" else "Выберите сеть 2,4 ГГц"
    }

    LaunchedEffect(Unit) { scan() }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Wi-Fi ленты") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(status)
                val net = chosen
                if (done) return@Column
                if (net == null) {
                    nets.forEach { n ->
                        Text(
                            "${n.ssid}  (${n.rssi} дБм)",
                            Modifier.fillMaxWidth().clickable(enabled = !busy) { chosen = n; pass = "" }.padding(vertical = 12.dp),
                        )
                    }
                } else {
                    Text(net.ssid)
                    if (net.secure) OutlinedTextField(
                        pass, { pass = it }, label = { Text("Пароль") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    TextButton(onClick = { chosen = null }) { Text("Другая сеть") }
                }
            }
        },
        confirmButton = {
            val net = chosen
            if (!done && net != null) TextButton(
                enabled = !busy && (!net.secure || pass.length >= 8),
                onClick = {
                    run("Сохраняю…") {
                        withContext(Dispatchers.IO) { WifiClient.save(net.ssid, pass) }
                        done = true
                        status = "Сохранено, лента перезагружается. Подключите телефон к «${net.ssid}» и нажмите " +
                            "«Найти ленты». Если точка GyverTwink появилась снова, проверьте пароль."
                    }
                },
            ) { Text("Подключить") } else if (!done) TextButton(enabled = !busy, onClick = { scan() }) { Text("Обновить") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Закрыть") } },
    )
}

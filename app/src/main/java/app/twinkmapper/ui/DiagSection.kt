package app.twinkmapper.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.DeviceDiag
import app.twinkmapper.core.TwinkClient
import kotlinx.coroutines.launch

/** Кнопка «Состояние ленты»: сигнал Wi-Fi, время работы, перезагрузки и обрывы. */
@Composable
internal fun DiagSection(vm: MainViewModel) {
    val strip = vm.active ?: return
    val scope = rememberCoroutineScope()
    var text by rememberSaveable(strip.id) { mutableStateOf<String?>(null) }
    var busy by remember(strip.id) { mutableStateOf(false) }
    Column {
        OutlinedButton(
            enabled = !busy,
            onClick = {
                busy = true
                scope.launch {
                    val diag = runCatching {
                        vm.device.queued { TwinkClient(strip.host, strip.port).queryDiag() }
                    }.getOrNull()
                    text = diag?.let(::describe) ?: "Лента не ответила или её прошивка без диагностики"
                    busy = false
                }
            },
        ) { Text(if (busy) "Спрашиваю…" else "Состояние ленты") }
        text?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

private fun describe(d: DeviceDiag): String {
    val signal = when {
        d.rssi >= 0 -> "не измеряется (своя точка доступа)"
        d.rssi >= -67 -> "${d.rssi} дБм, хороший"
        d.rssi >= -75 -> "${d.rssi} дБм, слабый"
        else -> "${d.rssi} дБм, очень слабый"
    }
    val reset = when (d.resetReason) {
        0 -> "включение питания"
        1, 3 -> "зависание (watchdog)"
        2 -> "сбой программы"
        4 -> "перезапуск из прошивки"
        6 -> "сброс кнопкой или после прошивки"
        else -> "код ${d.resetReason}"
    }
    val why = when (d.dropReason) {
        200 -> "пропал сигнал роутера"
        201 -> "роутер не найден"
        else -> "код ${d.dropReason}"
    }
    val s = d.uptimeSec
    return "Сигнал Wi-Fi: $signal\n" +
        "Работает: ${s / 3600} ч ${s / 60 % 60} мин ${s % 60} с\n" +
        "Последний запуск: $reset\n" +
        "Обрывов Wi-Fi: ${d.wifiDrops}" + if (d.wifiDrops > 0) " (последний: $why)" else ""
}

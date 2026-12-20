package app.twinkmapper.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.GtEffects
import app.twinkmapper.core.GtProtocol
import kotlin.math.roundToInt

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SliderRow(label: String, value: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f))
            Text("$value", style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value.coerceIn(min, max).toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = min.toFloat()..max.toFloat(),
        )
    }
}

/** Вкладка «Лента»: подключение и общие настройки (оригинальная вкладка с гаечным ключом). */
@Composable
fun ConfigScreen(vm: MainViewModel) {
    val d = vm.device
    val s = vm.settings
    LaunchedEffect(Unit) { d.autoConnect() }
    var ip by remember(s.host) { mutableStateOf(s.host) }
    val busy = d.searching || d.loading

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("GyverTwink", style = MaterialTheme.typography.headlineSmall)

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                ip, { ip = it.trim() },
                label = { Text("IP ленты") }, singleLine = true, modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { d.select(ip) }, enabled = !busy && ip.isNotBlank()) { Text("Подключить") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = d::search, enabled = !busy) { Text("Найти ленты") }
            OutlinedButton(onClick = d::refresh, enabled = !busy) { Text("Обновить") }
        }
        if (d.devices.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                d.devices.forEach { dev ->
                    FilterChip(selected = dev == s.host, onClick = { d.select(dev) }, label = { Text(dev) })
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        val c = d.config
        if (c == null) {
            if (!busy) {
                Text(
                    "Нет связи с лентой. Найдите ленту в сети или введите её IP.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            HorizontalDivider()
            var count by remember(c.ledCount) { mutableStateOf(c.ledCount.toString()) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    count, { count = it.filter(Char::isDigit) },
                    label = { Text("Светодиодов (1–${GtProtocol.MAX_LEDS})") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { count.toIntOrNull()?.let(d::setLedCount) },
                    enabled = (count.toIntOrNull() ?: c.ledCount) != c.ledCount,
                ) { Text("Применить") }
            }
            SwitchRow("Питание", c.power, d::setPower)
            SliderRow("Яркость", c.bright, 0, 255, d::setBrightness)

            HorizontalDivider()
            SwitchRow("Выключить по таймеру", c.offTimer, d::setOffTimerEnabled)
            SliderRow("Выключить через, мин", c.offMinutes, 1, 240, d::setOffMinutes)

            HorizontalDivider()
            Button(onClick = d::nextEffect, modifier = Modifier.fillMaxWidth()) { Text("Следующий эффект") }
            SwitchRow("Автосмена эффектов", c.autoSwitch, d::setAutoSwitch)
            SwitchRow("Случайный порядок", c.random, d::setRandomSwitch)
            SliderRow("Период смены, мин", c.periodMin, 1, 10, d::setSwitchPeriod)
        }
    }
}

/** Вкладка «Эффекты»: выбор эффекта, избранное, масштаб и скорость. */
@Composable
fun EffectsScreen(vm: MainViewModel) {
    val d = vm.device
    LaunchedEffect(Unit) { d.autoConnect() }
    val connected = d.config != null
    LaunchedEffect(connected) { if (connected) d.openEffects() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Эффекты", style = MaterialTheme.typography.headlineSmall)
        if (!connected) {
            Text(
                "Нет связи с лентой. Подключитесь на вкладке «Лента».",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
            return@Column
        }

        var open by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(GtEffects.label(d.effectIndex))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                GtEffects.names.indices.forEach { i ->
                    DropdownMenuItem(
                        text = { Text(GtEffects.label(i)) },
                        onClick = { open = false; d.selectEffect(i) },
                    )
                }
            }
        }

        val e = d.effect
        if (e == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            SwitchRow("Избранный (участвует в автосмене)", e.favorite, d::setFavorite)
            SliderRow("Масштаб", e.scale, 0, 255, d::setScale)
            SliderRow("Скорость", e.speed, 0, 255, d::setSpeed)
        }
    }
}

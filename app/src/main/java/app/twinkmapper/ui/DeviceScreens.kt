package app.twinkmapper.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.key
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.twinkmapper.DeviceController
import app.twinkmapper.MainViewModel
import app.twinkmapper.ScheduleInfo
import app.twinkmapper.core.EffectCatalog
import app.twinkmapper.core.GenRenderer
import app.twinkmapper.core.GlobalEffectParams
import app.twinkmapper.core.GtEffects
import app.twinkmapper.core.GtProtocol
import app.twinkmapper.core.ScheduleRule
import app.twinkmapper.core.ScheduleStatus
import app.twinkmapper.core.Strip
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** false - значения на экране из кэша, лента ещё не подтвердила их: переключатели, ползунки и кнопки заблокированы. */
internal val LocalControlsEnabled = staticCompositionLocalOf { true }

@Composable
internal fun SwitchRow(label: String, checked: Boolean, busy: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = LocalControlsEnabled.current,
            thumbContent = if (busy) {
                { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) }
            } else null,
        )
    }
}

@Composable
internal fun SliderRow(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    onChange: (Int) -> Unit,
    /** Пометка рядом с названием («свой» / «общий»); null — без пометки. */
    tag: String? = null,
    /** Кнопка «Сбросить» рядом с названием; null — без кнопки. */
    onReset: (() -> Unit)? = null,
) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label)
            if (tag != null) {
                Text(
                    "  $tag",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onReset != null) TextButton(onClick = onReset) { Text("Сбросить") }
            Spacer(Modifier.weight(1f))
            Text("$value", style = MaterialTheme.typography.bodyMedium)
        }
        Slider(
            value = value.coerceIn(min, max).toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = min.toFloat()..max.toFloat(),
            enabled = LocalControlsEnabled.current,
        )
    }
}

/**
 * Вкладка «Лента»: список лент (у каждой своя карта) и общие настройки выбранной ленты.
 * Список ленивый: при открытии вкладки строится только то, что видно на экране, остальное по мере прокрутки.
 */
@Composable
fun ConfigScreen(vm: MainViewModel) {
    val d = vm.device
    LaunchedEffect(Unit) { d.autoConnect() }
    var ip by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<Strip?>(null) }
    var removing by remember { mutableStateOf<Strip?>(null) }
    // опрос лент не зависит от того, видны ли их карточки
    vm.strips.forEach { st ->
        key(st.id) { LaunchedEffect(st.host) { vm.refreshStripState(st) } }
    }
    // введённое число не должно пропадать, когда поле уезжает за край экрана
    val ledCount = (d.config ?: d.cachedConfig)?.ledCount
    var count by remember(ledCount) { mutableStateOf(ledCount?.toString().orEmpty()) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val busy = d.searching || d.loading || vm.adding

        item(key = "title") { Text("GyverTwink", style = MaterialTheme.typography.headlineSmall) }
        item(key = "help") { TextButton(onClick = { vm.helpOpen = true }) { Text("Инструкция для новичков") } }

        if (vm.strips.isEmpty()) {
            item(key = "empty") {
                Text(
                    "Лент пока нет. Нажмите «Найти ленты» или введите IP ленты.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        items(vm.strips, key = { "strip:${it.id}" }) { st ->
            StripCard(
                strip = st,
                selected = st.id == vm.activeId,
                connected = d.config != null,
                summary = vm.summaries[st.id],
                uploaded = vm.uploadedKind(st.id),
                line3d = vm.map3dLine(st.id),
                enabled = !vm.busy,
                onSelect = { vm.selectStrip(st.id) },
                onRename = { renaming = st },
                onRemove = { removing = st },
            )
        }
        item(key = "actions") {
            // WifiSetup часто ничего не показывает: в общей колонке он не оставляет пустого промежутка
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                WifiSetup()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = d::search, enabled = !busy) { Text("Найти ленты") }
                    OutlinedButton(onClick = d::refresh, enabled = !busy && vm.active != null) { Text("Обновить") }
                }
            }
        }
        item(key = "ip") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    ip, { ip = it.trim() },
                    label = { Text("Добавить по IP") }, singleLine = true, modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { vm.addStripByIp(ip); ip = "" },
                    enabled = !busy && ip.isNotBlank(),
                ) { Text("Добавить") }
            }
        }
        if (busy) item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }

        // пока лента не ответила, показываем то, что она сообщала в прошлый раз, но не даём это менять
        val live = d.config
        val c = live ?: d.cachedConfig
        if (live == null && !busy) {
            item(key = "offline") {
                Text(
                    if (vm.active == null) "Выберите ленту или найдите её в сети." else "Нет связи с лентой «${vm.active?.name}». Проверьте питание и Wi-Fi или найдите ленты заново.",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        // питание доступно и без связи: команда дождётся ленту
        if (vm.active != null) {
            item(key = "divider:power") { HorizontalDivider() }
            control(true, "power") {
                Column {
                    val wanted = d.powerWanted
                    SwitchRow("Питание", wanted ?: c?.power ?: false, busy = wanted != null, onChange = d::setPower)
                    if (wanted != null) {
                        Text("Ждём ответа ленты…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (c != null) {
            val on = live != null
            item(key = "divider:main") { HorizontalDivider() }
            control(on, "count") {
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
                        enabled = on && (count.toIntOrNull() ?: c.ledCount) != c.ledCount,
                    ) { Text("Применить") }
                }
            }
            control(on, "bright") { SliderRow("Яркость", c.bright, 0, 255, d::setBrightness) }

            item(key = "divider:timer") { HorizontalDivider() }
            control(on, "offTimer") { SwitchRow("Выключить по таймеру", c.offTimer, onChange = d::setOffTimerEnabled) }
            control(on, "offMinutes") { SliderRow("Выключить через, мин", c.offMinutes, 1, 240, d::setOffMinutes) }

            item(key = "divider:effects") { HorizontalDivider() }
            control(on, "next") { Button(onClick = d::nextEffect, modifier = Modifier.fillMaxWidth()) { Text("Следующий эффект") } }
            control(on, "auto") { SwitchRow("Автосмена эффектов", c.autoSwitch, onChange = d::setAutoSwitch) }
            control(on, "random") { SwitchRow("Случайный порядок", c.random, onChange = d::setRandomSwitch) }
            control(on, "period") { SliderRow("Период смены, мин", c.periodMin, 1, 10, d::setSwitchPeriod) }

            val sc = d.schedule ?: d.cachedSchedule
            if (sc != null) scheduleItems(d, sc, live = d.schedule != null, enabled = on)
        }

        item(key = "divider:updates") { HorizontalDivider() }
        item(key = "diag") { DiagSection(vm) }
        item(key = "updates") { UpdateSection(vm) }
    }
    renaming?.let { st ->
        RenameStripDialog(st, onSave = { vm.renameStrip(st.id, it); renaming = null }, onDismiss = { renaming = null })
    }
    removing?.let { st ->
        RemoveStripDialog(st, onYes = { vm.removeStrip(st.id); removing = null }, onDismiss = { removing = null })
    }
}

/** Элемент списка с настройкой ленты; [enabled] = false блокирует управление (значения из кэша). */
private fun LazyListScope.control(enabled: Boolean, key: String, content: @Composable () -> Unit) {
    item(key = key) { CompositionLocalProvider(LocalControlsEnabled provides enabled, content = content) }
}

private val DAY_LABELS = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

private fun hhmm(minutes: Int) = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)

private fun utcLabel(tzMinutes: Int): String {
    val a = abs(tzMinutes)
    val sign = if (tzMinutes < 0) "-" else "+"
    return "UTC$sign${a / 60}" + if (a % 60 != 0) String.format(Locale.ROOT, ":%02d", a % 60) else ""
}

private fun timeLine(st: ScheduleStatus): String = when (st.timeSource) {
    0 -> "Время на ленте не задано, расписание не работает"
    else -> "Время на ленте: ${hhmm(st.hour * 60 + st.minute)} (${if (st.timeSource == 1) "NTP" else "с телефона"}), ${utcLabel(st.tzMinutes)}"
}

/** Расписание вкл/выкл: время берётся из NTP или с телефона, правила хранятся в ленте. Каждое правило - свой элемент списка. */
private fun LazyListScope.scheduleItems(d: DeviceController, info: ScheduleInfo, live: Boolean, enabled: Boolean) {
    item(key = "divider:schedule") { HorizontalDivider() }
    item(key = "schedule:title") { Text("Расписание вкл/выкл", style = MaterialTheme.typography.titleMedium) }
    // часы в кэше давно ушли вперёд: время показываем только по живому ответу
    item(key = "schedule:time") {
        Text(if (live) timeLine(info.status) else "Время на ленте: читаю с ленты…", style = MaterialTheme.typography.bodyMedium)
    }
    if (live && info.status.timeSource == 0) {
        control(enabled, "schedule:sync") { OutlinedButton(onClick = d::syncTime) { Text("Синхронизировать с телефоном") } }
    }
    itemsIndexed(info.rules, key = { i, _ -> "rule:$i" }) { i, r ->
        CompositionLocalProvider(LocalControlsEnabled provides enabled) { RuleCard(d, i, r) }
    }
    item(key = "schedule:hint") {
        Text(
            "Если «выкл» раньше «вкл», правило идёт через полночь и относится к дню начала. " +
                "Ручное включение и выключение действует до ближайшей смены по расписанию. " +
                "Время с телефона лента забывает при отключении питания, при следующем подключении приложение задаст его снова.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RuleCard(d: DeviceController, index: Int, r: ScheduleRule) {
    val ctx = LocalContext.current
    val on = LocalControlsEnabled.current
    fun pick(current: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(ctx, { _, h, m -> onPicked(h * 60 + m) }, current / 60, current % 60, true).show()
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SwitchRow("Правило ${index + 1}", r.enabled) { d.setRuleEnabled(index, it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pick(r.onMin) { d.setRuleOn(index, it) } }, enabled = on) { Text("Вкл ${hhmm(r.onMin)}") }
                OutlinedButton(onClick = { pick(r.offMin) { d.setRuleOff(index, it) } }, enabled = on) { Text("Выкл ${hhmm(r.offMin)}") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DAY_LABELS.forEachIndexed { day, label ->
                    val selected = ((r.days shr day) and 1) == 1
                    FilterChip(selected = selected, onClick = { d.setRuleDay(index, day, !selected) }, enabled = on, label = { Text(label) })
                }
            }
            if (r.enabled && r.onMin == r.offMin) {
                Text(
                    "Время включения и выключения совпадает, правило не сработает",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** Звёздочка «избранный эффект». */
@Composable
private fun FavoriteStar(modifier: Modifier = Modifier) {
    Icon(
        Icons.Default.Star,
        contentDescription = "Избранный",
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier.size(18.dp),
    )
}

/** Масштаб и скорость эффекта в прошивке по умолчанию (struct Effects), для миниатюр и пока параметры не загружены. */
private const val DEFAULT_SCALE = 50

/** Как часто вкладка «Эффекты» сверяет эффект с лентой. */
private const val EFFECT_SYNC_MS = 3000L
private const val DEFAULT_SPEED = 150

/** Миниатюры шумовых эффектов: масштаб и усиление контраста (в процентах), только для читаемости. */
private const val THUMB_NOISE_SCALE = 80
private const val THUMB_NOISE_CONTRAST = 300

/** Вкладка «Эффекты»: выбор эффекта, предпросмотр, избранное, масштаб и скорость. */
/** Подпись эффекта: встроенные по имени, слоты генератора по имени, записанному на ленте. */
private fun effectLabel(d: DeviceController, index: Int): String =
    if (index < GtEffects.COUNT) GtEffects.label(index) else "$index. ${d.userFx?.effectAt(index)?.name ?: "—"}"

@Composable
fun EffectsScreen(vm: MainViewModel) {
    val d = vm.device
    LaunchedEffect(Unit) { d.autoConnect() }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { d.saveEffects() } }
    val connected = d.config != null
    LaunchedEffect(connected) {
        if (!connected) return@LaunchedEffect
        d.openEffects()
        // эффект на ленте мог смениться сам (автосмена, кнопка): пока вкладка открыта, подстраиваемся
        while (true) {
            delay(EFFECT_SYNC_MS)
            d.syncEffect()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Эффекты", style = MaterialTheme.typography.headlineSmall)
        StripBar(vm)
        // пока идёт подключение, показываем то, что запомнили в прошлый раз
        if (!connected && !(d.loading && d.effect != null)) {
            Text(
                "Нет связи с лентой. Подключитесь на вкладке «Лента».",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
            return@Column
        }

        if (d.editing != null) {
            GenEditorScreen(vm)
            return@Column
        }

        // общие значения и их сброс на отдельной вкладке, чтобы не нажать случайно
        val globals = d.globals
        var page by rememberSaveable { mutableStateOf(0) }
        if (globals != null) {
            TabRow(selectedTabIndex = page) {
                Tab(selected = page == 0, onClick = { page = 0 }, text = { Text("Эффект") })
                Tab(selected = page == 1, onClick = { page = 1 }, text = { Text("Для всех эффектов") })
            }
        }
        if (globals != null && page == 1) {
            GlobalEffectParamsSection(d, globals)
            return@Column
        }

        var open by remember { mutableStateOf(false) }
        var onlyFav by rememberSaveable { mutableStateOf(false) }
        // избранные: null — прошивка список не сообщает, тогда звёзд и фильтра нет
        val favs = globals?.favorites
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(effectLabel(d, d.effectIndex))
                if (favs != null && d.effectIndex in favs) FavoriteStar(Modifier.padding(start = 6.dp))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                if (favs != null) {
                    DropdownMenuItem(
                        text = { Text("Только избранные") },
                        trailingIcon = { Switch(checked = onlyFav, onCheckedChange = null) },
                        onClick = { onlyFav = !onlyFav },
                    )
                    HorizontalDivider()
                }
                val all = GtEffects.names.indices.toList()
                val shown = if (onlyFav && favs != null) all.filter { it in favs } else all
                // пользовательские эффекты из слотов ленты идут после встроенных; в «только избранные» попадают отмеченные
                val user = d.userFx?.slots.orEmpty().mapIndexedNotNull { slot, ge ->
                    if (ge != null && (!onlyFav || ge.fav)) GtEffects.slotIndex(slot) to ge else null
                }
                if (shown.isEmpty() && user.isEmpty()) DropdownMenuItem(text = { Text("Нет избранных") }, enabled = false, onClick = {})
                shown.forEach { i ->
                    DropdownMenuItem(
                        text = { Text(GtEffects.label(i)) },
                        leadingIcon = {
                            // у шума в маленькой миниатюре почти нет контраста: берём мельче масштаб и растягиваем
                            val noise = EffectCatalog.isNoise(i)
                            EffectPreview(
                                i, if (noise) THUMB_NOISE_SCALE else DEFAULT_SCALE, DEFAULT_SPEED, Modifier.size(40.dp),
                                animate = false, cols = 6, rows = 6, contrast = if (noise) THUMB_NOISE_CONTRAST else 100,
                            )
                        },
                        trailingIcon = { if (favs != null && i in favs) FavoriteStar() },
                        onClick = { open = false; d.selectEffect(i) },
                    )
                }
                user.forEach { (i, ge) ->
                    DropdownMenuItem(
                        text = { Text(effectLabel(d, i)) },
                        leadingIcon = {
                            EffectPreview(
                                i, ge.scale, DEFAULT_SPEED, Modifier.size(40.dp),
                                animate = false, cols = 6, rows = 6, renderer = remember(ge) { GenRenderer(ge) },
                            )
                        },
                        trailingIcon = { if (ge.fav) FavoriteStar() },
                        onClick = { open = false; d.selectEffect(i) },
                    )
                }
            }
        }

        val e = d.effect
        // предпросмотр обновляется вместе с ползунками; пока параметры не пришли, берём значения по умолчанию
        val genFx = d.userFx?.effectAt(d.effectIndex)
        val realLayout = remember(vm.anchors, vm.image, vm.ledCount, vm.skipFirst, vm.settings.flipY, vm.tree3d, vm.activeId?.let { vm.uploadedKind(it) }) { vm.previewLayout() }
        if (genFx != null) {
            EffectPreview(
                d.effectIndex, e?.scale ?: genFx.scale, e?.speed ?: genFx.speed, Modifier.fillMaxWidth().height(180.dp),
                renderer = remember(genFx) { GenRenderer(genFx) }, realLayout = realLayout,
            )
        } else {
            EffectPreview(
                d.effectIndex, e?.scale ?: DEFAULT_SCALE, e?.speed ?: DEFAULT_SPEED, Modifier.fillMaxWidth().height(180.dp),
                realLayout = realLayout,
            )
        }
        Text(
            if (realLayout != null) if (realLayout.z != null) "3D-ёлка, как на ленте: поворачивайте пальцем." else "Точки расставлены как на вашей карте ленты, цвета считаются так же, как в прошивке."
            else "Примерный вид: раскладка точек условная (карта ленты не готова), цвета считаются так же, как в прошивке.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (e == null || !d.effectFresh) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            SwitchRow("Избранный (участвует в автосмене)", e.favorite, onChange = d::setFavorite)
            // у слота генератора значения всегда свои, общих и «сбросить» для него нет
            val g = if (genFx == null) d.globals else null
            SliderRow(
                "Масштаб", e.scale, 0, 255, d::setScale,
                tag = if (g != null) (if (e.ownScale) "свой" else "общий") else null,
                onReset = if (g != null && e.ownScale) d::resetOwnScale else null,
            )
            SliderRow(
                "Скорость", e.speed, 0, 255, d::setSpeed,
                tag = if (g != null) (if (e.ownSpeed) "своя" else "общая") else null,
                onReset = if (g != null && e.ownSpeed) d::resetOwnSpeed else null,
            )
        }
        if (d.userFx != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { d.startEditing(null) }) { Text("Создать эффект") }
                if (genFx != null) OutlinedButton(onClick = { d.startEditing(d.effectIndex - GtEffects.COUNT) }) { Text("Изменить") }
            }
            // перенос своих эффектов на другую ленту из списка лент
            var copyDialog by remember { mutableStateOf(false) }
            if (vm.strips.size > 1 && d.userFx?.slots?.any { it != null } == true) {
                OutlinedButton(onClick = { copyDialog = true }, enabled = !d.transferBusy) { Text("Копировать на другую ленту") }
            }
            if (d.transferBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (copyDialog) CopyEffectsDialog(vm, genFx, onDismiss = { copyDialog = false })
        }
    }
}

/**
 * Вкладка «Для всех эффектов»: общие масштаб и скорость. Эффект без своего значения идёт за общим; значение, которое
 * меняют у отдельного эффекта, становится его собственным. Масштаб у градиентов и у шума считается по-разному, поэтому он два.
 * Кнопки сброса стоят здесь, подальше от основного экрана, и спрашивают подтверждение.
 */
@Composable
private fun GlobalEffectParamsSection(d: DeviceController, g: GlobalEffectParams) {
    var confirm by remember { mutableStateOf(0) } // 1 — сбросить общие значения, 2 — сбросить все индивидуальные
    val e = d.effect
    // предпросмотр выбранного эффекта: видно, как общие значения меняют его
    Text(GtEffects.label(d.effectIndex), style = MaterialTheme.typography.titleMedium)
    EffectPreview(d.effectIndex, e?.scale ?: g.scaleFor(d.effectIndex), e?.speed ?: g.speed, Modifier.fillMaxWidth().height(140.dp))
    Text(
        "Эффекты без своих значений идут по общим. Значение, изменённое у отдельного эффекта, становится его собственным.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SliderRow("Масштаб градиентов", g.scaleGradient, 0, 255, onChange = { d.setGlobalScale(noise = false, v = it) })
    SliderRow("Масштаб шума", g.scaleNoise, 0, 255, onChange = { d.setGlobalScale(noise = true, v = it) })
    SliderRow("Скорость", g.speed, 0, 255, d::setGlobalSpeed)
    HorizontalDivider()
    Text("Сброс", style = MaterialTheme.typography.titleMedium)
    OutlinedButton(onClick = { confirm = 1 }, modifier = Modifier.fillMaxWidth()) { Text("Сбросить общие значения") }
    OutlinedButton(onClick = { confirm = 2 }, modifier = Modifier.fillMaxWidth()) { Text("Сбросить все индивидуальные") }
    if (confirm != 0) {
        val resetGlobals = confirm == 1
        AlertDialog(
            onDismissRequest = { confirm = 0 },
            title = { Text(if (resetGlobals) "Сбросить общие значения?" else "Сбросить индивидуальные значения?") },
            text = {
                Text(
                    if (resetGlobals) {
                        "Общие масштаб и скорость вернутся к заводским: масштаб ${GlobalEffectParams.DEFAULT_SCALE}, " +
                            "скорость ${GlobalEffectParams.DEFAULT_SPEED}. Собственные значения эффектов не изменятся."
                    } else {
                        "У всех эффектов масштаб и скорость снова станут общими. Собственные значения эффектов будут потеряны."
                    },
                )
            },
            confirmButton = {
                TextButton(onClick = { confirm = 0; if (resetGlobals) d.resetGlobals() else d.resetAllOwn() }) { Text("Сбросить") }
            },
            dismissButton = { TextButton(onClick = { confirm = 0 }) { Text("Отмена") } },
        )
    }
}

package app.twinkmapper

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.twinkmapper.core.EffectsCache
import app.twinkmapper.core.ConfigSync
import app.twinkmapper.core.DeviceConfig
import app.twinkmapper.core.Discovery
import app.twinkmapper.core.EffectParams
import app.twinkmapper.core.GenEditor
import app.twinkmapper.core.GenCopyResult
import app.twinkmapper.core.GenEffect
import app.twinkmapper.core.GenEngine
import app.twinkmapper.core.GenTransfer
import app.twinkmapper.core.GlobalEffectParams
import app.twinkmapper.core.Found
import app.twinkmapper.core.GtEffects
import app.twinkmapper.core.GtProtocol
import app.twinkmapper.core.Identity
import app.twinkmapper.core.ScheduleRule
import app.twinkmapper.core.ScheduleStatus
import app.twinkmapper.core.Strip
import app.twinkmapper.core.StripBook
import app.twinkmapper.core.TwinkClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.TimeZone

/** Пользовательские эффекты на ленте: [slots] по номеру слота, null - слот свободен. */
data class GenInfo(val version: Int, val slots: List<GenEffect?>) {
    /** Сколько номеров эффектов знает лента: встроенные и все слоты. */
    val effectCount: Int get() = GtEffects.COUNT + slots.size

    /** Эффект по общему номеру (22 и дальше - слоты); null для встроенных и свободных слотов. */
    fun effectAt(index: Int): GenEffect? = slots.getOrNull(index - GtEffects.COUNT)
}

/**
 * Эффект-генератор в редакторе. [slot] - слот ленты, куда он сохранится (у нового эффекта - первый свободный);
 * [original] - как эффект записан на ленте сейчас (null у нового), по нему видно, что правки есть.
 */
data class GenEditing(val slot: Int, val effect: GenEffect, val original: GenEffect?) {
    val changed: Boolean get() = effect != original
}

/** Часы ленты и правила расписания вкл/выкл. */
data class ScheduleInfo(val status: ScheduleStatus, val rules: List<ScheduleRule>)

/**
 * Управление лентой, как во вкладках «настройки» и «эффекты» оригинального приложения GyverTwink:
 * поиск лент в сети, питание, яркость, таймер выключения, автосмена эффектов, выбор эффекта и его параметры.
 *
 * Работает всегда с одной, активной лентой ([host], [port]). При смене активной ленты вызывается [reset]:
 * состояние прежней забывается, а ответы на её запросы, которые ещё в пути, отбрасываются (счётчик [epoch]).
 * Список лент ведёт [MainViewModel]: контроллер только сообщает ему о найденных лентах и их ответах.
 *
 * Прошивка отбрасывает пакеты, пришедшие раньше 50 мс после предыдущего, поэтому весь обмен идёт через
 * один замок с паузой [MIN_GAP_MS]. Команды ползунков копятся в очереди по ключу: при протяжке уходит
 * только последнее значение каждой команды.
 */
class DeviceController(
    private val scope: CoroutineScope,
    private val host: () -> String,
    private val port: () -> Int,
    /** Поиск нашёл ленты (с номером чипа и возможностями, если прошивка новая). */
    private val onFound: (List<Found>) -> Unit,
    /** Активная лента назвала себя: по нему приложение узнаёт ленту и берёт с прошивки «первый светодиод отключён». */
    private val onIdentity: (Identity) -> Unit,
    /** Число светодиодов активной ленты (всегда берётся с прошивки). */
    private val onLedCount: (Int) -> Unit,
    private val onMessage: (String) -> Unit,
    private val stripId: () -> String?,
    private val loadCache: (String) -> String?,
    private val saveCache: (String, String) -> Unit,
) {
    var searching by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var config by mutableStateOf<DeviceConfig?>(null)
        private set
    var effectIndex by mutableIntStateOf(0)
        private set

    /** Какое питание просит пользователь, пока лента это не подтвердила; null - ждать нечего. */
    var powerWanted by mutableStateOf<Boolean?>(null)
        private set
    private var powerJob: Job? = null
    var effect by mutableStateOf<EffectParams?>(null)
        private set

    /** false - [effect] взят из кэша или ещё не пришёл: менять его нельзя. */
    var effectFresh by mutableStateOf(false)
        private set
    private var globalsFresh = false
    private var userFxFresh = false

    /** Слоты уже спрашивали у ленты в этом подключении (прошивка без генератора тоже ответ): повторно не читаем. */
    private var userFxAsked = false
    private var userFxLoading = false

    /** Вкладку «Эффекты» открывали: слоты нужны и при следующем подключении. Остальным вкладкам они не нужны. */
    private var slotsWanted = false

    private var cache = EffectsCache()
    private var cacheId: String? = null
    private var lastConfigMs = 0L

    /** Общие масштаб и скорость эффектов; null — прошивка без них или ещё не загружены. */
    var globals by mutableStateOf<GlobalEffectParams?>(null)
        private set

    /** Пользовательские эффекты из слотов ленты; null - прошивка без генератора (или другой версии движка) либо слоты ещё не загружены. */
    var userFx by mutableStateOf<GenInfo?>(null)
        private set

    /** Открытый редактор эффекта-генератора; пока он открыт, приложение держит черновик на ленте. */
    var editing by mutableStateOf<GenEditing?>(null)
        private set

    /** Идёт запись или удаление слота. */
    var editorBusy by mutableStateOf(false)
        private set

    /** null — прошивка без расписания или оно ещё не загружено. */
    var schedule by mutableStateOf<ScheduleInfo?>(null)
        private set

    /**
     * Настройки и расписание из прошлого подключения: показываются, пока лента не ответила, менять их нельзя.
     * Часы ленты в кэше устарели, поэтому экран их не показывает, пока нет живого ответа.
     */
    var cachedConfig by mutableStateOf<DeviceConfig?>(null)
        private set
    var cachedSchedule by mutableStateOf<ScheduleInfo?>(null)
        private set

    private val netLock = Mutex()
    private var lastNet = 0L
    private val pending = LinkedHashMap<String, ByteArray>()
    private var running = false
    private var autoTried = false
    private var counter = 0

    /** Когда пользователь последний раз сам выбрал эффект: ответ ленты, снятый раньше, не должен вернуть прежний. */
    private var lastSelectMs = 0L
    private var syncing = false

    /** Ключи настроек, отправленных, но ещё не подтверждённых лентой (см. [ConfigSync]). */
    private val dirty = LinkedHashSet<String>()
    private var verifyJob: Job? = null

    /** Растёт при каждой смене активной ленты; запрос, начатый при другом значении, свой результат не применяет. */
    private var epoch = 0

    private suspend fun <T> net(block: () -> T): T = netLock.withLock {
        val gap = MIN_GAP_MS - (SystemClock.elapsedRealtime() - lastNet)
        if (gap > 0) delay(gap)
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            lastNet = SystemClock.elapsedRealtime()
        }
    }

    /** Запрос к активной ленте вне контроллера: через общую очередь, чтобы прошивка не отбросила пакет. */
    suspend fun <T> queued(block: () -> T): T = net(block)

    private fun describe(e: Exception): String = when (e) {
        is TwinkClient.NoReplyException -> e.message + ". Проверьте IP и что телефон в той же Wi-Fi сети"
        else -> if (e.message?.contains("EPERM") == true)
            "Android заблокировал приложению доступ к сети. Проверьте VPN и ограничения батареи и трафика"
        else e.message ?: e.javaClass.simpleName
    }

    // ---------- подключение ----------

    /** Один раз за запуск: пробует IP активной ленты, а если лента не ответила (или лент ещё нет) — ищет в сети. */
    fun autoConnect() {
        if (autoTried || config != null) return
        autoTried = true
        restoreCache()
        if (host().isBlank()) search() else load(searchOnFail = true)
    }

    /**
     * Активной стала другая лента (или никакой): забываем состояние прежней и очередь её команд.
     * Подключение к новой — отдельным [refresh].
     */
    fun reset() {
        saveEffects()   // пока состояние ещё принадлежит прежней ленте
        epoch++
        synchronized(pending) { pending.clear() }
        verifyJob?.cancel()
        synchronized(dirty) { dirty.clear() }
        powerJob?.cancel()
        powerWanted = null
        config = null
        effect = null
        globals = null
        userFx = null
        editing = null
        editorBusy = false
        schedule = null
        loading = false
        effectFresh = false
        globalsFresh = false
        userFxFresh = false
        userFxAsked = false
        userFxLoading = false
        slotsWanted = false
        lastConfigMs = 0L
        restoreCache()
    }

    private fun restoreCache() {
        cacheId = stripId()
        cache = EffectsCache.decode(cacheId?.let(loadCache))
        effectIndex = cache.index
        globals = cache.globals
        userFx = cache.slots?.let { GenInfo(cache.genVersion, it) }
        effect = cached(effectIndex)
        cachedConfig = cache.config
        cachedSchedule = cache.scheduleStatus?.let { s -> cache.rules?.let { ScheduleInfo(s, it) } }
    }

    private fun cached(index: Int): EffectParams? =
        cache.params[index]?.let { p -> globals?.let { p.withGlobal(it, index) } ?: p }

    /** Запоминает то, что сейчас известно об эффектах активной ленты. */
    fun saveEffects() {
        val id = cacheId ?: return
        val e = effect
        cache = cache.copy(
            index = effectIndex,
            params = if (e != null) cache.params + (effectIndex to e) else cache.params,
            globals = globals ?: cache.globals,
            genVersion = userFx?.version ?: cache.genVersion,
            slots = userFx?.slots ?: cache.slots,
            config = config ?: cache.config,
            scheduleStatus = schedule?.status ?: cache.scheduleStatus,
            rules = schedule?.rules ?: cache.rules,
        )
        saveCache(id, cache.encode())
    }

    /** Запрашивает настройки у ленты по текущему IP. */
    fun refresh() = load(searchOnFail = false)

    private fun load(searchOnFail: Boolean) {
        if (loading || host().isBlank()) return
        val gen = epoch
        loading = true
        scope.launch {
            val h = host()
            val p = port()
            try {
                val c = net { TwinkClient(h, p).queryConfig() }
                if (gen != epoch) return@launch
                config = c
                saveEffects()
                lastConfigMs = SystemClock.elapsedRealtime()
                c.currentEffect?.let { effectIndex = it }
                onLedCount(c.ledCount) // число светодиодов всегда берём с ленты, вручную его вводить не нужно
                // запросы идут по очереди: сначала одиночные (эффект, общие параметры, имя ленты),
                // потом расписание (до 8 правил подряд). Слоты эффектов читаются, только когда открыта вкладка «Эффекты»
                selectEffect(effectIndex, commit = false)
                loadGlobals()
                loadIdentity()
                loadSchedule()
                userFxAsked = false
                if (slotsWanted) loadUserEffects()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen != epoch) return@launch
                // связи нет: последние известные настройки остаются на экране, но недоступны для правки
                config?.let { cachedConfig = it }
                schedule?.let { cachedSchedule = it }
                config = null
                effect = null
                effectFresh = false
                userFx = null
                schedule = null
                if (searchOnFail) search() else onMessage(describe(e))
            } finally {
                if (gen == epoch) loading = false
            }
        }
    }

    /** Спрашивает у активной ленты номер чипа и возможности прошивки. Старая прошивка отвечает неполно. */
    private fun loadIdentity() {
        val gen = epoch
        scope.launch {
            val h = host()
            val p = port()
            try {
                val id = net { TwinkClient(h, p).queryIdentity() }
                if (id != null && gen == epoch) {
                    onIdentity(id)
                    cacheId = stripId()   // по номеру чипа лента могла получить новый id
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // не критично: прошивка останется «неизвестной», ленту всё равно можно использовать
            }
        }
    }

    /**
     * Проверка ленты по IP перед добавлением в список: настройки (подтверждают, что это лента) и имя.
     * Бросает исключение, если лента не ответила.
     */
    suspend fun probe(ip: String, port: Int): Pair<DeviceConfig, Identity?> {
        val c = net { TwinkClient(ip, port).queryConfig() }
        val id = try {
            net { TwinkClient(ip, port).queryIdentity() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return c to id
    }

    /**
     * Ищет ленты широковещательным запросом и отдаёт их списку лент ([onFound]).
     * Если среди найденных есть активная, подтягивает её настройки.
     */
    fun search() {
        if (searching) return
        scope.launch {
            searching = true
            try {
                val p = port()
                val h = host()
                val found = withContext(Dispatchers.IO) { Discovery.search(port = p, also = listOf(h)) }
                if (found.isEmpty()) {
                    onMessage("Ленты не найдены. Проверьте питание и что телефон в той же Wi-Fi сети")
                } else {
                    onFound(found)
                    // после onFound активная лента могла сменить IP или появиться впервые
                    if (found.any { it.ip == host() }) refresh()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(describe(e))
            } finally {
                searching = false
            }
        }
    }

    // ---------- очередь команд ----------

    private fun enqueue(key: String, packet: ByteArray) {
        val start = synchronized(pending) {
            pending[key] = packet
            val first = !running
            running = true
            first
        }
        if (start) scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            val next: ByteArray = synchronized(pending) {
                val e = pending.entries.firstOrNull()
                if (e == null) {
                    running = false
                    null
                } else {
                    val v = e.value
                    pending.remove(e.key)
                    v
                }
            } ?: run {
                saveEffects()   // очередь опустела: настройки и правила, которые только что менялись, уходят в кэш
                return
            }
            val h = host()
            val p = port()
            try {
                net { TwinkClient(h, p).send(next) }
            } catch (e: CancellationException) {
                synchronized(pending) { running = false }
                throw e
            } catch (e: Exception) {
                synchronized(pending) {
                    pending.clear()
                    running = false
                }
                onMessage(describe(e))
                return
            }
        }
    }

    private fun change(key: String, packet: ByteArray, edit: (DeviceConfig) -> DeviceConfig) {
        val c = config ?: return
        config = edit(c)
        enqueue(key, packet)
        if (key in ConfigSync.KEYS) {
            synchronized(dirty) { dirty.add(key) }
            scheduleVerify()
        }
    }

    /**
     * Через секунду после последней настройки читаем настройки с ленты и повторяем те, что не применились
     * (пакет потерялся). Без этого переключатель показывал «выключено», а лента продолжала менять эффекты.
     */
    private fun scheduleVerify() {
        verifyJob?.cancel()
        val gen = epoch
        verifyJob = scope.launch {
            repeat(VERIFY_ATTEMPTS) {
                delay(VERIFY_DELAY_MS)
                while (synchronized(pending) { running }) delay(100)
                val keys = synchronized(dirty) { dirty.toSet() }
                if (keys.isEmpty()) return@launch
                val h = host()
                val p = port()
                val remote = try {
                    net { TwinkClient(h, p).queryConfig(attempts = 2, timeoutMs = 500) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@repeat
                }
                if (gen != epoch) return@launch
                val local = config ?: return@launch
                val fixes = ConfigSync.fixes(local, remote, keys)
                if (fixes.isEmpty()) {
                    synchronized(dirty) { dirty.removeAll(keys) }
                    return@launch
                }
                fixes.forEach { (k, packet) -> enqueue(k, packet) }
            }
            synchronized(dirty) { dirty.clear() }
        }
    }

    // ---------- настройки ----------

    /**
     * Питание меняется и без связи: команда повторяется, пока лента не подтвердит её настройками
     * или не выйдет [POWER_WAIT_MS]. Повторное переключение заменяет прежнее желание.
     */
    fun setPower(on: Boolean) {
        if (host().isBlank()) return
        powerJob?.cancel()
        powerWanted = on
        val gen = epoch
        powerJob = scope.launch {
            val h = host()
            val p = port()
            val end = SystemClock.elapsedRealtime() + POWER_WAIT_MS
            while (gen == epoch && SystemClock.elapsedRealtime() < end) {
                val remote = try {
                    net {
                        val client = TwinkClient(h, p)
                        client.send(GtProtocol.setPower(on))
                        Thread.sleep(MIN_GAP_MS) // иначе прошивка отбросит запрос
                        // повторы идут из одного сокета: запоздавший ответ на первый запрос тоже будет принят
                        client.queryConfig(attempts = 3, timeoutMs = 1500)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null // лента пока не в сети: пробуем снова
                }
                if (gen != epoch) return@launch
                if (remote != null && remote.power == on) {
                    powerWanted = null
                    cachedConfig = cachedConfig?.copy(power = on)
                    val local = config
                    if (local != null) {
                        config = local.copy(power = on)
                        saveEffects()
                    } else refresh() // связь вернулась: читаем остальные настройки
                    return@launch
                }
                delay(POWER_RETRY_MS)
            }
            if (gen != epoch) return@launch
            powerWanted = null
            onMessage("Лента не подтвердила команду, но могла её выполнить")
        }
    }

    fun setBrightness(v: Int) = change("bri", GtProtocol.setBrightness(v)) { it.copy(bright = v.coerceIn(0, 255)) }

    fun setAutoSwitch(on: Boolean) = change("auto", GtProtocol.setAutoSwitch(on)) { it.copy(autoSwitch = on) }

    fun setRandomSwitch(on: Boolean) = change("rnd", GtProtocol.setRandomSwitch(on)) { it.copy(random = on) }

    fun setSwitchPeriod(min: Int) = change("prd", GtProtocol.setSwitchPeriod(min)) { it.copy(periodMin = min.coerceIn(1, 10)) }

    fun setOffTimerEnabled(on: Boolean) = change("offT", GtProtocol.setOffTimerEnabled(on)) { it.copy(offTimer = on) }

    fun setOffMinutes(min: Int) = change("offS", GtProtocol.setOffTimerMinutes(min)) { it.copy(offMinutes = min.coerceIn(1, 240)) }

    fun setLedCount(n: Int) {
        val v = n.coerceIn(1, GtProtocol.MAX_LEDS)
        change("count", GtProtocol.setLedCount(v)) { it.copy(ledCount = v) }
        onLedCount(v)
    }

    fun nextEffect() {
        if (config != null) enqueue("next${counter++}", GtProtocol.nextEffect())
    }

    // ---------- расписание вкл/выкл ----------

    /** Часовой пояс телефона в минутах; лента хранит его шагами по 15 минут. */
    private fun phoneTzMinutes(): Int = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000 / 15 * 15

    /**
     * Читает состояние и правила. Если у ленты нет времени (нет NTP), отдаёт ей время телефона;
     * если пояс на ленте отличается от пояса телефона, исправляет его, не трогая часы.
     */
    private fun loadSchedule() {
        val gen = epoch
        scope.launch {
            val h = host()
            val p = port()
            try {
                val first = net { TwinkClient(h, p).queryScheduleStatus() } ?: run {
                    if (gen == epoch) {
                        schedule = null // прошивка без расписания
                        cachedSchedule = null
                        cache = cache.copy(scheduleStatus = null, rules = null)
                        saveEffects()
                    }
                    return@launch
                }
                var st: ScheduleStatus = first
                val tz = phoneTzMinutes()
                if (st.timeSource == 0 || st.tzMinutes != tz) {
                    val setClock = st.timeSource == 0
                    net { TwinkClient(h, p).send(GtProtocol.setTime(System.currentTimeMillis() / 1000, tz, setClock)) }
                    st = net { TwinkClient(h, p).queryScheduleStatus() } ?: st
                }
                val rules = (0 until st.ruleCount.coerceAtMost(MAX_RULES)).map { i -> net { TwinkClient(h, p).queryRule(i) } }
                if (gen == epoch) {
                    schedule = ScheduleInfo(st, rules)
                    saveEffects()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(describe(e))
            }
        }
    }

    /**
     * Читает пользовательские эффекты из слотов ленты. Прошивка без генератора (или с другой версией движка,
     * предпросмотр которой не совпал бы с лентой) на запрос не отвечает: тогда эффекты просто скрыты.
     */
    private fun loadUserEffects() {
        if (userFxAsked || userFxLoading || config == null) return
        val gen = epoch
        userFxLoading = true
        scope.launch {
            val h = host()
            val p = port()
            try {
                val caps = net { TwinkClient(h, p).queryGenCaps() }
                if (caps == null || caps.version != GenEngine.VERSION) {
                    if (gen == epoch) {
                        userFxAsked = true
                        userFx = null
                        cache = cache.copy(slots = null)
                        saveEffects()
                    }
                    return@launch
                }
                val slots = (0 until caps.slots.coerceAtMost(GtEffects.SLOTS)).map { i ->
                    if ((caps.usedMask shr i) and 1 != 0) net { TwinkClient(h, p).queryGenSlot(i) }.effect else null
                }
                if (gen == epoch) {
                    userFx = GenInfo(caps.version, slots)
                    userFxFresh = true
                    userFxAsked = true
                    saveEffects()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(describe(e))
            } finally {
                if (gen == epoch) userFxLoading = false
            }
        }
    }

    /** Ставит часы ленты по времени телефона (когда у ленты нет интернета для NTP). */
    fun syncTime() {
        val info = schedule ?: return
        scope.launch {
            val h = host()
            val p = port()
            try {
                net { TwinkClient(h, p).send(GtProtocol.setTime(System.currentTimeMillis() / 1000, phoneTzMinutes(), true)) }
                val st = net { TwinkClient(h, p).queryScheduleStatus() }
                if (st != null) schedule = info.copy(status = st)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(describe(e))
            }
        }
    }

    fun setRule(index: Int, rule: ScheduleRule) {
        val info = schedule ?: return
        if (index !in info.rules.indices) return
        schedule = info.copy(rules = info.rules.toMutableList().also { it[index] = rule })
        enqueue("rule$index", GtProtocol.writeRule(index, rule))
    }

    private fun rule(index: Int): ScheduleRule? = schedule?.rules?.getOrNull(index)

    /** Первое включение пустого правила: каждый день с 18:00 до 23:00. */
    fun setRuleEnabled(index: Int, on: Boolean) {
        val r = rule(index) ?: return
        val base = if (on && r.days == 0) r.copy(days = ScheduleRule.ALL_DAYS, onMin = 18 * 60, offMin = 23 * 60) else r
        setRule(index, base.copy(enabled = on))
    }

    fun setRuleOn(index: Int, minutes: Int) {
        val r = rule(index) ?: return
        setRule(index, r.copy(onMin = minutes.coerceIn(0, 1439)))
    }

    fun setRuleOff(index: Int, minutes: Int) {
        val r = rule(index) ?: return
        setRule(index, r.copy(offMin = minutes.coerceIn(0, 1439)))
    }

    /** [day]: 0 — понедельник … 6 — воскресенье. */
    fun setRuleDay(index: Int, day: Int, on: Boolean) {
        val r = rule(index) ?: return
        val bit = 1 shl day.coerceIn(0, 6)
        setRule(index, r.copy(days = if (on) r.days or bit else r.days and bit.inv()))
    }

    // ---------- эффекты ----------

    /**
     * Вкладка эффектов открыта: узнаём, какой эффект сейчас на ленте (автосмена могла его поменять),
     * показываем его и подтягиваем параметры. Старая прошивка текущий эффект не сообщает, тогда берём последний выбранный.
     */
    fun openEffects() {
        slotsWanted = true
        loadUserEffects()
        // только что подключились: эффект и общие параметры уже запрошены
        if (SystemClock.elapsedRealtime() - lastConfigMs < CONFIG_FRESH_MS) return
        scope.launch {
            val h = host()
            val p = port()
            try {
                net { TwinkClient(h, p).queryConfig() }.currentEffect?.let { effectIndex = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // не ответила: остаёмся на последнем известном эффекте, ошибку покажет следующий запрос
            }
            selectEffect(effectIndex, commit = false)   // только показать параметры: открытие вкладки не меняет эффект и не сбрасывает автосмену
            loadGlobals()
        }
    }

    /**
     * Вкладка «Эффекты» открыта: автосмена или кнопка на ленте могли поменять эффект. Спрашиваем у ленты,
     * что играет, и подстраиваем выбранный эффект и его параметры. Вызывается по таймеру из экрана.
     */
    fun syncEffect() {
        if (config == null || editing != null || editorBusy || syncing) return
        if (SystemClock.elapsedRealtime() - lastSelectMs < SYNC_QUIET_MS) return
        if (synchronized(pending) { pending.keys.any { it.startsWith("fx:") } }) return   // идёт правка параметров
        val gen = epoch
        syncing = true
        scope.launch {
            val h = host()
            val p = port()
            try {
                val cur = net { TwinkClient(h, p).queryConfig(attempts = 1, timeoutMs = 500) }.currentEffect
                val known = userFx?.effectCount ?: GtEffects.COUNT
                if (gen != epoch || cur == null || cur >= known || (cur == effectIndex && effectFresh)) return@launch
                if (SystemClock.elapsedRealtime() - lastSelectMs < SYNC_QUIET_MS) return@launch   // пока ждали, выбрали сами
                selectEffect(cur, commit = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // лента не ответила: попробуем в следующий раз
            } finally {
                syncing = false
            }
        }
    }

    /** Общие масштаб и скорость: старая прошивка не отвечает, тогда блок общих параметров не показывается. */
    private fun loadGlobals() {
        val gen = epoch
        scope.launch {
            val h = host()
            val p = port()
            try {
                val g = net { TwinkClient(h, p).queryGlobalParams() }
                if (gen != epoch) return@launch
                globals = g
                globalsFresh = g != null
                // эффект без своего значения мог прийти с прежними числами: приводим к общим
                if (g != null) effect = effect?.withGlobal(g, effectIndex)
                saveEffects()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // не ответила: остаёмся без общих параметров, ошибку покажут другие запросы
            }
        }
    }

    fun selectEffect(index: Int, commit: Boolean = true) {
        // номера слотов шлём только прошивке с генератором; показ параметров слота безвреден и без списка
        val count = userFx?.effectCount ?: if (commit) GtEffects.COUNT else GtEffects.TOTAL
        val idx = index.coerceIn(0, count - 1)
        if (commit) lastSelectMs = SystemClock.elapsedRealtime()
        effectIndex = idx
        effect = cached(idx)
        effectFresh = false
        synchronized(pending) { pending.keys.removeAll { it.startsWith("fx:") } }
        val gen = epoch
        scope.launch {
            val h = host()
            val p = port()
            try {
                // commit: эффект остаётся на ленте, автосмена считает период заново; иначе только параметры
                val e = net { if (commit) TwinkClient(h, p).queryEffect(idx) else TwinkClient(h, p).queryEffectView(idx) }
                if (effectIndex == idx && gen == epoch) {
                    effect = e
                    effectFresh = true
                    globals = globals?.withFavorite(idx, e.favorite) // ответ ленты точнее нашего списка
                    saveEffects()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(describe(e))
            }
        }
    }

    // ---------- редактор эффектов-генераторов ----------

    /**
     * Открывает редактор: [slot] - слот существующего эффекта, null - новый эффект в первом свободном слоте.
     * Черновик сразу уходит на ленту, в EEPROM ничего не пишется до [saveEditing].
     */
    fun startEditing(slot: Int?) {
        val info = userFx ?: return
        if (!userFxFresh) {
            onMessage("Свои эффекты ещё читаются с ленты, подождите")
            return
        }
        val target = slot ?: info.slots.indexOfFirst { it == null }
        if (target < 0) {
            onMessage("Все ${info.slots.size} слотов заняты: удалите один из своих эффектов")
            return
        }
        val original = info.slots.getOrNull(target)
        if (slot != null && original == null) return
        val effect = original ?: GenEditor.newEffect(info.slots.mapNotNull { it?.name })
        editing = GenEditing(target, effect, original)
        keepDraft()
    }

    /** Новое состояние редактируемого эффекта; корректный эффект сразу показывается на ленте. */
    fun editEffect(e: GenEffect) {
        val ed = editing ?: return
        editing = ed.copy(effect = e)
        if (e.isValid()) enqueue(DRAFT_KEY, GtProtocol.genDraft(e))
    }

    /** Повторяет черновик: лента держит его 30 секунд после последнего пакета, пока редактор открыт, его освежают. */
    fun keepDraft() {
        val e = editing?.effect ?: return
        if (e.isValid()) enqueue(DRAFT_KEY, GtProtocol.genDraft(e))
    }

    /** Закрывает редактор без сохранения: лента возвращается к выбранному эффекту. */
    fun closeEditing() {
        if (editing == null) return
        editing = null
        synchronized(pending) { pending.remove(DRAFT_KEY) }
        selectEffect(effectIndex)
    }

    /**
     * Записывает эффект в слот и проверяет чтением: запись повторяется, пока лента не вернёт те же байты.
     * Успех - редактор закрывается и на ленте показывается сохранённый эффект.
     */
    fun saveEditing() {
        val ed = editing ?: return
        val e = ed.effect
        if (editorBusy || !GenEditor.canSave(e)) return
        val gen = epoch
        editorBusy = true
        synchronized(pending) { pending.remove(DRAFT_KEY) }
        scope.launch {
            val h = host()
            val p = port()
            try {
                val saved = writeVerified(h, p, ed.slot, e)
                if (gen != epoch) return@launch
                if (saved) {
                    userFx = userFx?.let { info -> info.copy(slots = info.slots.toMutableList().also { it[ed.slot] = e }) }
                    editing = null
                    selectEffect(GtEffects.slotIndex(ed.slot))
                    onMessage("Эффект «${e.name}» сохранён в слот ${ed.slot + 1}")
                } else {
                    keepDraft()
                    onMessage("Лента не приняла эффект. Проверьте связь и повторите")
                }
            } catch (c: CancellationException) {
                throw c
            } catch (x: Exception) {
                if (gen == epoch) {
                    keepDraft()
                    onMessage(describe(x))
                }
            } finally {
                if (gen == epoch) editorBusy = false
            }
        }
    }

    /** Пишет эффект в слот ленты [h]:[p] и читает обратно; до 3 попыток. true - лента вернула те же байты. */
    private suspend fun writeVerified(h: String, p: Int, slot: Int, e: GenEffect): Boolean {
        for (attempt in 0 until 3) {
            if (!net { TwinkClient(h, p).writeGenSlot(slot, e) }) continue
            val back = net { TwinkClient(h, p).queryGenSlot(slot) }.effect
            if (back != null && back.toBytes().contentEquals(e.toBytes())) return true
        }
        return false
    }

    // ---------- перенос эффектов на другую ленту ----------

    /** Идёт копирование эффектов на другую ленту. */
    var transferBusy by mutableStateOf(false)
        private set

    /**
     * Копирует [effects] в свободные слоты ленты [target]; занятые слоты и совпадающие эффекты не трогаются.
     * Перед записью проверяется, что по адресу ленты отвечает именно она (номер чипа) и что на ней есть генератор.
     */
    fun copyEffectsTo(target: Strip, effects: List<GenEffect>) {
        if (transferBusy || effects.isEmpty()) return
        transferBusy = true
        scope.launch {
            try {
                val r = transfer(target, effects)
                onMessage(GenTransfer.summary(target.name, r))
            } catch (c: CancellationException) {
                throw c
            } catch (x: Exception) {
                onMessage(describe(x))
            } finally {
                transferBusy = false
            }
        }
    }

    private suspend fun transfer(target: Strip, effects: List<GenEffect>): GenCopyResult {
        val h = target.host
        val p = target.port
        if (target.hasChipId) {
            val id = net { TwinkClient(h, p).queryIdentity() } ?: throw TwinkClient.NoReplyException(h, p)
            if (StripBook.idOf(id, h) != target.id) {
                error("По адресу $h отвечает другая лента: адрес «${target.name}» изменился. Обновите её на вкладке «Лента»")
            }
        }
        val caps = net { TwinkClient(h, p).queryGenCaps() }
            ?: error("На ленте «${target.name}» нет генератора эффектов (нужна свежая прошивка) или она не отвечает")
        if (caps.version != GenEngine.VERSION) error("На ленте «${target.name}» другая версия движка эффектов, копировать нельзя")
        val slots = (0 until caps.slots.coerceAtMost(GtEffects.SLOTS)).map { i ->
            if ((caps.usedMask shr i) and 1 != 0) net { TwinkClient(h, p).queryGenSlot(i) }.effect else null
        }
        val plan = GenTransfer.plan(effects, slots)
        var copied = 0
        var failed = 0
        for ((index, a) in plan.assignments.withIndex()) {
            val (slot, e) = a
            val ok = try {
                writeVerified(h, p, slot, e)
            } catch (c: CancellationException) {
                throw c
            } catch (x: Exception) {
                // лента пропала: остальные эффекты тоже не запишутся
                failed += plan.assignments.size - index
                break
            }
            if (ok) copied++ else failed++
        }
        return GenCopyResult(copied, plan.duplicates, plan.noRoom, failed)
    }

    /** Удаляет эффект из слота ленты (у нового эффекта слот пуст, удалять нечего). */
    fun deleteEditing() {
        val ed = editing ?: return
        if (editorBusy || ed.original == null) return
        val gen = epoch
        editorBusy = true
        synchronized(pending) { pending.remove(DRAFT_KEY) }
        scope.launch {
            val h = host()
            val p = port()
            try {
                if (net { TwinkClient(h, p).deleteGenSlot(ed.slot) } && gen == epoch) {
                    userFx = userFx?.let { info -> info.copy(slots = info.slots.toMutableList().also { it[ed.slot] = null }) }
                    editing = null
                    selectEffect(0)
                    onMessage("Эффект «${ed.original.name}» удалён")
                } else if (gen == epoch) {
                    keepDraft()
                    onMessage("Лента не приняла команду удаления")
                }
            } catch (c: CancellationException) {
                throw c
            } catch (x: Exception) {
                if (gen == epoch) {
                    keepDraft()
                    onMessage(describe(x))
                }
            } finally {
                if (gen == epoch) editorBusy = false
            }
        }
    }

    private fun changeEffect(key: String, packet: ByteArray, edit: (EffectParams) -> EffectParams) {
        val e = effect ?: return
        if (!effectFresh) return
        effect = edit(e)
        enqueue("fx:$key", packet)
    }

    fun setFavorite(on: Boolean) {
        if (effect == null || !effectFresh) return
        changeEffect("fav", GtProtocol.setFavorite(on)) { it.copy(favorite = on) }
        globals = globals?.withFavorite(effectIndex, on)
    }

    /** Масштаб выбранного эффекта: с этого момента у него своё значение. */
    fun setScale(v: Int) = changeEffect("scale", GtProtocol.setScale(v)) { it.copy(scale = v.coerceIn(0, 255), ownScale = true) }

    /** Скорость выбранного эффекта: с этого момента у него своё значение. */
    fun setSpeed(v: Int) = changeEffect("speed", GtProtocol.setSpeed(v)) { it.copy(speed = v.coerceIn(0, 255), ownSpeed = true) }

    /** Масштаб выбранного эффекта снова общий. */
    fun resetOwnScale() = resetOwn("scale", GtProtocol.resetOwnScale()) { it.copy(ownScale = false) }

    /** Скорость выбранного эффекта снова общая. */
    fun resetOwnSpeed() = resetOwn("speed", GtProtocol.resetOwnSpeed()) { it.copy(ownSpeed = false) }

    /**
     * Сброс «своего» значения у выбранного эффекта. Команда повторяется, пока лента не ответит параметрами эффекта:
     * на экране остаётся то, что лента подтвердила, а не то, что мы предположили.
     */
    private fun resetOwn(key: String, packet: ByteArray, edit: (EffectParams) -> EffectParams) {
        val g = globals ?: return
        val e = effect ?: return
        val idx = effectIndex
        val gen = epoch
        effect = edit(e).withGlobal(g, idx)
        // значение, не успевшее уйти на ленту, после сброса не нужно: оно снова сделало бы его своим
        synchronized(pending) { pending.remove("fx:$key") }
        scope.launch {
            val h = host()
            val p = port()
            try {
                val r = net { TwinkClient(h, p).resetEffect(packet) }
                if (gen == epoch && effectIndex == idx) effect = r
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (gen == epoch) onMessage(describe(ex))
            }
        }
    }

    /** Общий масштаб градиентов ([noise] = false) или шума. Эффекты без своего значения идут за ним. */
    fun setGlobalScale(noise: Boolean, v: Int) {
        if (!globalsFresh) return
        val g = globals ?: return
        val x = v.coerceIn(0, 255)
        val ng = if (noise) g.copy(scaleNoise = x) else g.copy(scaleGradient = x)
        globals = ng
        effect = effect?.withGlobal(ng, effectIndex)
        enqueue(
            if (noise) "fxg:noise" else "fxg:grad",
            if (noise) GtProtocol.setGlobalScaleNoise(x) else GtProtocol.setGlobalScaleGradient(x),
        )
    }

    /** Общая скорость эффектов. */
    fun setGlobalSpeed(v: Int) {
        if (!globalsFresh) return
        val g = globals ?: return
        val ng = g.copy(speed = v.coerceIn(0, 255))
        globals = ng
        effect = effect?.withGlobal(ng, effectIndex)
        enqueue("fxg:speed", GtProtocol.setGlobalSpeed(ng.speed))
    }

    /**
     * Общие масштаб и скорость возвращаются к заводским (масштаб 50, скорость 150); свои значения эффектов не трогаются.
     * Команды идемпотентны, но ответа не дают: шлём и сверяем с лентой, при расхождении повторяем.
     */
    fun resetGlobals() {
        if (!globalsFresh) return
        val g = globals ?: return
        val idx = effectIndex
        val gen = epoch
        val want = g.factory()
        globals = want
        effect = effect?.withGlobal(want, idx)
        // ещё не ушедшие общие значения после сброса не нужны
        synchronized(pending) { pending.keys.removeAll { it == "fxg:grad" || it == "fxg:noise" || it == "fxg:speed" } }
        scope.launch {
            val h = host()
            val p = port()
            try {
                repeat(RESET_ATTEMPTS) {
                    net { TwinkClient(h, p).send(GtProtocol.setGlobalScaleGradient(want.scaleGradient)) }
                    net { TwinkClient(h, p).send(GtProtocol.setGlobalScaleNoise(want.scaleNoise)) }
                    net { TwinkClient(h, p).send(GtProtocol.setGlobalSpeed(want.speed)) }
                    val r = net { TwinkClient(h, p).queryGlobalParams() }
                    if (gen != epoch) return@launch
                    if (r != null && r.scaleGradient == want.scaleGradient && r.scaleNoise == want.scaleNoise && r.speed == want.speed) {
                        globals = r
                        return@launch
                    }
                }
                onMessage("Лента не подтвердила сброс общих значений")
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (gen == epoch) onMessage(describe(ex))
            }
        }
    }

    /**
     * У всех эффектов масштаб и скорость снова общие. Команда идемпотентна, но ответа не даёт, поэтому шлём её дважды
     * и сверяем с лентой: спрашиваем выбранный эффект и повторяем, пока у него остаются свои значения.
     */
    fun resetAllOwn() {
        if (!globalsFresh) return
        val g = globals ?: return
        val idx = effectIndex
        val gen = epoch
        // ещё не ушедшие на ленту масштаб и скорость выбранного эффекта после сброса не нужны
        synchronized(pending) { pending.keys.removeAll { it == "fx:scale" || it == "fx:speed" } }
        effect = effect?.copy(ownScale = false, ownSpeed = false)?.withGlobal(g, idx)
        scope.launch {
            val h = host()
            val p = port()
            try {
                repeat(RESET_ATTEMPTS) {
                    net { TwinkClient(h, p).send(GtProtocol.resetAllOwn()) }
                    net { TwinkClient(h, p).send(GtProtocol.resetAllOwn()) }
                    val r = net { TwinkClient(h, p).queryEffect(idx) }
                    if (gen != epoch) return@launch
                    if (effectIndex == idx) effect = r
                    if (!r.ownScale && !r.ownSpeed) return@launch
                }
                onMessage("Лента не подтвердила сброс: у эффекта остались свои значения")
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                if (gen == epoch) onMessage(describe(ex))
            }
        }
    }

    /**
     * Ушли с вкладки эффектов. Новая прошивка форс после выбора эффекта не держит (остаётся только показ черновика
     * редактора), а старая показывает выбранный эффект, пока он «форсирован»: любая команда настроек снимает форс,
     * поэтому повторяем текущую яркость (оригинал делал так же командой 2, 7).
     */
    fun leaveEffects() {
        val c = config ?: return
        enqueue("bri", GtProtocol.setBrightness(c.bright))
    }

    private companion object {
        /** Ключ в очереди команд: из нескольких черновиков уходит только последний. */
        const val DRAFT_KEY = "gen:draft"

        /** Пауза между пакетами; прошивка отбрасывает пакеты чаще, чем раз в 50 мс. */
        const val MIN_GAP_MS = 70L

        /** Сколько раз повторяем сброс всех «своих» значений, пока лента не подтвердит. */
        const val RESET_ATTEMPTS = 3

        /** Проверка настроек: через сколько после последней команды читать ленту и сколько раз повторять недошедшие. */
        const val VERIFY_DELAY_MS = 1200L
        const val VERIFY_ATTEMPTS = 3

        /** Сколько ждём ленту после переключения питания: обрывы связи длятся десятки секунд. */
        const val POWER_WAIT_MS = 90_000L
        const val POWER_RETRY_MS = 1000L

        /** После ручного выбора эффекта опрос ленты молчит: ответ мог быть снят до того, как команда дошла. */
        const val SYNC_QUIET_MS = 2500L
        const val CONFIG_FRESH_MS = 3000L

        /** Сколько правил показываем (в прошивке SCHED_RULES = 4). */
        const val MAX_RULES = 8
    }
}

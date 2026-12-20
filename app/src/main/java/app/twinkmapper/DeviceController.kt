package app.twinkmapper

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.twinkmapper.core.DeviceConfig
import app.twinkmapper.core.Discovery
import app.twinkmapper.core.EffectParams
import app.twinkmapper.core.GtEffects
import app.twinkmapper.core.GtProtocol
import app.twinkmapper.core.ScheduleRule
import app.twinkmapper.core.ScheduleStatus
import app.twinkmapper.core.TwinkClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.TimeZone

/** Часы ленты и правила расписания вкл/выкл. */
data class ScheduleInfo(val status: ScheduleStatus, val rules: List<ScheduleRule>)

/**
 * Управление лентой, как во вкладках «настройки» и «эффекты» оригинального приложения GyverTwink:
 * поиск лент в сети, питание, яркость, таймер выключения, автосмена эффектов, выбор эффекта и его параметры.
 *
 * Прошивка отбрасывает пакеты, пришедшие раньше 50 мс после предыдущего, поэтому весь обмен идёт через
 * один замок с паузой [MIN_GAP_MS]. Команды ползунков копятся в очереди по ключу: при протяжке уходит
 * только последнее значение каждой команды.
 */
class DeviceController(
    private val scope: CoroutineScope,
    private val host: () -> String,
    private val port: () -> Int,
    private val onHost: (String) -> Unit,
    private val onLedCount: (Int) -> Unit,
    private val onMessage: (String) -> Unit,
) {
    var devices by mutableStateOf<List<String>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var config by mutableStateOf<DeviceConfig?>(null)
        private set
    var effectIndex by mutableIntStateOf(0)
        private set
    var effect by mutableStateOf<EffectParams?>(null)
        private set

    /** null — прошивка без расписания или оно ещё не загружено. */
    var schedule by mutableStateOf<ScheduleInfo?>(null)
        private set

    private val netLock = Mutex()
    private var lastNet = 0L
    private val pending = LinkedHashMap<String, ByteArray>()
    private var running = false
    private var autoTried = false
    private var counter = 0

    private suspend fun <T> net(block: () -> T): T = netLock.withLock {
        val gap = MIN_GAP_MS - (SystemClock.elapsedRealtime() - lastNet)
        if (gap > 0) delay(gap)
        try {
            withContext(Dispatchers.IO) { block() }
        } finally {
            lastNet = SystemClock.elapsedRealtime()
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is TwinkClient.NoReplyException -> e.message + ". Проверьте IP и что телефон в той же Wi-Fi сети"
        else -> e.message ?: e.javaClass.simpleName
    }

    // ---------- подключение ----------

    /** Один раз за запуск: пробует сохранённый IP, а если лента не ответила — ищет в сети. */
    fun autoConnect() {
        if (autoTried || config != null) return
        autoTried = true
        load(searchOnFail = true)
    }

    /** Запрашивает настройки у ленты по текущему IP. */
    fun refresh() = load(searchOnFail = false)

    private fun load(searchOnFail: Boolean) {
        if (loading) return
        scope.launch {
            loading = true
            val h = host()
            val p = port()
            try {
                val c = net { TwinkClient(h, p).queryConfig() }
                config = c
                c.currentEffect?.let { effectIndex = it }
                loadSchedule()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                config = null
                effect = null
                schedule = null
                if (searchOnFail) search() else onMessage(describe(e))
            } finally {
                loading = false
            }
        }
    }

    /** Выбирает ленту по IP и подтягивает её настройки. */
    fun select(ip: String) {
        val addr = ip.trim()
        if (addr.isEmpty()) return
        synchronized(pending) { pending.clear() }
        effect = null
        schedule = null
        onHost(addr)
        refresh()
    }

    /** Ищет ленты широковещательным запросом; одну найденную (или первую) сразу выбирает. */
    fun search() {
        if (searching) return
        scope.launch {
            searching = true
            try {
                val p = port()
                val ips = withContext(Dispatchers.IO) { Discovery.search(port = p) }
                devices = ips
                when {
                    ips.isEmpty() -> onMessage("Ленты не найдены. Проверьте питание и что телефон в той же Wi-Fi сети")
                    host() in ips -> refresh()
                    else -> select(ips.first())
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
            } ?: return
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
    }

    // ---------- настройки ----------

    fun setPower(on: Boolean) = change("power", GtProtocol.setPower(on)) { it.copy(power = on) }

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
        scope.launch {
            val h = host()
            val p = port()
            try {
                val first = net { TwinkClient(h, p).queryScheduleStatus() } ?: run {
                    schedule = null // прошивка без расписания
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
                schedule = ScheduleInfo(st, rules)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(describe(e))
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
            selectEffect(effectIndex)
        }
    }

    fun selectEffect(index: Int) {
        val idx = index.coerceIn(0, GtEffects.COUNT - 1)
        effectIndex = idx
        effect = null
        synchronized(pending) { pending.keys.removeAll { it.startsWith("fx:") } }
        scope.launch {
            val h = host()
            val p = port()
            try {
                val e = net { TwinkClient(h, p).queryEffect(idx) }
                if (effectIndex == idx) effect = e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onMessage(describe(e))
            }
        }
    }

    private fun changeEffect(key: String, packet: ByteArray, edit: (EffectParams) -> EffectParams) {
        val e = effect ?: return
        effect = edit(e)
        enqueue("fx:$key", packet)
    }

    fun setFavorite(on: Boolean) = changeEffect("fav", GtProtocol.setFavorite(on)) { it.copy(favorite = on) }

    fun setScale(v: Int) = changeEffect("scale", GtProtocol.setScale(v)) { it.copy(scale = v.coerceIn(0, 255)) }

    fun setSpeed(v: Int) = changeEffect("speed", GtProtocol.setSpeed(v)) { it.copy(speed = v.coerceIn(0, 255)) }

    /**
     * Ушли с вкладки эффектов: прошивка показывает выбранный эффект, пока он «форсирован». Любая команда
     * настроек снимает форс, поэтому просто повторяем текущую яркость (оригинал делал так же командой 2, 7).
     */
    fun leaveEffects() {
        val c = config ?: return
        enqueue("bri", GtProtocol.setBrightness(c.bright))
    }

    private companion object {
        /** Пауза между пакетами; прошивка отбрасывает пакеты чаще, чем раз в 50 мс. */
        const val MIN_GAP_MS = 70L

        /** Сколько правил показываем (в прошивке SCHED_RULES = 4). */
        const val MAX_RULES = 8
    }
}

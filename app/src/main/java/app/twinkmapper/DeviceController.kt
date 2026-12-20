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
import app.twinkmapper.core.TwinkClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
                config = net { TwinkClient(h, p).queryConfig() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                config = null
                effect = null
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

    // ---------- эффекты ----------

    /** Вкладка эффектов открыта: показываем выбранный эффект на ленте и подтягиваем его параметры. */
    fun openEffects() = selectEffect(effectIndex)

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
    }
}

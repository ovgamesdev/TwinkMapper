package app.twinkmapper.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import kotlin.coroutines.cancellation.CancellationException

/**
 * Блокирующий UDP-клиент ленты. Вызывать не из главного потока.
 *
 * Прошивка отбрасывает пакеты, пришедшие раньше чем через 50 мс после предыдущего
 * принятого («антидребезг» в parsing()), поэтому между пакетами выдерживается пауза.
 */
class TwinkClient(private val host: String, private val port: Int = GtProtocol.DEFAULT_PORT) {

    class NoReplyException(host: String, port: Int) : IOException("Нет ответа от $host:$port")

    /** Отправляет [packet] и ждёт ответ, который распознаёт [parse]; null, если ответа нет. */
    private fun <T : Any> request(packet: ByteArray, attempts: Int, timeoutMs: Int, parse: (ByteArray, Int) -> T?): T? {
        val addr = InetAddress.getByName(host)
        DatagramSocket().use { s ->
            val buf = ByteArray(64)
            repeat(attempts) {
                send(s, addr, packet)
                val end = System.currentTimeMillis() + timeoutMs
                while (true) {
                    val left = (end - System.currentTimeMillis()).toInt()
                    if (left <= 0) break
                    s.soTimeout = left
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(p)
                    } catch (e: SocketTimeoutException) {
                        break
                    }
                    parse(buf, p.length)?.let { return it }
                }
            }
        }
        return null
    }

    /** Число светодиодов, которое сейчас настроено на ленте. */
    fun queryLedCount(attempts: Int = 3, timeoutMs: Int = 700): Int =
        request(GtProtocol.requestSettings(), attempts, timeoutMs, GtProtocol::parseLedCount)
            ?: throw NoReplyException(host, port)

    /**
     * Кто это: номер чипа и возможности прошивки (см. [GtProtocol.parseIdentity]); null — не ответила.
     * Лента отвечает с задержкой (последний октет IP × 2 мс, до полусекунды), поэтому тайм-аут больше.
     */
    fun queryIdentity(attempts: Int = 2, timeoutMs: Int = 1000): Identity? =
        request(GtProtocol.discover(), attempts, timeoutMs, GtProtocol::parseIdentity)

    /** Все настройки ленты. */
    fun queryConfig(attempts: Int = 3, timeoutMs: Int = 700): DeviceConfig =
        request(GtProtocol.requestSettings(), attempts, timeoutMs, GtProtocol::parseConfig)
            ?: throw NoReplyException(host, port)

    /** Показывает эффект [index] на ленте и возвращает его параметры. */
    fun queryEffect(index: Int, attempts: Int = 3, timeoutMs: Int = 700): EffectParams =
        request(GtProtocol.selectEffect(index), attempts, timeoutMs, GtProtocol::parseEffect)
            ?: throw NoReplyException(host, port)

    /** Состояние расписания; null — прошивка без расписания (или лента не ответила). */
    fun queryScheduleStatus(attempts: Int = 2, timeoutMs: Int = 600): ScheduleStatus? =
        request(GtProtocol.scheduleStatusQuery(), attempts, timeoutMs, GtProtocol::parseScheduleStatus)

    /** Правило расписания по номеру. */
    fun queryRule(index: Int, attempts: Int = 3, timeoutMs: Int = 700): ScheduleRule =
        request(GtProtocol.readRule(index), attempts, timeoutMs) { b, n ->
            GtProtocol.parseRule(b, n)?.takeIf { it.first == index }?.second
        } ?: throw NoReplyException(host, port)

    /** Отправляет одну команду без ожидания ответа. */
    fun send(packet: ByteArray) {
        val addr = InetAddress.getByName(host)
        DatagramSocket().use { s -> send(s, addr, packet) }
    }

    /** Версия протокола быстрого скана в прошивке; null — прошивка старая (или лента не ответила). */
    fun queryScanVersion(attempts: Int = 2, timeoutMs: Int = 600): Int? =
        request(GtProtocol.scanVersionQuery(), attempts, timeoutMs, GtProtocol::parseScanVersion)

    /**
     * Запускает скан на ленте. Пакет отправляется один раз: прошивка занята сканом
     * и повтор запустил бы его заново. Перед отправкой пауза [settleMs]: прошивка отбрасывает
     * пакет, пришедший раньше 50 мс после предыдущего (например, после запроса версии).
     */
    fun startScan(slotMs: Int, bits: Int, bri: Int, settleMs: Long = 80) {
        Thread.sleep(settleMs)
        val addr = InetAddress.getByName(host)
        DatagramSocket().use { s -> send(s, addr, GtProtocol.scanStart(slotMs, bits, bri)) }
    }

    /**
     * Записывает координаты в ленту (то же, что делает штатная калибровка).
     * Если на ленте другое число светодиодов, оно меняется на points.size.
     * При ошибке или отмене коммит не выполняется: координаты в EEPROM остаются прежними,
     * а лента остаётся в режиме калибровки до перезагрузки питания или повторной отправки.
     */
    fun upload(
        points: List<DevPt>,
        intervalMs: Long = 100,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        val n = points.size
        require(n in 1..GtProtocol.MAX_LEDS) { "Число светодиодов должно быть от 1 до ${GtProtocol.MAX_LEDS}" }

        val deviceCount = queryLedCount() // заодно проверяем, что лента отвечает
        // запрос тоже считается принятым пакетом: следующий раньше чем через 50 мс прошивка отбросит
        Thread.sleep(intervalMs)
        val addr = InetAddress.getByName(host)
        DatagramSocket().use { s ->
            fun step(packet: ByteArray) {
                if (isCancelled()) throw CancellationException("Отправка отменена")
                send(s, addr, packet)
                Thread.sleep(intervalMs)
            }

            if (deviceCount != n) step(GtProtocol.setLedCount(n))
            step(GtProtocol.startCalibration())
            for (i in 0..n) {
                val prev = if (i > 0) points[i - 1] else DevPt(0, 0)
                step(GtProtocol.calibrationStep(i, prev.x, prev.y))
                onProgress(i, n)
            }
            step(GtProtocol.finishCalibration())
        }
    }

    private fun send(s: DatagramSocket, addr: InetAddress, b: ByteArray) {
        s.send(DatagramPacket(b, b.size, addr, port))
    }
}

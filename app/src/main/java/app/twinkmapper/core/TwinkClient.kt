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
    private fun <T : Any> request(packet: ByteArray, attempts: Int, timeoutMs: Int, parse: (ByteArray, Int) -> T?): T? =
        exchange(packet, attempts, timeoutMs, fast = true, parse)

    /** [fast] false - для записи в EEPROM: ответ не торопим, чтобы не писать дважды. */
    private fun <T : Any> exchange(
        packet: ByteArray, attempts: Int, timeoutMs: Int, fast: Boolean, parse: (ByteArray, Int) -> T?,
    ): T? {
        val addr = InetAddress.getByName(host)
        DatagramSocket().use { s ->
            val buf = ByteArray(64)
            repeat(attempts) { n ->
                send(s, addr, packet)
                // потерянный пакет повторяем быстро, дальше ждём дольше; одиночная попытка ждёт весь срок
                val wait = if (fast && attempts > 1 && n < 2) minOf(timeoutMs, 250 * (n + 1)) else timeoutMs
                val end = System.currentTimeMillis() + wait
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
     * Лента отвечает с задержкой (последний октет IP × 2 мс, до полусекунды) и всё это время занята,
     * поэтому быстрый повтор здесь вреден: ждём весь тайм-аут.
     */
    fun queryIdentity(attempts: Int = 3, timeoutMs: Int = 1000): Identity? =
        exchange(GtProtocol.discover(), attempts, timeoutMs, fast = false, GtProtocol::parseIdentity)

    /** Версия прошивки (команда 9); null - не ответила: прошивка старая или лента недоступна. */
    fun queryFirmwareVersion(attempts: Int = 3, timeoutMs: Int = 700): Version? =
        request(byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), 9, 0), attempts, timeoutMs) { data, size ->
            if (size < 7 || data[2].toInt() != 9 || data[3].toInt() != 0) null
            else Version(data[4].toInt() and 0xFF, data[5].toInt() and 0xFF, data[6].toInt() and 0xFF)
        }

    /** Диагностика; null - не ответила или прошивка без неё. */
    fun queryDiag(attempts: Int = 3, timeoutMs: Int = 700): DeviceDiag? =
        request(GtProtocol.diagQuery(), attempts, timeoutMs, GtProtocol::parseDiag)

    /** Все настройки ленты. */
    fun queryConfig(attempts: Int = 3, timeoutMs: Int = 700): DeviceConfig =
        request(GtProtocol.requestSettings(), attempts, timeoutMs, GtProtocol::parseConfig)
            ?: throw NoReplyException(host, port)

    /** Показывает эффект [index] на ленте и возвращает его параметры. */
    fun queryEffect(index: Int, attempts: Int = 3, timeoutMs: Int = 700): EffectParams =
        request(GtProtocol.selectEffect(index, GtEffects.TOTAL), attempts, timeoutMs, GtProtocol::parseEffect)
            ?: throw NoReplyException(host, port)

    /**
     * Параметры эффекта [index] без смены эффекта на ленте и без сброса автосмены (4, 10). Прошивка без этой
     * команды молчит, тогда эффект выбирается обычной командой [queryEffect].
     */
    fun queryEffectView(index: Int): EffectParams =
        request(GtProtocol.viewEffect(index, GtEffects.TOTAL), 3, 700, GtProtocol::parseEffect) ?: queryEffect(index)

    /**
     * Команда сброса «своего» значения выбранного эффекта (4, 8 / 4, 9). Она идемпотентна, поэтому повторяется,
     * пока лента не ответит параметрами эффекта; возвращает то, что лента подтвердила.
     */
    fun resetEffect(packet: ByteArray, attempts: Int = 3, timeoutMs: Int = 700): EffectParams =
        request(packet, attempts, timeoutMs, GtProtocol::parseEffect) ?: throw NoReplyException(host, port)

    /** Общие масштаб и скорость эффектов; null — прошивка без них (или лента не ответила). */
    fun queryGlobalParams(attempts: Int = 3, timeoutMs: Int = 600): GlobalEffectParams? =
        request(GtProtocol.globalParamsQuery(), attempts, timeoutMs, GtProtocol::parseGlobalParams)

    /** Возможности генератора эффектов; null - прошивка без генератора (или лента не ответила). */
    fun queryGenCaps(attempts: Int = 3, timeoutMs: Int = 600): GenCaps? =
        request(GtProtocol.genCapsQuery(), attempts, timeoutMs, GtProtocol::parseGenCaps)

    /** Слот генератора по номеру. */
    fun queryGenSlot(slot: Int, attempts: Int = 3, timeoutMs: Int = 700): GenSlotReply =
        request(GtProtocol.genReadSlot(slot), attempts, timeoutMs) { b, n ->
            GtProtocol.parseGenSlot(b, n)?.takeIf { it.slot == slot }
        } ?: throw NoReplyException(host, port)

    /** Записывает слот; true, если лента приняла эффект (контрольная сумма и поля сошлись). Повторная запись безвредна. */
    fun writeGenSlot(slot: Int, e: GenEffect, attempts: Int = 3, timeoutMs: Int = 700): Boolean =
        exchange(GtProtocol.genWriteSlot(slot, e), attempts, timeoutMs, fast = false) { b, n ->
            GtProtocol.parseGenSlotAck(b, n, 2)?.takeIf { it.first == slot }?.second
        } ?: throw NoReplyException(host, port)

    /** Удаляет слот; true, если лента приняла команду. */
    fun deleteGenSlot(slot: Int, attempts: Int = 3, timeoutMs: Int = 700): Boolean =
        exchange(GtProtocol.genDeleteSlot(slot), attempts, timeoutMs, fast = false) { b, n ->
            GtProtocol.parseGenSlotAck(b, n, 3)?.takeIf { it.first == slot }?.second
        } ?: throw NoReplyException(host, port)

    /** Состояние расписания; null — прошивка без расписания (или лента не ответила). */
    fun queryScheduleStatus(attempts: Int = 3, timeoutMs: Int = 600): ScheduleStatus? =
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

    /** true, если последняя [upload] шла быстрым способом (пачками), false — по одному светодиоду. */
    @Volatile var usedFastPath: Boolean = false
        private set

    /** Версия протокола пачек в прошивке: 0 — её нет; null — лента не ответила (очень старая прошивка). */
    fun queryXyVersion(attempts: Int = 2, timeoutMs: Int = 600): Int? =
        request(GtProtocol.scanVersionQuery(), attempts, timeoutMs, GtProtocol::parseXyVersion)

    /**
     * Записывает координаты в ленту. Если на ленте другое число светодиодов, оно меняется на points.size.
     *
     * Новая прошивка принимает координаты пачками и проверяет их контрольной суммой (доли секунды).
     * Старая — по одному пакету на светодиод, как штатная калибровка (с паузой [intervalMs], около 30 секунд
     * на 300 светодиодов); [intervalMs] нужен только для неё.
     * При ошибке или отмене координаты в EEPROM ленты остаются прежними. Быстрый способ ленту больше
     * ни в чём не трогает, а после медленного лента остаётся в режиме калибровки до перезагрузки
     * питания или повторной отправки.
     */
    fun upload(
        points: List<DevPt>,
        intervalMs: Long = 100,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        usedFastPath = false
        val v = queryXyVersion()
        if (v != null && v >= GtProtocol.XY_VERSION && points.size in 1..GtProtocol.XY_MAX) {
            usedFastPath = true
            uploadFast(points, onProgress, isCancelled)
        } else {
            // запрос версии тоже считается принятым пакетом: следующий раньше чем через 50 мс прошивка отбросит
            Thread.sleep(intervalMs)
            uploadLegacy(points, intervalMs, onProgress, isCancelled)
        }
    }

    /** Пачки по [GtProtocol.XY_CHUNK] точек, затем подтверждение с CRC; потерянные пачки досылаются. */
    private fun uploadFast(
        points: List<DevPt>,
        onProgress: (done: Int, total: Int) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val n = points.size
        val chunks = (n + GtProtocol.XY_CHUNK - 1) / GtProtocol.XY_CHUNK
        val all = (1 shl chunks) - 1
        val crc = GtProtocol.xyCrc16(GtProtocol.xyBytes(points))
        val addr = InetAddress.getByName(host)
        var pending = all
        var answered = false
        DatagramSocket().use { s ->
            val buf = ByteArray(64)
            repeat(XY_ROUNDS) {
                for (c in 0 until chunks) {
                    if ((pending and (1 shl c)) == 0) continue
                    if (isCancelled()) throw CancellationException("Отправка отменена")
                    send(s, addr, GtProtocol.xyChunk(c * GtProtocol.XY_CHUNK, points))
                    onProgress(minOf(n, (c + 1) * GtProtocol.XY_CHUNK), n)
                    Thread.sleep(XY_GAP_MS)
                }
                if (isCancelled()) throw CancellationException("Отправка отменена")
                send(s, addr, GtProtocol.xyCommit(n, crc))
                val r = readXyReply(s, buf, XY_REPLY_MS)
                if (r == null) {
                    pending = 0 // ответа нет: возможно, потерялся он сам, поэтому повторяем только подтверждение
                } else {
                    answered = true
                    if (r.status == GtProtocol.XY_OK) return
                    pending = if (r.status == GtProtocol.XY_MISSING) r.mask and all else all
                    if (pending == 0) pending = all
                }
            }
        }
        if (!answered) throw NoReplyException(host, port)
        throw IOException("Лента не приняла координаты целиком: пакеты теряются. Проверьте Wi-Fi и отправьте заново")
    }

    private fun readXyReply(s: DatagramSocket, buf: ByteArray, timeoutMs: Int, sub: Int = 6): XyReply? {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = (end - System.currentTimeMillis()).toInt()
            if (left <= 0) return null
            s.soTimeout = left
            val p = DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
            } catch (e: SocketTimeoutException) {
                return null
            }
            GtProtocol.parseXyCommit(buf, p.length, sub)?.let { return it }
        }
    }

    /** Одна посылка без ответа: приложение повторяет её, пока точка выбрана. */
    fun highlight(led: Int?) {
        DatagramSocket().use { send(it, InetAddress.getByName(host), GtProtocol.highlight(led)) }
    }

    fun query3d(): Pair<Boolean, Int>? = request(GtProtocol.query3d(), 2, 700, GtProtocol::parse3d)

    /** Записывает x, y, z. Потерянные пачки досылаются, до подтверждения лента хранит прежнюю карту. */
    fun upload3d(tree: Tree3D) {
        val caps = queryIdentity()?.caps ?: throw NoReplyException(host, port)
        if (caps and GtProtocol.CAP_3D == 0) throw IOException("Прошивка не поддерживает 3D, обновите её")
        val points = tree.points.map { DevPt(it.x, it.y) }
        val z = ByteArray(points.size) { tree.points[it].z.toByte() }
        val n = points.size
        require(n in 1..GtProtocol.XY_MAX)
        val crc = GtProtocol.xyCrc16(GtProtocol.xyBytes(points) + z)
        val addr = InetAddress.getByName(host)
        var pending = -1
        DatagramSocket().use { s ->
            val buf = ByteArray(64)
            repeat(XY_ROUNDS) {
                for (c in 0 until (n + GtProtocol.XY_CHUNK - 1) / GtProtocol.XY_CHUNK) {
                    if (pending and (1 shl c) == 0) continue
                    send(s, addr, GtProtocol.xyChunk(c * GtProtocol.XY_CHUNK, points))
                    Thread.sleep(XY_GAP_MS)
                    send(s, addr, GtProtocol.zChunk(c * GtProtocol.XY_CHUNK, z))
                    Thread.sleep(XY_GAP_MS)
                }
                send(s, addr, GtProtocol.xyzCommit(n, crc))
                val r = readXyReply(s, buf, XY_REPLY_MS, 8)
                if (r?.status == GtProtocol.XY_OK) return
                pending = when (r?.status) {
                    null -> 0
                    GtProtocol.XY_MISSING -> r.mask
                    else -> -1
                }
            }
        }
        throw IOException("Лента не приняла 3D-карту. Проверьте Wi-Fi и отправьте заново")
    }

    /** Медленный способ для старой прошивки: штатная калибровка, по одному светодиоду за пакет. */
    private fun uploadLegacy(
        points: List<DevPt>,
        intervalMs: Long,
        onProgress: (done: Int, total: Int) -> Unit,
        isCancelled: () -> Boolean,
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

    private companion object {
        /** Сколько раз повторяем пачки и подтверждение, прежде чем сдаться. */
        const val XY_ROUNDS = 6
        /** Подтверждение пишет EEPROM (десятки мс), поэтому ответа ждём дольше обычного. */
        const val XY_REPLY_MS = 1500
        /** Пауза между пачками, чтобы не забить очередь приёма ленты. */
        const val XY_GAP_MS = 15L
    }
}

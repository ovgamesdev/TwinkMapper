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

    /** Число светодиодов, которое сейчас настроено на ленте. */
    fun queryLedCount(attempts: Int = 3, timeoutMs: Int = 700): Int {
        val addr = InetAddress.getByName(host)
        DatagramSocket().use { s ->
            val buf = ByteArray(64)
            repeat(attempts) {
                send(s, addr, GtProtocol.requestSettings())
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
                    GtProtocol.parseLedCount(buf, p.length)?.let { return it }
                }
            }
        }
        throw NoReplyException(host, port)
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

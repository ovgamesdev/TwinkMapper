package app.twinkmapper.core

/**
 * UDP-протокол GyverTwink (порт 8888). Каждый пакет: 'G', 'T', команда, ...
 * Формат разобран по parsing.ino прошивки.
 */
object GtProtocol {
    const val DEFAULT_PORT = 8888

    /**
     * Максимум светодиодов, с которым приложение согласно калибровать.
     * Последний пакет калибровки зажигает светодиод с номером n (leds[n]),
     * а в прошивке LED_MAX = 500, так что при n = 500 был бы выход за массив.
     */
    const val MAX_LEDS = 499

    private fun pkt(vararg b: Int): ByteArray {
        val out = ByteArray(2 + b.size)
        out[0] = 'G'.code.toByte()
        out[1] = 'T'.code.toByte()
        b.forEachIndexed { i, v -> out[2 + i] = v.toByte() }
        return out
    }

    /** Запрос настроек (в ответе — число светодиодов). */
    fun requestSettings() = pkt(1)

    /** Установить число светодиодов (2, 0, hi, lo). */
    fun setLedCount(n: Int) = pkt(2, 0, n / 100, n % 100)

    /** Начало калибровки: лента гаснет, эффекты останавливаются. */
    fun startCalibration() = pkt(3, 0)

    /**
     * Шаг калибровки: зажигает светодиод [curLed] и записывает (prevX, prevY)
     * как координаты светодиода [curLed] - 1 (при curLed > 0).
     */
    fun calibrationStep(curLed: Int, prevX: Int, prevY: Int) =
        pkt(3, 1, curLed / 100, curLed % 100, prevX, prevY)

    /** Конец калибровки: прошивка считает границы и сохраняет координаты в EEPROM. */
    fun finishCalibration() = pkt(3, 2)

    /** Запрос версии протокола быстрого скана; старая прошивка не отвечает. */
    fun scanVersionQuery() = pkt(3, 4)

    /** Запуск быстрого скана: лента сама проигрывает кодовую последовательность (см. scan.ino). */
    fun scanStart(slotMs: Int, bits: Int, bri: Int) = pkt(3, 3, slotMs, bits, bri)

    /** Сколько разрядов кода нужно для [n] светодиодов (минимум 1). */
    fun scanBits(n: Int): Int = if (n <= 2) 1 else 32 - Integer.numberOfLeadingZeros(n - 1)

    /** Слотов в последовательности: вспышка, пауза и пара (паттерн, инверсия) на каждый разряд. */
    fun scanSlots(bits: Int): Int = 2 + 2 * bits

    fun parseScanVersion(reply: ByteArray, len: Int): Int? {
        if (len < 5) return null
        if (reply[0] != 'G'.code.toByte() || reply[1] != 'T'.code.toByte() || reply[2].toInt() != 3 || reply[3].toInt() != 4) return null
        return reply[4].toInt() and 0xFF
    }

    /** Число светодиодов из ответа на [requestSettings]; null, если это не он. */
    fun parseLedCount(reply: ByteArray, len: Int): Int? {
        if (len < 5) return null
        if (reply[0] != 'G'.code.toByte() || reply[1] != 'T'.code.toByte() || reply[2].toInt() != 1) return null
        return (reply[3].toInt() and 0xFF) * 100 + (reply[4].toInt() and 0xFF)
    }
}

package app.twinkmapper.core

/**
 * UDP-протокол GyverTwink (порт 8888). Каждый пакет: 'G', 'T', команда, ...
 * Формат разобран по parsing.ino прошивки.
 */
/** Состояние ленты: уровень Wi-Fi (дБм, в своей точке доступа не измеряется), время работы, причины сбоев. */
data class DeviceDiag(val rssi: Int, val uptimeSec: Long, val resetReason: Int, val wifiDrops: Int, val dropReason: Int)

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

    // ---------- быстрая запись координат пачками (xyproto.h, xyupload.ino) ----------

    /** Версия протокола пачек, с которой работает приложение (XY_VERSION в xyproto.h). */
    const val XY_VERSION = 1

    /** Точек в одной пачке (XY_CHUNK в xyproto.h): от этого числа зависит маска пачек в ответе. */
    const val XY_CHUNK = 48

    /** Сколько координат помещается в буфер прошивки (XY_CAP). */
    const val XY_MAX = 500

    const val XY_OK = 0
    const val XY_MISSING = 1
    const val XY_BADCRC = 2
    const val XY_BAD = 3

    /** Координаты по два байта на светодиод: x, y. */
    fun xyBytes(points: List<DevPt>): ByteArray {
        val out = ByteArray(points.size * 2)
        points.forEachIndexed { i, p -> out[2 * i] = p.x.toByte(); out[2 * i + 1] = p.y.toByte() }
        return out
    }

    /** CRC-16/CCITT-FALSE (полином 0x1021, начало 0xFFFF); для «123456789» это 0x29B1. */
    fun xyCrc16(data: ByteArray): Int {
        var crc = 0xFFFF
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    /** Пачка: точки [first] ... (до [XY_CHUNK] штук) из [points]. */
    fun xyChunk(first: Int, points: List<DevPt>): ByteArray {
        val cnt = minOf(XY_CHUNK, points.size - first)
        require(first >= 0 && cnt >= 1) { "Нет точек для пачки с номера $first" }
        val out = ByteArray(7 + 2 * cnt)
        out[0] = 'G'.code.toByte()
        out[1] = 'T'.code.toByte()
        out[2] = 3
        out[3] = 5
        out[4] = (first shr 8).toByte()
        out[5] = first.toByte()
        out[6] = cnt.toByte()
        for (i in 0 until cnt) {
            out[7 + 2 * i] = points[first + i].x.toByte()
            out[8 + 2 * i] = points[first + i].y.toByte()
        }
        return out
    }

    /** Записать [count] светодиодов; [crc] — [xyCrc16] от [xyBytes]. */
    fun xyCommit(count: Int, crc: Int) = pkt(3, 6, (count shr 8) and 0xFF, count and 0xFF, (crc shr 8) and 0xFF, crc and 0xFF)

    /** Бит возможностей: прошивка принимает x, y, z. */
    const val CAP_3D = 4

    /** Бит возможностей: прошивка умеет подсвечивать один светодиод. */
    const val CAP_HIGHLIGHT = 8

    /** Спросить, залито ли 3D (прошивка с битом возможностей 16; старая молчит). */
    fun query3d() = pkt(3, 10)

    /** Ответ на [query3d]: (залито ли 3D, CRC карты на ленте); null - не тот ответ. */
    fun parse3d(reply: ByteArray, len: Int): Pair<Boolean, Int>? {
        if (!isReply(reply, len, 3, 7) || reply[3].toInt() != 10) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        return (u(4) != 0) to ((u(5) shl 8) or u(6))
    }

    /** Зажечь только светодиод [led]; null - выключить подсветку. */
    fun highlight(led: Int?) = pkt(3, 9, ((led ?: 0) shr 8) and 0xFF, (led ?: 0) and 0xFF, if (led == null) 0 else 1)

    /** Пачка z: те же номера, что и в [xyChunk]. */
    fun zChunk(first: Int, z: ByteArray): ByteArray {
        val cnt = minOf(XY_CHUNK, z.size - first)
        return pkt(3, 7, (first shr 8) and 0xFF, first and 0xFF, cnt) + z.copyOfRange(first, first + cnt)
    }

    fun xyzCommit(count: Int, crc: Int) = pkt(3, 8, (count shr 8) and 0xFF, count and 0xFF, (crc shr 8) and 0xFF, crc and 0xFF)

    /**
     * Версия протокола пачек из ответа на [scanVersionQuery]: 0 — прошивка отвечает, но пачек не знает.
     * null — это не тот ответ.
     */
    fun parseXyVersion(reply: ByteArray, len: Int): Int? {
        if (!isReply(reply, len, 3, 5) || reply[3].toInt() != 4) return null
        return if (len >= 6) reply[5].toInt() and 0xFF else 0
    }

    /** Ответ на [xyCommit]: статус ([XY_OK] ...) и маска пачек, которые нужно прислать заново (бит k — пачка k). */
    fun parseXyCommit(reply: ByteArray, len: Int, sub: Int = 6): XyReply? {
        if (!isReply(reply, len, 3, 7) || reply[3].toInt() != sub) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        return XyReply(status = u(4), mask = (u(5) shl 8) or u(6))
    }

    // ---------- поиск, настройки и эффекты (как в оригинальном приложении на Processing) ----------

    /** Поиск лент: широковещательный запрос, каждая лента отвечает пакетом (0, последний октет IP). */
    fun discover() = pkt(0)

    fun diagQuery() = pkt(9, 1)

    /** Ответ на [diagQuery]; null - не тот ответ. */
    fun parseDiag(reply: ByteArray, len: Int): DeviceDiag? {
        if (!isReply(reply, len, 9, 13) || reply[3].toInt() != 1) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        val uptime = (5..8).fold(0L) { acc, i -> (acc shl 8) or u(i).toLong() }
        return DeviceDiag(reply[4].toInt(), uptime, u(9), (u(10) shl 8) or u(11), u(12))
    }

    fun setPower(on: Boolean) = pkt(2, 1, if (on) 1 else 0)
    fun setBrightness(v: Int) = pkt(2, 2, v.coerceIn(0, 255))
    fun setAutoSwitch(on: Boolean) = pkt(2, 3, if (on) 1 else 0)
    fun setRandomSwitch(on: Boolean) = pkt(2, 4, if (on) 1 else 0)
    fun setSwitchPeriod(minutes: Int) = pkt(2, 5, minutes.coerceIn(1, 10))

    /** Переключить на следующий эффект. */
    fun nextEffect() = pkt(2, 6)
    fun setOffTimerEnabled(on: Boolean) = pkt(2, 7, if (on) 1 else 0)
    fun setOffTimerMinutes(minutes: Int) = pkt(2, 8, minutes.coerceIn(1, 240))

    /**
     * Показать эффект [index] на ленте; в ответ лента присылает его избранное, масштаб и скорость.
     * [count] - сколько номеров знает лента: 22 встроенных, а с генератором ещё слоты (см. [GtEffects.TOTAL]).
     */
    fun selectEffect(index: Int, count: Int = GtEffects.COUNT) = pkt(4, 0, index.coerceIn(0, count - 1))

    /**
     * Только узнать параметры эффекта [index] и сделать его целью команд 4, 1..9 (4, 10): эффект на ленте и таймер
     * автосмены не трогаются. Прошивка без этой команды молчит ([GtProtocol.CAP_SELECT_COMMITS] не заявлен).
     */
    fun viewEffect(index: Int, count: Int = GtEffects.COUNT) = pkt(4, 10, index.coerceIn(0, count - 1))

    /** Параметры выбранного (последним [selectEffect]) эффекта. */
    fun setFavorite(on: Boolean) = pkt(4, 1, if (on) 1 else 0)
    fun setScale(v: Int) = pkt(4, 2, v.coerceIn(0, 255))
    fun setSpeed(v: Int) = pkt(4, 3, v.coerceIn(0, 255))

    /** Масштаб выбранного эффекта снова общий (4, 8). Нужна прошивка с общими параметрами. */
    fun resetOwnScale() = pkt(4, 8)

    /** Скорость выбранного эффекта снова общая (4, 9). */
    fun resetOwnSpeed() = pkt(4, 9)

    /** Запрос общих масштаба и скорости эффектов (6, 0). Старая прошивка не ответит. */
    fun globalParamsQuery() = pkt(6, 0)

    /** Общий масштаб градиентных эффектов (6, 1). */
    fun setGlobalScaleGradient(v: Int) = pkt(6, 1, v.coerceIn(0, 255))

    /** Общий масштаб шумовых эффектов (6, 2). */
    fun setGlobalScaleNoise(v: Int) = pkt(6, 2, v.coerceIn(0, 255))

    /** Общая скорость эффектов (6, 3). */
    fun setGlobalSpeed(v: Int) = pkt(6, 3, v.coerceIn(0, 255))

    /** Убрать «свои» значения у всех эффектов: все идут по общим (6, 4). */
    fun resetAllOwn() = pkt(6, 4)

    // ---------- генератор эффектов (genproto.h, группа команд 7) ----------

    /** Возможности: версия движка, число слотов, занятые слоты; прошивка без генератора не отвечает. */
    fun genCapsQuery() = pkt(7, 0)

    fun genReadSlot(slot: Int) = pkt(7, 1, slot)

    /** Запись слота: номер, эффект ([GenEngine.EFFECT_SIZE] байт) и контрольная сумма crc8 по ним. */
    fun genWriteSlot(slot: Int, e: GenEffect): ByteArray {
        val body = byteArrayOf(slot.toByte()) + e.toBytes()
        return pkt(7, 2, *IntArray(body.size) { body[it].toInt() and 0xFF }, GenEngine.crc8(body))
    }

    fun genDeleteSlot(slot: Int) = pkt(7, 3, slot)

    /** Черновик: лента сразу показывает эффект, в EEPROM он не пишется. */
    fun genDraft(e: GenEffect): ByteArray {
        val body = e.toBytes()
        return pkt(7, 4, *IntArray(body.size) { body[it].toInt() and 0xFF }, GenEngine.crc8(body))
    }

    fun parseGenCaps(reply: ByteArray, len: Int): GenCaps? {
        if (!isReply(reply, len, 7, 7) || reply[3].toInt() != 0) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        // маска занятых слотов: у прошивки на 6 слотов один байт, у прошивки на 16 слотов два (младший первым)
        val mask = u(6) or (if (len >= 8) u(7) shl 8 else 0)
        return GenCaps(version = u(4), slots = u(5), usedMask = mask)
    }

    /** Ответ на [genReadSlot]; [GenSlotReply.effect] пуст, если слот свободен или данные не разобрались. */
    fun parseGenSlot(reply: ByteArray, len: Int): GenSlotReply? {
        if (!isReply(reply, len, 7, 6 + GenEngine.EFFECT_SIZE) || reply[3].toInt() != 1) return null
        val used = reply[5].toInt() != 0
        val e = if (used) GenEffect.fromBytes(reply.copyOfRange(6, 6 + GenEngine.EFFECT_SIZE)) else null
        return GenSlotReply(reply[4].toInt() and 0xFF, used, e)
    }

    /** Ответ на запись ([sub] = 2) или удаление ([sub] = 3) слота: номер слота и принято ли. */
    fun parseGenSlotAck(reply: ByteArray, len: Int, sub: Int): Pair<Int, Boolean>? {
        if (!isReply(reply, len, 7, 6) || reply[3].toInt() != sub) return null
        return (reply[4].toInt() and 0xFF) to (reply[5].toInt() != 0)
    }

    /** Ответ на [genDraft]: принят ли черновик. */
    fun parseGenDraftAck(reply: ByteArray, len: Int): Boolean? {
        if (!isReply(reply, len, 7, 5) || reply[3].toInt() != 4) return null
        return reply[4].toInt() != 0
    }

    // ---------- время и расписание вкл/выкл (parsing.ino, группа команд 5) ----------

    /** Состояние расписания; прошивка без расписания на эту команду не отвечает. */
    fun scheduleStatusQuery() = pkt(5, 0)

    /**
     * Время по UTC (секунды Unix) и часовой пояс телефона. Пояс хранится в ленте шагами по 15 минут.
     * [setClock] = false: обновить только пояс, часы ленты (например, идущие по NTP) не трогать.
     */
    fun setTime(epochSec: Long, tzMinutes: Int, setClock: Boolean) = pkt(
        5, 1,
        (epochSec ushr 24).toInt() and 0xFF, (epochSec ushr 16).toInt() and 0xFF,
        (epochSec ushr 8).toInt() and 0xFF, epochSec.toInt() and 0xFF,
        tzMinutes / 15, if (setClock) 1 else 0,
    )

    fun readRule(index: Int) = pkt(5, 2, index)

    fun writeRule(index: Int, r: ScheduleRule) = pkt(
        5, 3, index, r.days and ScheduleRule.ALL_DAYS,
        r.onMin / 60, r.onMin % 60, r.offMin / 60, r.offMin % 60, if (r.enabled) 1 else 0,
    )

    fun parseScheduleStatus(reply: ByteArray, len: Int): ScheduleStatus? {
        if (!isReply(reply, len, 5, 11) || reply[3].toInt() != 0) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        return ScheduleStatus(
            timeSource = u(4), hour = u(5), minute = u(6), weekday = u(7),
            tzMinutes = reply[8].toInt() * 15, // знаковый байт
            ruleCount = u(9), version = u(10),
        )
    }

    /** Ответ на [readRule]: номер правила и само правило. */
    fun parseRule(reply: ByteArray, len: Int): Pair<Int, ScheduleRule>? {
        if (!isReply(reply, len, 5, 11) || reply[3].toInt() != 2) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        return u(4) to ScheduleRule(
            days = u(5) and ScheduleRule.ALL_DAYS,
            onMin = u(6) * 60 + u(7),
            offMin = u(8) * 60 + u(9),
            enabled = u(10) != 0,
        )
    }

    private fun isReply(b: ByteArray, len: Int, type: Int, minLen: Int): Boolean =
        len >= minLen && b[0] == 'G'.code.toByte() && b[1] == 'T'.code.toByte() && b[2].toInt() == type

    /** Это ответ на [discover]. IP ленты берётся из адреса отправителя датаграммы. */
    fun parseDiscoveryReply(reply: ByteArray, len: Int): Boolean = isReply(reply, len, 0, 4)

    /** Бит возможностей прошивки: первый светодиод (№0) всегда выключен (LED_DISABLE_FIRST). */
    const val CAP_DISABLE_FIRST = 1

    /** Бит возможностей прошивки: выбор эффекта (4, 0) закрепляет его и сбрасывает таймер автосмены, есть команда просмотра 4, 10. */
    const val CAP_SELECT_COMMITS = 2

    /**
     * Ответ на [discover] целиком: кроме последнего октета IP новая прошивка сообщает номер чипа
     * (по нему ленту узнают после смены IP) и возможности ([CAP_DISABLE_FIRST]).
     * Старая прошивка присылает только октет: [Identity.chipId] и [Identity.caps] тогда null.
     */
    fun parseIdentity(reply: ByteArray, len: Int): Identity? {
        if (!parseDiscoveryReply(reply, len)) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        val chip = if (len >= 9) (u(4).toLong() shl 24) or (u(5).toLong() shl 16) or (u(6).toLong() shl 8) or u(7).toLong() else null
        val caps = if (len >= 9) u(8) else null
        return Identity(lastOctet = u(3), chipId = chip, caps = caps)
    }

    /** Полный ответ на [requestSettings] (11 байт данных, parsing.ino, case 1; прошивка без 11-го байта шлёт 10). */
    fun parseConfig(reply: ByteArray, len: Int): DeviceConfig? {
        if (!isReply(reply, len, 1, 12)) return null
        fun u(i: Int) = reply[i].toInt() and 0xFF
        return DeviceConfig(
            ledCount = u(3) * 100 + u(4),
            power = u(5) != 0,
            bright = u(6),
            autoSwitch = u(7) != 0,
            random = u(8) != 0,
            periodMin = u(9),
            offTimer = u(10) != 0,
            offMinutes = u(11),
            currentEffect = if (len >= 13 && u(12) < GtEffects.TOTAL) u(12) else null,
        )
    }

    /** Ответ на [selectEffect] (parsing.ino, case 4). */
    fun parseEffect(reply: ByteArray, len: Int): EffectParams? {
        if (!isReply(reply, len, 4, 6)) return null
        return EffectParams(
            favorite = (reply[3].toInt() and 0xFF) != 0,
            scale = reply[4].toInt() and 0xFF,
            speed = reply[5].toInt() and 0xFF,
            // новая прошивка добавляет байт флагов: бит 0 — свой масштаб, бит 1 — своя скорость
            ownScale = len >= 7 && (reply[6].toInt() and 1) != 0,
            ownSpeed = len >= 7 && (reply[6].toInt() and 2) != 0,
        )
    }

    /**
     * Ответ на [globalParamsQuery]: версия, общий масштаб градиентов и шума, общая скорость. Прошивка с версией 2
     * добавляет 3 байта маски избранных эффектов (бит e, младшие первыми, — эффект e избранный).
     */
    fun parseGlobalParams(reply: ByteArray, len: Int): GlobalEffectParams? {
        if (!isReply(reply, len, 6, 7)) return null
        val favorites = if (len >= 10) {
            (0 until GtEffects.COUNT).filterTo(HashSet()) { e -> (reply[7 + e / 8].toInt() shr (e % 8)) and 1 != 0 }
        } else {
            null
        }
        return GlobalEffectParams(
            version = reply[3].toInt() and 0xFF,
            scaleGradient = reply[4].toInt() and 0xFF,
            scaleNoise = reply[5].toInt() and 0xFF,
            speed = reply[6].toInt() and 0xFF,
            favorites = favorites,
        )
    }

    /** Число светодиодов из ответа на [requestSettings]; null, если это не он. */
    fun parseLedCount(reply: ByteArray, len: Int): Int? {
        if (len < 5) return null
        if (reply[0] != 'G'.code.toByte() || reply[1] != 'T'.code.toByte() || reply[2].toInt() != 1) return null
        return (reply[3].toInt() and 0xFF) * 100 + (reply[4].toInt() and 0xFF)
    }
}

/** Ответ ленты на запись координат пачками. */
data class XyReply(val status: Int, val mask: Int)

/** Настройки ленты (ответ на запрос настроек). */
data class DeviceConfig(
    val ledCount: Int,
    val power: Boolean,
    val bright: Int,
    val autoSwitch: Boolean,
    val random: Boolean,
    /** Период автосмены эффекта, минуты (1–10). */
    val periodMin: Int,
    val offTimer: Boolean,
    /** Через сколько минут выключиться по таймеру (1–240). */
    val offMinutes: Int,
    /** Эффект, который сейчас показывает лента; null — старая прошивка его не сообщает. */
    val currentEffect: Int? = null,
)

/** Кто отвечает на поиск: см. [GtProtocol.parseIdentity]. */
data class Identity(val lastOctet: Int, val chipId: Long?, val caps: Int?) {
    /** true/false — прошивка сообщила, отключён ли первый светодиод; null — старая прошивка, неизвестно. */
    val disableFirst: Boolean? get() = caps?.let { (it and GtProtocol.CAP_DISABLE_FIRST) != 0 }
}

/** Возможности генератора на ленте: [usedMask] - бит s установлен, если слот s занят (до 16 слотов). */
data class GenCaps(val version: Int, val slots: Int, val usedMask: Int)

/** Ответ на чтение слота генератора. */
data class GenSlotReply(val slot: Int, val used: Boolean, val effect: GenEffect?)

/**
 * Параметры одного эффекта: действующие масштаб и скорость. [ownScale] и [ownSpeed]: значение у эффекта своё,
 * иначе оно общее (см. [GlobalEffectParams]). Старая прошивка общих значений не знает, флаги у неё всегда false.
 */
data class EffectParams(
    val favorite: Boolean,
    val scale: Int,
    val speed: Int,
    val ownScale: Boolean = false,
    val ownSpeed: Boolean = false,
) {
    /** Параметры эффекта [index] при общих значениях [g]: без своего значения масштаб и скорость берутся общие. */
    fun withGlobal(g: GlobalEffectParams, index: Int): EffectParams = copy(
        scale = if (ownScale) scale else g.scaleFor(index),
        speed = if (ownSpeed) speed else g.speed,
    )
}

/**
 * Общие масштаб и скорость эффектов ленты. Масштаб у градиентов и у шума считается по-разному,
 * поэтому у каждой группы он свой; скорость одна.
 */
data class GlobalEffectParams(
    val version: Int,
    val scaleGradient: Int,
    val scaleNoise: Int,
    val speed: Int,
    /** Номера избранных эффектов; null — прошивка список не сообщает (версия протокола 1). */
    val favorites: Set<Int>? = null,
) {
    fun scaleFor(effect: Int): Int = if (EffectCatalog.isNoise(effect)) scaleNoise else scaleGradient

    /** Список избранных с отметкой эффекта [index]; без списка от прошивки остаётся прежним (null). */
    fun withFavorite(index: Int, on: Boolean): GlobalEffectParams =
        favorites?.let { copy(favorites = if (on) it + index else it - index) } ?: this

    /** Заводские общие значения (как в struct EffGlob прошивки). */
    fun factory(): GlobalEffectParams = copy(scaleGradient = DEFAULT_SCALE, scaleNoise = DEFAULT_SCALE, speed = DEFAULT_SPEED)

    companion object {
        const val DEFAULT_SCALE = 50
        const val DEFAULT_SPEED = 150
    }
}

/** Эффекты прошивки: ACTIVE_PALETTES (11) градиентов и столько же «шумовых» (перлин) вариантов. */
object GtEffects {
    private val palettes = listOf("Party", "Rainbow", "Stripe", "Sunset", "Pepsi", "Warm", "Cold", "Hot", "Pink", "Cyber", "RedWhite")
    val names: List<String> = palettes.map { "${it}_grad" } + palettes.map { "${it}_noise" }
    /** Встроенных эффектов; дальше идут слоты генератора. */
    val COUNT: Int get() = names.size

    /** Слотов пользовательских эффектов: сколько умеет приложение (GEN_SLOTS в прошивке, у более старой прошивки их 6). */
    const val SLOTS = 16

    /** Все номера эффектов: встроенные 0..21 и слоты генератора 22..27. */
    val TOTAL: Int get() = COUNT + SLOTS

    fun slotIndex(slot: Int): Int = COUNT + slot

    fun label(index: Int): String = "$index. ${names[index.coerceIn(0, names.lastIndex)]}"
}

/** Правило расписания: лента включается в [onMin] и выключается в [offMin] (минуты от полуночи). */
data class ScheduleRule(val days: Int, val onMin: Int, val offMin: Int, val enabled: Boolean) {
    companion object {
        /** Дни недели в битах: бит 0 — понедельник … бит 6 — воскресенье. */
        const val ALL_DAYS = 0x7F
    }
}

/** Часы ленты и параметры расписания. [timeSource]: 0 — времени нет, 1 — NTP, 2 — с телефона. */
data class ScheduleStatus(
    val timeSource: Int,
    val hour: Int,
    val minute: Int,
    /** 0 — понедельник … 6 — воскресенье. */
    val weekday: Int,
    val tzMinutes: Int,
    val ruleCount: Int,
    val version: Int,
)

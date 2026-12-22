package app.twinkmapper.core

/**
 * Генератор эффектов: эффект хранится как короткий набор параметров ([GenEffect]), кадр считается целыми числами.
 * Это порт src/gen.h прошивки: цвета совпадают с лентой бит в бит (проверяет GenEngineTest по эталонным кадрам
 * scripts/gen_golden.txt). Менять формулы можно только вместе с gen.h, иначе предпросмотр разойдётся с лентой.
 */

/** Точка палитры: позиция 0..255 и цвет. */
data class GenPoint(val pos: Int, val r: Int, val g: Int, val b: Int)

/**
 * Эффект-генератор. [type] см. [GenEngine], [p] - три параметра формы, [flags]: биты 0-1 - форма волны
 * (0 пила, 1 треугольник, 2 синус), бит 2 - обратное направление. [name] до 11 байт в UTF-8.
 */
class GenEffect(
    val type: Int,
    val p: IntArray,
    val flags: Int,
    val points: List<GenPoint>,
    val name: String,
    val fav: Boolean = true,
    val scale: Int = 50,
    val speed: Int = 150,
) {
    init {
        require(p.size == 3) { "параметров формы должно быть три" }
    }

    /** Копия с изменёнными полями (для редактора). */
    fun copy(
        type: Int = this.type,
        p: IntArray = this.p,
        flags: Int = this.flags,
        points: List<GenPoint> = this.points,
        name: String = this.name,
        fav: Boolean = this.fav,
        scale: Int = this.scale,
        speed: Int = this.speed,
    ) = GenEffect(type, p.copyOf(), flags, points, name, fav, scale, speed)

    override fun equals(other: Any?): Boolean = other is GenEffect && type == other.type && p.contentEquals(other.p) &&
        flags == other.flags && points == other.points && name == other.name && fav == other.fav &&
        scale == other.scale && speed == other.speed

    override fun hashCode(): Int = listOf(type, p.toList(), flags, points, name, fav, scale, speed).hashCode()

    /** Корректен ли эффект (те же условия, что genValid в прошивке). */
    fun isValid(): Boolean {
        if (type !in 0 until GenEngine.TYPES || points.size !in 2..GenEngine.MAX_PTS) return false
        if (p.any { it !in 0..255 } || flags !in 0..255 || scale !in 0..255 || speed !in 0..255) return false
        if (name.toByteArray(Charsets.UTF_8).size > GenEngine.NAME_LEN - 1) return false
        for (k in points.indices) {
            val pt = points[k]
            if (pt.pos !in 0..255 || pt.r !in 0..255 || pt.g !in 0..255 || pt.b !in 0..255) return false
            if (k > 0 && pt.pos <= points[k - 1].pos) return false
        }
        return true
    }

    /** Байты в формате struct GenEffect прошивки ([GenEngine.EFFECT_SIZE] штук). */
    fun toBytes(): ByteArray {
        check(isValid()) { "некорректный эффект" }
        val out = ByteArray(GenEngine.EFFECT_SIZE)
        out[0] = type.toByte()
        for (k in 0 until 3) out[1 + k] = p[k].toByte()
        out[4] = flags.toByte()
        out[5] = points.size.toByte()
        points.forEachIndexed { k, pt ->
            val o = 6 + k * 4
            out[o] = pt.pos.toByte(); out[o + 1] = pt.r.toByte(); out[o + 2] = pt.g.toByte(); out[o + 3] = pt.b.toByte()
        }
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        nameBytes.copyInto(out, 38)
        out[50] = if (fav) 1 else 0
        out[51] = scale.toByte()
        out[52] = speed.toByte()
        return out
    }

    companion object {
        /** Разбирает байты прошивки; null, если размер не тот или эффект некорректен. */
        fun fromBytes(b: ByteArray): GenEffect? {
            if (b.size != GenEngine.EFFECT_SIZE) return null
            fun u(i: Int) = b[i].toInt() and 0xFF
            val n = u(5)
            if (n !in 2..GenEngine.MAX_PTS) return null
            if (u(49) != 0) return null   // имя должно заканчиваться нулём
            val pts = (0 until n).map { k -> GenPoint(u(6 + k * 4), u(7 + k * 4), u(8 + k * 4), u(9 + k * 4)) }
            var len = 0
            while (len < GenEngine.NAME_LEN - 1 && b[38 + len].toInt() != 0) len++
            val name = String(b, 38, len, Charsets.UTF_8)
            val e = GenEffect(u(0), intArrayOf(u(1), u(2), u(3)), u(4), pts, name, u(50) != 0, u(51), u(52))
            return if (e.isValid()) e else null
        }
    }
}

object GenEngine {
    const val VERSION = 2
    const val MAX_PTS = 8
    const val NAME_LEN = 12
    const val EFFECT_SIZE = 53

    const val LINE = 0     // p0 - угол (0..255 = 0..360 градусов)
    const val RADIAL = 1   // p0, p1 - центр (x, y)
    const val NOISE = 2    // p0 - октавы (0 - одна, иначе две), p1 - контраст в % (0 = 100)
    const val PLASMA = 3   // p0, p1, p2 - частоты по x, по y и от центра
    const val SPARKS = 4   // p0 - плотность, p1 - сдвиг цвета в палитре, p2 - скорость затухания
    const val TYPES = 5

    private val SIN = intArrayOf(
        128, 131, 134, 137, 140, 143, 146, 149, 152, 155, 158, 162, 165, 167, 170, 173,
        176, 179, 182, 185, 188, 190, 193, 196, 198, 201, 203, 206, 208, 211, 213, 215,
        218, 220, 222, 224, 226, 228, 230, 232, 234, 235, 237, 238, 240, 241, 243, 244,
        245, 246, 248, 249, 250, 250, 251, 252, 253, 253, 254, 254, 254, 255, 255, 255,
        255, 255, 255, 255, 254, 254, 254, 253, 253, 252, 251, 250, 250, 249, 248, 246,
        245, 244, 243, 241, 240, 238, 237, 235, 234, 232, 230, 228, 226, 224, 222, 220,
        218, 215, 213, 211, 208, 206, 203, 201, 198, 196, 193, 190, 188, 185, 182, 179,
        176, 173, 170, 167, 165, 162, 158, 155, 152, 149, 146, 143, 140, 137, 134, 131,
        128, 124, 121, 118, 115, 112, 109, 106, 103, 100,  97,  93,  90,  88,  85,  82,
         79,  76,  73,  70,  67,  65,  62,  59,  57,  54,  52,  49,  47,  44,  42,  40,
         37,  35,  33,  31,  29,  27,  25,  23,  21,  20,  18,  17,  15,  14,  12,  11,
         10,   9,   7,   6,   5,   5,   4,   3,   2,   2,   1,   1,   1,   0,   0,   0,
          0,   0,   0,   0,   1,   1,   1,   2,   2,   3,   4,   5,   5,   6,   7,   9,
         10,  11,  12,  14,  15,  17,  18,  20,  21,  23,  25,  27,  29,  31,  33,  35,
         37,  40,  42,  44,  47,  49,  52,  54,  57,  59,  62,  65,  67,  70,  73,  76,
         79,  82,  85,  88,  90,  93,  97, 100, 103, 106, 109, 112, 115, 118, 121, 124
    )

    /** CRC-8 (Dallas/Maxim) как genCrc8 в прошивке; проверочное значение для "123456789" - 0xA1. */
    fun crc8(data: ByteArray, from: Int = 0, len: Int = data.size - from): Int {
        var crc = 0
        for (k in from until from + len) {
            crc = crc xor (data[k].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc shr 1) xor 0x8C else crc shr 1 }
        }
        return crc
    }

    private fun sin8(a: Int) = SIN[a and 0xFF]
    private fun scale8(v: Int, s: Int) = (v * (1 + s)) shr 8
    private fun hash8(v: Int) = (v * -1640531535) ushr 24   // v * 2654435761 по модулю 2^32

    /** Хеш с перемешиванием битов (genMix8). */
    private fun mix8(v: Int): Int {
        var h = v * -1640531535
        h = h xor (h ushr 15)
        return (h * -2048144777) ushr 24 // 2246822519 по модулю 2^32
    }

    /** 16 цветов палитры (RGB в младших 24 битах); слот s стоит в позиции s * 16, как у палитр FastLED (genBuildPal). */
    fun buildPalette(e: GenEffect): IntArray {
        val pts = e.points
        val pal = IntArray(16)
        for (s in 0 until 16) {
            val pos = s * 16
            val rgb: IntArray
            if (pos <= pts[0].pos) {
                rgb = intArrayOf(pts[0].r, pts[0].g, pts[0].b)
            } else if (pos >= pts.last().pos) {
                rgb = intArrayOf(pts.last().r, pts.last().g, pts.last().b)
            } else {
                var k = 0
                while (pts[k + 1].pos <= pos) k++
                val a = pts[k]
                val b = pts[k + 1]
                val t = pos - a.pos
                val d = b.pos - a.pos
                rgb = intArrayOf(a.r + (b.r - a.r) * t / d, a.g + (b.g - a.g) * t / d, a.b + (b.b - a.b) * t / d)
            }
            pal[s] = (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
        }
        return pal
    }

    /** Цвет (RGB) палитры [pal] из [buildPalette] в точке [index] 0..255, для полосы палитры в редакторе. */
    fun colorAt(pal: IntArray, index: Int): Int = palColor(pal, index and 0xFF)

    /** Цвет палитры в точке [index] с линейным смешиванием (genPalColor), RGB без прозрачности. */
    private fun palColor(pal: IntArray, index: Int): Int {
        val hi = (index shr 4) and 15
        val lo = index and 15
        val c1 = pal[hi]
        if (lo == 0) return c1
        val c2 = pal[(hi + 1) and 15]
        val f2 = lo shl 4
        val f1 = 255 - f2
        fun ch(shift: Int) = (scale8((c1 shr shift) and 0xFF, f1) + scale8((c2 shr shift) and 0xFF, f2)) and 0xFF
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun shape(v: Int, shape: Int): Int = when (shape) {
        1 -> if (v < 128) v * 2 else (255 - v) * 2
        2 -> sin8(v)
        else -> v
    }

    private fun dist(dx: Int, dy: Int): Int {
        val ax = if (dx < 0) -dx else dx
        val ay = if (dy < 0) -dy else dy
        return if (ax > ay) ax + ay * 3 / 8 else ay + ax * 3 / 8
    }

    /** Цвет (ARGB) светодиода [i] в точке ([x], [y]); [scale] и [phase] (16 бит) как у встроенных эффектов (genPixel). */
    fun pixel(e: GenEffect, pal: IntArray, scale: Int, phase: Int, i: Int, x: Int, y: Int, z: Int = -1, ang: Int = 0): Int {
        val ph = if (e.flags and 4 != 0) (0 - phase) and 0xFFFF else phase and 0xFFFF
        val sh = e.flags and 3
        val p = e.p
        val idx: Int
        when (e.type) {
            LINE -> if (e.flags and 112 != 0 && !(e.flags and 112 == 32 && z < 0)) {
                val v: Int
                val col: Int
                when (e.flags and 112) {
                    16 -> {
                        val t = (y * (1 + scale / 64) - ph) and 0xFF
                        v = if (t < 64) 255 - kotlin.math.abs(32 - t) * 7 else 0
                        col = y
                    }
                    32 -> {
                        val c = sin8((ph + 64) and 0xFF) - 128
                        val s = sin8(ph and 0xFF) - 128
                        val w = 6 + scale / 8
                        var px = x - 128
                        var pz = z - 128
                        if (dist(px, pz) < 2 * w) { // у самой оси берём только угол, иначе верхушка не гаснет
                            px = (sin8(ang + 64) - 128) * 2 * w / 128
                            pz = (sin8(ang) - 128) * 2 * w / 128
                        }
                        val d = kotlin.math.abs((px * c + pz * s) / 128 + (y - 128) * p[0] / 256)
                        v = if (d < w) 255 - d * 200 / w else 0
                        col = (y + ph) and 0xFF
                    }
                    else -> {
                        val lane = (if (z >= 0) ang else x) shr 4
                        val t = (y + ph + mix8(lane + 1)) and 0xFFFF
                        val u = t and 127 // в столбце до двух хлопьев на высоту ёлки
                        val h = mix8((t shr 7) * 16 + lane + 101)
                        val half = 16 + scale / 8 // половина длины хлопья
                        val lit = u < 2 * half && h < 128 // половина мест пустая: без узора и не слишком густо
                        // разгорается и гаснет плавно, без скачка между витками
                        v = if (lit) 255 - kotlin.math.abs(u - half) * 255 / half else 0
                        col = if (lit) h * 2 else 0 // у хлопья свой цвет из палитры
                    }
                }
                val c = palColor(pal, col)
                fun ch(shift: Int) = scale8((c shr shift) and 0xFF, v)
                return BLACK or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            } else if (z >= 0 && e.flags and 8 != 0) {
                idx = shape((ph + ang * (1 + scale / 64) + y * p[0] / 128) and 0xFF, sh)
            } else {
                val c = sin8(p[0] + 64) - 128
                val s = sin8(p[0]) - 128
                val v = ((x - 128) * c + (y - 128) * s + 32768) shr 7
                idx = shape((ph + v * scale / 100) and 0xFF, sh)
            }
            RADIAL -> {
                var d = dist(x - p[0], y - p[1])
                if (z >= 0) d = dist(d, z - 128)
                idx = shape((ph + d * scale / 50) and 0xFF, sh)
            }
            NOISE -> {
                var n = if (z < 0) FastNoise.inoise8((x * scale / 10) and 0xFFFF, (y * scale / 10) and 0xFFFF, ph)
                else FastNoise.inoise8((x * scale / 10) and 0xFFFF, (y * scale / 10 - ph) and 0xFFFF, (z * scale / 10) and 0xFFFF)
                if (p[0] != 0) {
                    val n2 = if (z < 0) FastNoise.inoise8(
                        (x * scale / 5 + 1000) and 0xFFFF, (y * scale / 5 + 1000) and 0xFFFF, (ph * 2) and 0xFFFF,
                    ) else FastNoise.inoise8(
                        (x * scale / 5 + 1000) and 0xFFFF, (y * scale / 5 + 1000 - ph * 2) and 0xFFFF, (z * scale / 5) and 0xFFFF,
                    )
                    n = (2 * n + n2) / 3
                }
                val ct = if (p[1] != 0) p[1] else 100
                n = 128 + (n - 128) * ct / 100
                idx = n.coerceIn(0, 255)
            }
            PLASMA -> {
                val ax = x * p[0] * scale / 800
                val ay = y * p[1] * scale / 800
                var rd = dist(x - 128, y - 128)
                if (z >= 0) rd = dist(rd, z - 128)
                val ad = rd * p[2] * scale / 800
                val s1 = sin8((ax + ph) and 0xFF)
                val s2 = sin8((ay + ph + (ph shr 1)) and 0xFF)
                val s3 = sin8((ad - ph) and 0xFF)
                idx = (s1 + s2 + s3) / 3
            }
            SPARKS -> {
                val k = ((ph shr 3) + hash8(i * 3 + 1) * 7) and 0xFFFF
                val epoch = k shr 5
                val age = k and 31
                if (hash8(i * 131 + epoch * 977) >= p[0]) return BLACK
                val col = (p[1] + hash8(i * 7 + epoch * 53 + 11) * scale / 255) and 0xFF
                val v = maxOf(0, 255 - age * (8 + p[2] / 16))
                val c = palColor(pal, col)
                fun ch(shift: Int) = scale8((c shr shift) and 0xFF, v)
                return BLACK or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
            else -> return BLACK
        }
        return BLACK or palColor(pal, idx)
    }

    private const val BLACK = 0xFF000000.toInt()
}

/**
 * Предпросмотр эффекта-генератора: ещё одна реализация [EffectRenderer], поэтому подходит для карточки,
 * миниатюр и редактора. [scale] берётся от вызывающего (масштаб эффекта), раскладка - координаты 0..255.
 */
class GenRenderer(private val effect: GenEffect) : EffectRenderer {
    private val pal = GenEngine.buildPalette(effect)

    override fun render(layout: PreviewLayout, scale: Int, phase: Int, out: IntArray) {
        for (k in 0 until layout.size) {
            out[k] = GenEngine.pixel(effect, pal, scale.coerceIn(0, 255), phase and 0xFFFF, k, layout.x[k], layout.y[k], layout.z?.get(k) ?: -1, layout.ang.getOrElse(k) { 0 })
        }
    }
}

/** Примеры эффектов для предпросмотра, пока генератор не подключён к ленте. */
object GenExamples {
    private val rainbow = listOf(
        GenPoint(0, 255, 0, 0), GenPoint(36, 255, 160, 0), GenPoint(72, 255, 255, 0), GenPoint(110, 0, 255, 0),
        GenPoint(146, 0, 255, 255), GenPoint(182, 0, 0, 255), GenPoint(220, 200, 0, 255), GenPoint(255, 255, 0, 80),
    )
    private val fire = listOf(GenPoint(0, 0, 0, 0), GenPoint(90, 200, 20, 0), GenPoint(170, 255, 160, 0), GenPoint(255, 255, 255, 200))
    private val ocean = listOf(GenPoint(0, 0, 20, 80), GenPoint(120, 0, 160, 200), GenPoint(200, 120, 255, 220), GenPoint(255, 0, 40, 120))
    private val spark = listOf(GenPoint(0, 255, 255, 255), GenPoint(128, 255, 80, 0), GenPoint(255, 120, 0, 255))

    val all: List<GenEffect> = listOf(
        GenEffect(GenEngine.LINE, intArrayOf(40, 0, 0), 0, rainbow, "Rainbow"),
        GenEffect(GenEngine.RADIAL, intArrayOf(128, 128, 0), 2, fire, "Radar", scale = 60),
        GenEffect(GenEngine.PLASMA, intArrayOf(60, 25, 130), 0, rainbow, "Plasma", scale = 40),
        GenEffect(GenEngine.NOISE, intArrayOf(1, 180, 0), 0, ocean, "Aurora", scale = 80),
        GenEffect(GenEngine.SPARKS, intArrayOf(120, 0, 60), 0, spark, "Sparks", speed = 190),
    )
}

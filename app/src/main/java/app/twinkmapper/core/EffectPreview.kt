package app.twinkmapper.core

/**
 * Предпросмотр эффектов: те же вычисления, что в effects.ino прошивки (палитры FastLED и шум inoise8),
 * только без ленты. Координаты и палитры совпадают с прошивкой, раскладка точек у предпросмотра своя.
 */

/**
 * Точки предпросмотра: координаты 0..255, как xy[i] в прошивке, и размеры [w], [h] (mm.w, mm.h).
 * Сюда же позже можно подставить настоящую раскладку ленты после калибровки.
 */
class PreviewLayout(
    val x: IntArray, val y: IntArray, val w: Int = 255, val h: Int = 255,
    /** 3D-карта: глубина; null - плоская. При 3D [y] растёт вверх. */
    val z: IntArray? = null,
) {
    /** Угол вокруг ствола 0..255, как z3ang в прошивке. */
    val ang: IntArray = IntArray(if (z == null) 0 else x.size) {
        (kotlin.math.atan2(z!![it] - 127.5f, x[it] - 127.5f) * 40.7437f + 256).toInt() and 0xFF
    }

    init {
        require(x.size == y.size) { "x и y разной длины" }
    }

    val size: Int get() = x.size

    companion object {
        /** Сетка [cols] x [rows], обход змейкой, как гирлянда на плоскости. */
        fun grid(cols: Int, rows: Int): PreviewLayout {
            val xs = IntArray(cols * rows)
            val ys = IntArray(cols * rows)
            for (r in 0 until rows) for (c in 0 until cols) {
                val col = if (r % 2 == 0) c else cols - 1 - c
                val i = r * cols + c
                xs[i] = col * 255 / maxOf(1, cols - 1)
                ys[i] = r * 255 / maxOf(1, rows - 1)
            }
            return PreviewLayout(xs, ys)
        }
    }
}

/**
 * Источник картинки для предпросмотра. Встроенные эффекты прошивки реализует [EffectCatalog];
 * генератор эффектов в будущем даёт свою реализацию и подключается там же.
 */
fun interface EffectRenderer {
    /**
     * Заполняет [out] цветами (ARGB) для каждой точки [layout].
     * [scale] — масштаб эффекта (0..255), [phase] — счётчик времени (countP в прошивке, 16 бит).
     */
    fun render(layout: PreviewLayout, scale: Int, phase: Int, out: IntArray)
}

object EffectCatalog {
    /** Период кадров эффекта в прошивке, мс (Timer effTmr(30)). */
    const val FRAME_MS = 30

    /** Шумовой ли это эффект (вторая половина списка). */
    fun isNoise(index: Int): Boolean = index.coerceIn(0, GtEffects.COUNT - 1) >= PALETTES

    /**
     * Рендерер встроенного эффекта прошивки с номером [index].
     * [contrast] (в процентах, 100 = как на ленте) растягивает шум вокруг середины палитры: настоящий шум
     * держится в узком диапазоне, и в мелких миниатюрах эффект выглядит почти однотонным. На градиенты не влияет.
     */
    fun renderer(index: Int, contrast: Int = 100): EffectRenderer {
        val i = index.coerceIn(0, GtEffects.COUNT - 1)
        val pal = i % PALETTES
        return if (i < PALETTES) {
            EffectRenderer { l, scale, phase, out ->
                for (k in 0 until l.size) {
                    // диагональный градиент: idx = countP + ((w * x / h) + y) * scale / 100
                    val idx = (if (l.z != null) phase + l.ang[k] + l.y[k] * scale / 100
                        else phase + ((l.w * l.x[k] / maxOf(1, l.h)) + l.y[k]) * scale / 100) and 0xFF
                    out[k] = EffectPalettes.color(pal, idx)
                }
            }
        } else {
            EffectRenderer { l, scale, phase, out ->
                for (k in 0 until l.size) {
                    val z = l.z
                    val n = if (z == null) FastNoise.inoise8((l.x[k] * scale / 10) and 0xFFFF, (l.y[k] * scale / 10) and 0xFFFF, phase and 0xFFFF)
                    else FastNoise.inoise8((l.x[k] * scale / 10) and 0xFFFF, (l.y[k] * scale / 10 - phase) and 0xFFFF, (z[k] * scale / 10) and 0xFFFF)
                    val idx = if (contrast == 100) n else (128 + (n - 128) * contrast / 100).coerceIn(0, 255)
                    out[k] = EffectPalettes.color(pal, idx)
                }
            }
        }
    }

    /** На сколько меняется счётчик за кадр: countP += (speed - 128) / 10 (деление с отсечением к нулю, как в C). */
    fun phaseStep(speed: Int): Int = (speed.coerceIn(0, 255) - 128) / 10

    fun advance(phase: Int, speed: Int, frames: Int = 1): Int = (phase + phaseStep(speed) * frames) and 0xFFFF

    private const val PALETTES = 11
}

/** Палитры эффектов (paletteArr в palettes.h) в виде 16 цветов, как их хранит FastLED. */
object EffectPalettes {
    private val party = intArrayOf(
        0x5500AB, 0x84007C, 0xB5004B, 0xE5001B, 0xE81700, 0xB84700, 0xAB7700, 0xABAB00,
        0xAB5500, 0xDD2200, 0xF2000E, 0xC2003E, 0x8F0071, 0x5F00A1, 0x2F00D0, 0x0007F9,
    )
    private val rainbow = intArrayOf(
        0xFF0000, 0xD52A00, 0xAB5500, 0xAB7F00, 0xABAB00, 0x56D500, 0x00FF00, 0x00D52A,
        0x00AB55, 0x0056AA, 0x0000FF, 0x2A00D5, 0x5500AB, 0x7F0081, 0xAB0055, 0xD5002B,
    )
    private val stripe = intArrayOf(
        0xFF0000, 0x000000, 0xAB5500, 0x000000, 0xABAB00, 0x000000, 0x00FF00, 0x000000,
        0x00AB55, 0x000000, 0x0000FF, 0x000000, 0x5500AB, 0x000000, 0xAB0055, 0x000000,
    )

    /** Sunset_Real_gp: 7 точек (индекс, R, G, B) */
    private val SUNSET_REAL_GP = intArrayOf(
        0, 120, 0, 0, 22, 179, 22, 0, 51, 255, 104, 0,
        85, 167, 22, 18, 135, 100, 0, 103, 198, 16, 0, 130,
        255, 0, 0, 160,
    )

    /** dkbluered_gp: 31 точек (индекс, R, G, B) */
    private val DKBLUERED_GP = intArrayOf(
        0, 1, 0, 4, 8, 1, 0, 13, 17, 1, 0, 29,
        25, 1, 0, 52, 33, 1, 0, 83, 42, 1, 0, 123,
        51, 1, 0, 174, 59, 1, 0, 235, 68, 1, 2, 255,
        76, 4, 17, 255, 84, 16, 45, 255, 93, 37, 82, 255,
        102, 69, 127, 255, 110, 120, 168, 255, 119, 182, 217, 255,
        127, 255, 255, 255, 135, 255, 217, 184, 144, 255, 168, 123,
        153, 255, 127, 73, 161, 255, 82, 40, 170, 255, 45, 18,
        178, 255, 17, 5, 186, 255, 2, 1, 195, 234, 0, 1,
        204, 171, 0, 1, 212, 120, 0, 1, 221, 79, 0, 1,
        229, 48, 0, 1, 237, 26, 0, 1, 246, 12, 0, 1,
        255, 4, 0, 1,
    )

    /** warmGrad_gp: 9 точек (индекс, R, G, B) */
    private val WARMGRAD_GP = intArrayOf(
        0, 252, 252, 172, 25, 239, 255, 61, 53, 247, 45, 17,
        76, 197, 82, 19, 96, 239, 255, 61, 124, 83, 4, 1,
        153, 247, 45, 17, 214, 23, 15, 17, 255, 1, 1, 1,
    )

    /** coldGrad_gp: 8 точек (индекс, R, G, B) */
    private val COLDGRAD_GP = intArrayOf(
        0, 66, 186, 192, 43, 1, 22, 71, 79, 2, 104, 142,
        117, 66, 186, 192, 147, 2, 104, 142, 186, 1, 22, 71,
        224, 2, 104, 142, 255, 4, 27, 28,
    )

    /** hotGrad_gp: 7 точек (индекс, R, G, B) */
    private val HOTGRAD_GP = intArrayOf(
        0, 157, 21, 2, 35, 229, 244, 16, 73, 255, 44, 7,
        107, 142, 7, 1, 153, 229, 244, 16, 206, 142, 7, 1,
        255, 135, 36, 0,
    )

    /** pinkGrad_gp: 12 точек (индекс, R, G, B) */
    private val PINKGRAD_GP = intArrayOf(
        0, 249, 32, 145, 28, 208, 1, 7, 43, 249, 1, 19,
        56, 126, 152, 10, 73, 234, 23, 84, 89, 224, 45, 119,
        107, 232, 127, 158, 127, 244, 13, 89, 150, 188, 6, 52,
        175, 177, 70, 14, 221, 194, 1, 8, 255, 112, 0, 1,
    )

    /** cyperpunk_gp: 6 точек (индекс, R, G, B) */
    private val CYPERPUNK_GP = intArrayOf(
        0, 3, 6, 72, 38, 12, 50, 188, 109, 217, 35, 1,
        135, 242, 175, 12, 178, 161, 32, 87, 255, 24, 6, 108,
    )

    /** redwhite_gp: 11 точек (индекс, R, G, B) */
    private val REDWHITE_GP = intArrayOf(
        0, 255, 0, 0, 25, 255, 255, 255, 51, 255, 0, 0,
        76, 255, 255, 255, 102, 255, 0, 0, 127, 255, 255, 255,
        153, 255, 0, 0, 178, 255, 255, 255, 204, 255, 0, 0,
        229, 255, 255, 255, 255, 255, 0, 0,
    )

    /** Порядок как в paletteArr прошивки и в GtEffects (Party, Rainbow, Stripe, Sunset, Pepsi, Warm, Cold, Hot, Pink, Cyber, RedWhite). */
    private val palettes: List<IntArray> = listOf(
        party, rainbow, stripe,
        gradient16(SUNSET_REAL_GP), gradient16(DKBLUERED_GP), gradient16(WARMGRAD_GP), gradient16(COLDGRAD_GP),
        gradient16(HOTGRAD_GP), gradient16(PINKGRAD_GP), gradient16(CYPERPUNK_GP), gradient16(REDWHITE_GP),
    )

    /** Цвет палитры [palette] в точке [index] (0..255), ARGB; линейное смешивание, яркость 255 (LINEARBLEND). */
    fun color(palette: Int, index: Int): Int {
        val pal = palettes[palette.coerceIn(0, palettes.lastIndex)]
        val i = index and 0xFF
        val hi4 = i shr 4
        val lo4 = i and 0x0F
        val c1 = pal[hi4]
        if (lo4 == 0) return 0xFF000000.toInt() or c1
        val c2 = pal[(hi4 + 1) and 15]
        val f2 = lo4 shl 4
        val f1 = 255 - f2
        fun ch(shift: Int) = (scale8((c1 shr shift) and 0xFF, f1) + scale8((c2 shr shift) and 0xFF, f2)) and 0xFF
        return 0xFF000000.toInt() or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun scale8(v: Int, scale: Int): Int = (v * (1 + scale)) shr 8

    /** Градиентная палитра FastLED (точки: индекс, R, G, B) в 16 цветов, как CRGBPalette16::loadDynamicGradientPalette. */
    private fun gradient16(g: IntArray): IntArray {
        val entries = IntArray(16)
        val count = g.size / 4
        fun rgb(k: Int) = (g[k * 4 + 1] shl 16) or (g[k * 4 + 2] shl 8) or g[k * 4 + 3]
        var lastSlot = -1
        var startIdx = 0
        var startColor = rgb(0)
        var k = 0
        while (startIdx < 255) {
            k++
            val endIdx = g[k * 4]
            val endColor = rgb(k)
            var s = startIdx / 16
            var e = endIdx / 16
            if (count < 16) {
                if (s <= lastSlot && lastSlot < 15) {
                    s = lastSlot + 1
                    if (e < s) e = s
                }
                lastSlot = e
            }
            fillGradient(entries, s, startColor, e, endColor)
            startIdx = endIdx
            startColor = endColor
        }
        return entries
    }

    /** fill_gradient_RGB из FastLED (целочисленная арифметика 8.8, как в оригинале). */
    private fun fillGradient(out: IntArray, startPos: Int, c1: Int, endPos: Int, c2: Int) {
        var sp = startPos; var ep = endPos; var a = c1; var b = c2
        if (ep < sp) { val t = ep; ep = sp; sp = t; val tc = b; b = a; a = tc }
        val div = if (ep - sp != 0) ep - sp else 1
        fun comp(shift: Int): IntArray {
            val s = (a shr shift) and 0xFF
            val e = (b shr shift) and 0xFF
            val delta = (((e - s) shl 7) / div * 2).toShort().toInt()
            val res = IntArray(ep - sp + 1)
            var acc = s shl 8
            for (i in res.indices) {
                res[i] = acc shr 8
                acc = (acc + delta) and 0xFFFF
            }
            return res
        }
        val r = comp(16); val g = comp(8); val bl = comp(0)
        for (i in sp..ep) out[i] = (r[i - sp] shl 16) or (g[i - sp] shl 8) or bl[i - sp]
    }
}

/** inoise8 из FastLED (noise.cpp, 3D), с теми же 8-битными округлениями, что и на ленте. */
object FastNoise {
    private val P = intArrayOf(
        151, 160, 137, 91, 90, 15, 131, 13, 201, 95, 96, 53, 194, 233, 7, 225,
        140, 36, 103, 30, 69, 142, 8, 99, 37, 240, 21, 10, 23, 190, 6, 148,
        247, 120, 234, 75, 0, 26, 197, 62, 94, 252, 219, 203, 117, 35, 11, 32,
        57, 177, 33, 88, 237, 149, 56, 87, 174, 20, 125, 136, 171, 168, 68, 175,
        74, 165, 71, 134, 139, 48, 27, 166, 77, 146, 158, 231, 83, 111, 229, 122,
        60, 211, 133, 230, 220, 105, 92, 41, 55, 46, 245, 40, 244, 102, 143, 54,
        65, 25, 63, 161, 1, 216, 80, 73, 209, 76, 132, 187, 208, 89, 18, 169,
        200, 196, 135, 130, 116, 188, 159, 86, 164, 100, 109, 198, 173, 186, 3, 64,
        52, 217, 226, 250, 124, 123, 5, 202, 38, 147, 118, 126, 255, 82, 85, 212,
        207, 206, 59, 227, 47, 16, 58, 17, 182, 189, 28, 42, 223, 183, 170, 213,
        119, 248, 152, 2, 44, 154, 163, 70, 221, 153, 101, 155, 167, 43, 172, 9,
        129, 22, 39, 253, 19, 98, 108, 110, 79, 113, 224, 232, 178, 185, 112, 104,
        218, 246, 97, 228, 251, 34, 242, 193, 238, 210, 144, 12, 191, 179, 162, 241,
        81, 51, 145, 235, 249, 14, 239, 107, 49, 192, 214, 31, 181, 199, 106, 157,
        184, 84, 204, 176, 115, 121, 50, 45, 127, 4, 150, 254, 138, 236, 205, 93,
        222, 114, 67, 29, 24, 72, 243, 141, 128, 195, 78, 66, 215, 61, 156, 180,
        151,
    )

    private fun p(i: Int) = P[i]
    private fun i8(v: Int) = v.toByte().toInt()
    private fun scale8(v: Int, s: Int) = (v * (1 + s)) shr 8

    private fun ease8(i: Int): Int {
        var j = i
        if (j and 0x80 != 0) j = 255 - j
        val jj = scale8(j, j)
        var jj2 = (jj shl 1) and 0xFF
        if (i and 0x80 != 0) jj2 = 255 - jj2
        return jj2
    }

    private fun avg7(i: Int, j: Int) = i8(((i + j) shr 1) + (i and 1))

    private fun grad8(hash: Int, x: Int, y: Int, z: Int): Int {
        val h = hash and 0xF
        var u = if (h and 8 != 0) y else x
        var v = if (h < 4) y else if (h == 12 || h == 14) x else z
        if (h and 1 != 0) u = i8(-u)
        if (h and 2 != 0) v = i8(-v)
        return avg7(u, v)
    }

    private fun lerp7by8(a: Int, b: Int, frac: Int): Int =
        if (b > a) i8(a + scale8((b - a) and 0xFF, frac)) else i8(a - scale8((a - b) and 0xFF, frac))

    private fun raw(x: Int, y: Int, z: Int): Int {
        val xi = (x shr 8) and 0xFF
        val yi = (y shr 8) and 0xFF
        val zi = (z shr 8) and 0xFF
        val a = (p(xi) + yi) and 0xFF
        val aa = (p(a) + zi) and 0xFF
        val ab = (p(a + 1) + zi) and 0xFF
        val b = (p(xi + 1) + yi) and 0xFF
        val ba = (p(b) + zi) and 0xFF
        val bb = (p(b + 1) + zi) and 0xFF

        val u = ease8(x and 0xFF)
        val v = ease8(y and 0xFF)
        val w = ease8(z and 0xFF)
        val xx = ((x and 0xFF) shr 1) and 0x7F
        val yy = ((y and 0xFF) shr 1) and 0x7F
        val zz = ((z and 0xFF) shr 1) and 0x7F
        val n = 0x80

        val x1 = lerp7by8(grad8(p(aa), xx, yy, zz), grad8(p(ba), xx - n, yy, zz), u)
        val x2 = lerp7by8(grad8(p(ab), xx, yy - n, zz), grad8(p(bb), xx - n, yy - n, zz), u)
        val x3 = lerp7by8(grad8(p(aa + 1), xx, yy, zz - n), grad8(p(ba + 1), xx - n, yy, zz - n), u)
        val x4 = lerp7by8(grad8(p(ab + 1), xx, yy - n, zz - n), grad8(p(bb + 1), xx - n, yy - n, zz - n), u)
        val y1 = lerp7by8(x1, x2, v)
        val y2 = lerp7by8(x3, x4, v)
        return lerp7by8(y1, y2, w)
    }

    /** Шум 0..255; аргументы 16-битные. */
    fun inoise8(x: Int, y: Int, z: Int): Int {
        val n = i8(raw(x and 0xFFFF, y and 0xFFFF, z and 0xFFFF) + 64) and 0xFF
        return minOf(255, n + n)
    }
}

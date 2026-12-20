package app.twinkmapper.core

import kotlin.math.pow

/** Поворот кадров и подготовка картинки для экрана. Поворот — по часовой стрелке, как ImageInfo.rotationDegrees в CameraX. */
object ImageOps {

    private fun norm(deg: Int) = ((deg % 360) + 360) % 360

    fun rotatedSize(w: Int, h: Int, deg: Int): Pair<Int, Int> = if (norm(deg) % 180 == 0) w to h else h to w

    /** Точка в непрерывных координатах (центр пикселя — x + 0.5) после поворота кадра w×h. */
    fun rotatePoint(x: Float, y: Float, w: Int, h: Int, deg: Int): Pt = when (norm(deg)) {
        90 -> Pt(h - y, x)
        180 -> Pt(w - x, h - y)
        270 -> Pt(y, w - x)
        else -> Pt(x, y)
    }

    fun rotateGray(src: ByteArray, w: Int, h: Int, deg: Int): ByteArray {
        val d = norm(deg)
        if (d == 0) return src
        val dst = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val v = src[y * w + x]
            when (d) {
                90 -> dst[x * h + (h - 1 - y)] = v
                180 -> dst[(h - 1 - y) * w + (w - 1 - x)] = v
                else -> dst[(w - 1 - x) * h + y] = v
            }
        }
        return dst
    }

    /** Яркий серый кадр для редактора: растяжка уровней по процентилям и гамма, чтобы тёмная сцена читалась. */
    fun toDisplay(gray: ByteArray): IntArray {
        val hist = IntArray(256)
        for (b in gray) hist[b.toInt() and 0xFF]++
        fun pct(q: Double): Int {
            var acc = 0L
            val target = (gray.size * q).toLong()
            for (v in 0..255) {
                acc += hist[v]
                if (acc >= target) return v
            }
            return 255
        }
        val lo = pct(0.01)
        val hi = maxOf(pct(0.997), lo + 8)
        val lut = IntArray(256) { v ->
            val t = ((v - lo).toDouble() / (hi - lo)).coerceIn(0.0, 1.0).pow(0.6)
            val g = (t * 255).toInt()
            (0xFF shl 24) or (g shl 16) or (g shl 8) or g
        }
        return IntArray(gray.size) { lut[gray[it].toInt() and 0xFF] }
    }
}

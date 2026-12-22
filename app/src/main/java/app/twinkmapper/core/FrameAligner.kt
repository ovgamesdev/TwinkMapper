package app.twinkmapper.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Компенсация дрожи рук по самой картинке. Все огоньки любого кадра скана есть и на кадре вспышки,
 * поэтому кадр с наибольшим числом огней берётся за опорный, а для остальных подбираются сдвиг (с долями пикселя) и поворот,
 * при которых их яркие точки ложатся на яркие точки опорного. Кадры идут по порядку от опорного в обе
 * стороны, и каждый ищется рядом с соседним: так не перепутать соседние светодиоды.
 */
object FrameAligner {

    /** Точка кадра (x, y) соответствует точке опорного: поворот на [deg] вокруг центра и сдвиг ([dx], [dy]). */
    class Move(val dx: Float, val dy: Float, val deg: Float) {
        val still get() = abs(dx) < 0.25f && abs(dy) < 0.25f && abs(deg) < 0.01f
    }

    class Result(val frames: List<ByteArray>, /** Наибольший найденный сдвиг центра кадра, пиксели. */ val shakePx: Float)

    private const val MAX_POINTS = 500
    private const val MIN_POINTS = 6
    private const val SHIFT = 8
    private const val MAX_SHIFT = 16
    private const val FINE = 2
    private const val DEG_STEP = 0.25f
    private const val DEG_STEPS = 3

    private class Points(val x: FloatArray, val y: FloatArray, val mean: Float) {
        val size get() = x.size
    }

    fun align(frames: List<ByteArray>, w: Int, h: Int): Result {
        if (frames.size < 2) return Result(frames, 0f)
        val medians = IntArray(frames.size)
        var ref = 0
        var refLight = -1L
        for ((k, f) in frames.withIndex()) {
            val hist = histogram(f)
            var acc = 0
            var med = 0
            while (med < 255 && acc + hist[med] < f.size / 2) acc += hist[med++]
            medians[k] = med
            var light = 0L
            for (v in med + 40..255) light += hist[v].toLong() * (v - med)
            if (light > refLight) {
                refLight = light
                ref = k
            }
        }
        val target = blur(frames[ref], w, h)

        val moves = arrayOfNulls<Move>(frames.size)
        moves[ref] = Move(0f, 0f, 0f)
        for (dir in intArrayOf(1, -1)) {
            var last = Move(0f, 0f, 0f)
            var gap = 0
            var k = ref + dir
            while (k in frames.indices) {
                val pts = points(frames[k], w, h, medians[k])
                val m = if (pts.size >= MIN_POINTS) search(pts, target, w, h, last, min(MAX_SHIFT, SHIFT + 2 * gap)) else null
                if (m != null) {
                    moves[k] = m
                    last = m
                    gap = 0
                } else gap++
                k += dir
            }
        }
        fill(moves)

        val xs = moves.map { it!!.dx }.sorted()
        val ys = moves.map { it!!.dy }.sorted()
        val mx = xs[xs.size / 2]
        val my = ys[ys.size / 2]
        var shake = 0f
        for (m in moves) shake = max(shake, hypot(m!!.dx - mx, m.dy - my))
        return Result(frames.mapIndexed { k, f -> if (moves[k]!!.still) f else warp(f, w, h, moves[k]!!) }, shake)
    }

    private fun histogram(f: ByteArray): IntArray {
        val hist = IntArray(256)
        for (b in f) hist[b.toInt() and 0xFF]++
        return hist
    }

    /** Размытие 3×3: у поиска сдвига появляется «склон» к верному положению. */
    private fun blur(f: ByteArray, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (dy in -1..1) for (dx in -1..1) {
                s += f[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)].toInt() and 0xFF
            }
            // половина веса у самого пикселя, чтобы вершина оставалась острой
            out[y * w + x] = (s + 9 * (f[y * w + x].toInt() and 0xFF)) / 18
        }
        return out
    }

    /** Самые яркие пиксели кадра (не больше [MAX_POINTS], с равным шагом по списку). */
    private fun points(f: ByteArray, w: Int, h: Int, median: Int): Points {
        val hist = histogram(f)
        var thr = min(255, median + 40)
        var cnt = 0
        for (v in thr..255) cnt += hist[v]
        while (cnt > MAX_POINTS * 3 && thr < 255) cnt -= hist[thr++]
        val step = max(1, (cnt + MAX_POINTS - 1) / MAX_POINTS)
        val xs = FloatArray(cnt / step + 1)
        val ys = FloatArray(cnt / step + 1)
        var seen = 0
        var k = 0
        var sum = 0L
        for (i in 0 until w * h) {
            val v = f[i].toInt() and 0xFF
            if (v >= thr && seen++ % step == 0 && k < xs.size) {
                xs[k] = (i % w - w / 2).toFloat()
                ys[k] = (i / w - h / 2).toFloat()
                sum += v
                k++
            }
        }
        return Points(xs.copyOf(k), ys.copyOf(k), if (k > 0) sum.toFloat() / k else 0f)
    }

    /** Лучшее положение рядом с [from] или null, если кадр не похож на опорный. */
    private fun search(p: Points, target: IntArray, w: Int, h: Int, from: Move, radius: Int): Move? {
        val rx = IntArray(p.size)
        val ry = IntArray(p.size)
        var best = from
        var bestScore = -1f
        var bestRaw = 0L
        fun rotate(deg: Float) {
            val a = deg * (Math.PI.toFloat() / 180f)
            val c = cos(a)
            val s = sin(a)
            for (i in 0 until p.size) {
                rx[i] = (c * p.x[i] - s * p.y[i]).roundToInt() + w / 2
                ry[i] = (s * p.x[i] + c * p.y[i]).roundToInt() + h / 2
            }
        }
        fun sumAt(dx: Int, dy: Int): Long {
            var sum = 0L
            for (i in 0 until p.size) {
                val x = rx[i] + dx
                val y = ry[i] + dy
                if (x >= 0 && y >= 0 && x < w && y < h) sum += target[y * w + x]
            }
            return sum
        }
        fun tryShift(dx: Int, dy: Int, deg: Float) {
            val sum = sumAt(dx, dy)
            // чем дальше от соседнего кадра, тем убедительнее должно быть совпадение
            val far = hypot((dx - from.dx).toFloat(), (dy - from.dy).toFloat()) + 4f * abs(deg - from.deg)
            val score = sum * (1f - 0.006f * far)
            if (score > bestScore) {
                bestScore = score
                bestRaw = sum
                best = Move(dx.toFloat(), dy.toFloat(), deg)
            }
        }
        rotate(from.deg)
        val fx = from.dx.roundToInt()
        val fy = from.dy.roundToInt()
        for (dy in fy - radius..fy + radius) for (dx in fx - radius..fx + radius) tryShift(dx, dy, from.deg)
        val coarse = best
        for (t in -DEG_STEPS..DEG_STEPS) {
            val deg = from.deg + t * DEG_STEP
            rotate(deg)
            val cx = coarse.dx.toInt()
            val cy = coarse.dy.toInt()
            for (dy in cy - FINE..cy + FINE) for (dx in cx - FINE..cx + FINE) tryShift(dx, dy, deg)
        }
        if (bestRaw.toFloat() / p.size < 0.35f * p.mean) return null
        // доли пикселя: вершина параболы по соседним сдвигам
        rotate(best.deg)
        val bx = best.dx.toInt()
        val by = best.dy.toInt()
        val mid = sumAt(bx, by).toFloat()
        fun peak(a: Long, b: Long): Float {
            val d = a - 2 * mid + b
            return if (d < 0f) (0.5f * (a - b) / d).coerceIn(-0.5f, 0.5f) else 0f
        }
        return Move(
            bx + peak(sumAt(bx - 1, by), sumAt(bx + 1, by)),
            by + peak(sumAt(bx, by - 1), sumAt(bx, by + 1)),
            best.deg,
        )
    }

    /** Кадры без огней (всё выключено) получают положение между соседними. */
    private fun fill(moves: Array<Move?>) {
        val known = moves.indices.filter { moves[it] != null }
        for (k in moves.indices) {
            if (moves[k] != null) continue
            val a = known.lastOrNull { it < k }
            val b = known.firstOrNull { it > k }
            moves[k] = if (a != null && b != null) {
                val t = (k - a).toFloat() / (b - a)
                val ma = moves[a]!!
                val mb = moves[b]!!
                Move(
                    ma.dx + (mb.dx - ma.dx) * t,
                    ma.dy + (mb.dy - ma.dy) * t,
                    ma.deg + (mb.deg - ma.deg) * t,
                )
            } else moves[a ?: b!!]
        }
    }

    /** Переносит кадр в координаты опорного (с интерполяцией между пикселями); за краем повторяется крайний. */
    private fun warp(f: ByteArray, w: Int, h: Int, m: Move): ByteArray {
        val a = m.deg * (Math.PI.toFloat() / 180f)
        val c = cos(a)
        val s = sin(a)
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val v = y - h / 2 - m.dy
            for (x in 0 until w) {
                val u = x - w / 2 - m.dx
                val sx = (c * u + s * v + w / 2).coerceIn(0f, w - 1f)
                val sy = (c * v - s * u + h / 2).coerceIn(0f, h - 1f)
                val x0 = min(sx.toInt(), w - 2)
                val y0 = min(sy.toInt(), h - 2)
                val tx = sx - x0
                val ty = sy - y0
                val i = y0 * w + x0
                val top = (f[i].toInt() and 0xFF) * (1 - tx) + (f[i + 1].toInt() and 0xFF) * tx
                val bottom = (f[i + w].toInt() and 0xFF) * (1 - tx) + (f[i + w + 1].toInt() and 0xFF) * tx
                out[y * w + x] = (top * (1 - ty) + bottom * ty).roundToInt().toByte()
            }
        }
        return out
    }
}

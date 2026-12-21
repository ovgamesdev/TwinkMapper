package app.twinkmapper.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Кадры одного скана. Слот 0 — все светодиоды включены, слот 1 — выключены, далее для каждого разряда
 * кода Грея (от старшего к младшему) кадр «паттерн» и кадр «инверсия».
 */
class ScanFrames(
    val width: Int,
    val height: Int,
    val on: ByteArray,
    val off: ByteArray,
    val pat: List<ByteArray>,
    val inv: List<ByteArray>,
) {
    val bits get() = pat.size
}

/** Облако пикселей одного светодиода: центр, суммарный вес (яркость) и число пикселей. */
data class Cluster(val x: Float, val y: Float, val weight: Float, val pixels: Int)

/** Все найденные для светодиода [led] скопления (обычно одно; второе — отражение или двойник), сильнейшее первым. */
data class LedCandidates(val led: Int, val clusters: List<Cluster>)

/**
 * Расшифровка кодов по пикселям. Для каждого пикселя, который стал ярче при «всё включено»
 * (разность on − off, постоянные источники света в ней нулевые), в каждом разряде сравниваем
 * кадр паттерна и кадр инверсии: у настоящего светодиода в одном из них пиксель такой же яркий,
 * как при «всё включено», а в другом такой же тёмный, как при «всё выключено». Любой пиксель,
 * не прошедший проверку хотя бы в одном разряде, отбрасывается: так отсеиваются мигающие помехи.
 */
object ScanDecoder {

    class Params(
        /** Минимальный прирост яркости пикселя при «всё включено». */
        val minGain: Int = 18,
        /** Порог по шуму: медиана + столько «сигм» устойчивой оценки шума. */
        val noiseSigmas: Float = 6f,
        /** Доля прироста, на которую должен быть ярче «горящий» кадр пары. */
        val hiFrac: Float = 0.6f,
        /** Доля прироста, выше которой «тёмный» кадр пары светодиода не допускается. */
        val loFrac: Float = 0.4f,
        val minPixels: Int = 2,
        /** Второе скопление учитывается, если его вес не меньше этой доли веса первого. */
        val secondClusterFrac: Float = 0.3f,
    )

    internal fun grayToBinary(g: Int): Int {
        var b = g
        b = b xor (b shr 1)
        b = b xor (b shr 2)
        b = b xor (b shr 4)
        b = b xor (b shr 8)
        return b
    }

    /**
     * Номер светодиода, закодированный в пикселе [i], или −1, если пиксель не похож на светодиод:
     * мало прироста при «всё включено» или хотя бы в одном разряде пара «паттерн / инверсия»
     * не даёт чёткого «горит в одном, тёмный в другом».
     */
    fun pixelId(
        i: Int, on: ByteArray, off: ByteArray, pat: List<ByteArray>, inv: List<ByteArray>,
        gainThr: Int, hiFrac: Float, loFrac: Float,
    ): Int {
        val offV = off[i].toInt() and 0xFF
        val gain = (on[i].toInt() and 0xFF) - offV
        if (gain < gainThr) return -1
        var g = 0
        for (j in pat.indices) {
            val a = pat[j][i].toInt() and 0xFF
            val b = inv[j][i].toInt() and 0xFF
            val hi = max(a, b)
            val lo = min(a, b)
            if (hi - offV < hiFrac * gain || lo - offV > loFrac * gain) return -1
            g = (g shl 1) or (if (a > b) 1 else 0)
        }
        return grayToBinary(g)
    }

    fun decode(f: ScanFrames, n: Int, p: Params = Params()): List<LedCandidates> {
        val w = f.width
        val h = f.height
        val size = w * h
        val bits = f.bits

        // 1. порог по шуму разности on - off
        val hist = IntArray(511)
        for (i in 0 until size) hist[(f.on[i].toInt() and 0xFF) - (f.off[i].toInt() and 0xFF) + 255]++
        fun histPercentile(hh: IntArray, q: Double): Int {
            var acc = 0L
            val target = (size * q).toLong()
            for (v in hh.indices) {
                acc += hh[v]
                if (acc >= target) return v
            }
            return hh.size - 1
        }
        val median = histPercentile(hist, 0.5) - 255
        val dev = IntArray(256)
        for (v in hist.indices) dev[min(255, abs(v - 255 - median))] += hist[v]
        val mad = histPercentile(dev, 0.5)
        var thr = max(p.minGain, ceil(median + p.noiseSigmas * 1.4826f * mad).toInt())
        // Вспышка всей ленты подсвечивает стены и игрушки. Если посветлело больше 10% кадра, не сдаёмся,
        // а поднимаем порог: сами светодиоды заметно ярче своих отсветов.
        var bright = 0
        for (v in thr + 255 until hist.size) bright += hist[v]
        while (bright > size / 10 && thr < 160) {
            bright -= hist[thr + 255]
            thr++
        }

        // 2. кандидаты: пиксели, заметно ставшие ярче
        var cand = IntArray(1024)
        var cn = 0
        for (i in 0 until size) {
            if ((f.on[i].toInt() and 0xFF) - (f.off[i].toInt() and 0xFF) >= thr) {
                if (cn == cand.size) cand = cand.copyOf(cn * 2)
                cand[cn++] = i
            }
        }
        if (cn == 0 || cn > size / 10) return emptyList() // ничего не видно или сцена слишком «шумная»

        // 3. номер светодиода для каждого пикселя
        val ids = IntArray(cn) { -1 }
        val counts = IntArray(n + 1)
        for (c in 0 until cn) {
            val id = pixelId(cand[c], f.on, f.off, f.pat, f.inv, thr, p.hiFrac, p.loFrac)
            if (id in 0 until n) {
                ids[c] = id
                counts[id + 1]++
            }
        }

        // 4. группируем пиксели по номеру и ищем скопления
        for (k in 0 until n) counts[k + 1] += counts[k]
        val start = counts.copyOf()
        val order = IntArray(counts[n])
        val fill = counts.copyOf()
        for (c in 0 until cn) if (ids[c] >= 0) order[fill[ids[c]]++] = c

        val radius = max(5f, 0.01f * max(w, h))
        val out = ArrayList<LedCandidates>()
        for (led in 0 until n) {
            val from = start[led]
            val to = start[led + 1]
            val cnt = to - from
            if (cnt < p.minPixels) continue
            val px = IntArray(cnt)
            val py = IntArray(cnt)
            val wt = IntArray(cnt)
            for (t in 0 until cnt) {
                val i = cand[order[from + t]]
                px[t] = i % w
                py[t] = i / w
                wt[t] = (f.on[i].toInt() and 0xFF) - (f.off[i].toInt() and 0xFF)
            }
            val cl = clusters(px, py, wt, cnt, radius, p)
            if (cl.isNotEmpty()) out += LedCandidates(led, cl)
        }
        return out
    }

    /** До двух скоплений пикселей одного номера: сильнейшее и (если оно заметное и далёкое) второе. */
    private fun clusters(px: IntArray, py: IntArray, wt: IntArray, cnt: Int, r: Float, p: Params): List<Cluster> {
        val consumed = BooleanArray(cnt)
        val found = ArrayList<Cluster>()
        repeat(2) {
            var seed = -1
            var best = -1
            for (i in 0 until cnt) if (!consumed[i] && wt[i] > best) {
                best = wt[i]
                seed = i
            }
            if (seed < 0) return@repeat
            var cx = px[seed] + 0.5f
            var cy = py[seed] + 0.5f
            var sw = 0f
            var k = 0
            repeat(2) {
                var sx = 0f
                var sy = 0f
                sw = 0f
                k = 0
                for (i in 0 until cnt) if (!consumed[i]) {
                    val x = px[i] + 0.5f
                    val y = py[i] + 0.5f
                    if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) {
                        sw += wt[i]
                        sx += wt[i] * x
                        sy += wt[i] * y
                        k++
                    }
                }
                if (sw > 0f) {
                    cx = sx / sw
                    cy = sy / sw
                }
            }
            for (i in 0 until cnt) {
                val x = px[i] + 0.5f
                val y = py[i] + 0.5f
                if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) consumed[i] = true
            }
            found += Cluster(cx, cy, sw, k)
        }
        if (found.isEmpty() || found[0].pixels < p.minPixels) return emptyList()
        val first = found[0]
        val second = found.getOrNull(1)
        val dist = second?.let { kotlin.math.hypot(it.x - first.x, it.y - first.y) } ?: 0f
        return if (second != null && second.pixels >= p.minPixels &&
            second.weight >= p.secondClusterFrac * first.weight && dist > 2.5f * r
        ) listOf(first, second) else listOf(first)
    }
}


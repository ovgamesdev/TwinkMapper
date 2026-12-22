package app.twinkmapper.core

import java.io.DataOutputStream
import java.io.OutputStream
import kotlin.math.abs

/** Результат синхронизации: кадры по слотам и насколько уверенно найден момент старта. */
class Solved(
    val frames: ScanFrames,
    /** Сколько разных номеров светодиодов расшифровалось при выбранном сдвиге. */
    val score: Int,
    /** Худшее отклонение выбранного кадра от середины слота, доля слота (0 — идеально). */
    val timingError: Double,
    /** Дрожь камеры за запись, пиксели кадра. */
    val shakePx: Float = 0f,
    /** Понадобилась ли компенсация дрожи: с ней расшифровалось больше номеров, чем без неё. */
    val stabilized: Boolean = false,
)

/**
 * Записывает кадры камеры в окне вокруг скана и потом находит, с какого момента лента начала
 * проигрывать последовательность, по самому коду: при правильном сдвиге по времени максимум пикселей
 * расшифровывается в допустимые номера, при неправильном почти нет. Поэтому не нужны ни точный
 * тайминг Wi-Fi, ни «поиск вспышки», которые ломаются от мигающих помех.
 *
 * Ничего не знает про Android: кадр — яркость (Y) размером width×height и время кадра в наносекундах.
 */
class ScanRecorder(
    val width: Int,
    val height: Int,
    val slotCount: Int,
    val slotMs: Int,
    private val maxFrames: Int = 200,
    /** Кадр «относится» к моменту через это время после своей метки (середина считывания и экспозиции). */
    private val frameLagNs: Long = 16_000_000L,
) {
    private val size = width * height
    private val slotNs = slotMs * 1_000_000L
    private val times = ArrayList<Long>()
    private val frames = ArrayList<ByteArray>()

    val frameCount get() = frames.size

    /** Вся запись для разбора на компьютере: размеры, слоты, затем у каждого кадра время и яркость. */
    fun dump(out: OutputStream) {
        val d = DataOutputStream(out)
        for (v in intArrayOf(width, height, slotCount, slotMs, frames.size)) d.writeInt(v)
        for (k in frames.indices) {
            d.writeLong(times[k])
            d.write(frames[k])
        }
        d.flush()
    }

    fun offer(tsNs: Long, frame: ByteArray) {
        require(frame.size == size) { "Размер кадра не совпадает" }
        val buf = if (frames.size >= maxFrames) {
            times.removeAt(0)
            frames.removeAt(0)
        } else ByteArray(size)
        frame.copyInto(buf)
        frames += buf
        times += tsNs + frameLagNs
    }

    /** Индексы кадров по слотам для начала скана в момент [t0] или null, если подходящих кадров нет. */
    private fun assign(t0: Long): IntArray? {
        val idx = IntArray(slotCount)
        var worst = 0L
        for (k in 0 until slotCount) {
            val target = t0 + k * slotNs + slotNs / 2
            var lo = 0
            var hi = times.size - 1
            while (lo < hi) {
                val mid = (lo + hi) / 2
                if (times[mid] < target) lo = mid + 1 else hi = mid
            }
            var best = lo
            if (lo > 0 && abs(times[lo - 1] - target) < abs(times[lo] - target)) best = lo - 1
            val d = abs(times[best] - target)
            if (d > slotNs * 45 / 100) return null
            worst = maxOf(worst, d)
            idx[k] = best
        }
        lastWorst = worst
        return idx
    }

    private var lastWorst = 0L

    private fun framesFor(src: List<ByteArray>, idx: IntArray): ScanFrames {
        val bits = (slotCount - 2) / 2
        return ScanFrames(
            width, height, src[idx[0]], src[idx[1]],
            List(bits) { src[idx[2 + 2 * it]] },
            List(bits) { src[idx[3 + 2 * it]] },
        )
    }

    /** Пиксели с самым большим размахом яркости за запись (светодиоды и мигающие помехи; постоянный свет не попадает). */
    private fun candidatePixels(src: List<ByteArray>, maxCount: Int): IntArray {
        val mins = ByteArray(size) { -1 }  // 255
        val maxs = ByteArray(size)
        for (f in src) for (i in 0 until size) {
            val v = f[i].toInt() and 0xFF
            if (v < (mins[i].toInt() and 0xFF)) mins[i] = v.toByte()
            if (v > (maxs[i].toInt() and 0xFF)) maxs[i] = v.toByte()
        }
        val hist = IntArray(256)
        for (i in 0 until size) hist[(maxs[i].toInt() and 0xFF) - (mins[i].toInt() and 0xFF)]++
        var acc = 0
        var med = 0
        while (med < 255 && acc + hist[med] < size / 2) { acc += hist[med]; med++ }
        var thr = maxOf(24, (med * 5) / 2)
        // если кандидатов слишком много, поднимаем порог, оставляя самые «размашистые»
        var cnt = 0
        for (v in 255 downTo thr) cnt += hist[v]
        while (cnt > maxCount && thr < 255) { cnt -= hist[thr]; thr++ }
        val out = IntArray(cnt)
        var k = 0
        for (i in 0 until size) if ((maxs[i].toInt() and 0xFF) - (mins[i].toInt() and 0xFF) >= thr && k < cnt) out[k++] = i
        return if (k == cnt) out else out.copyOf(k)
    }

    private fun score(src: List<ByteArray>, t0: Long, cand: IntArray, n: Int): Int {
        val idx = assign(t0) ?: return -1
        val f = framesFor(src, idx)
        val seen = BooleanArray(n)
        var distinct = 0
        for (i in cand) {
            val id = ScanDecoder.pixelId(i, f.on, f.off, f.pat, f.inv, 24, 0.6f, 0.4f)
            if (id in 0 until n && !seen[id]) {
                seen[id] = true
                distinct++
            }
        }
        return distinct
    }

    /**
     * Находит момент старта скана и собирает [ScanFrames] для [n] светодиодов; null — скан в записи не найден
     * (лента не в кадре, не было вспышки, слишком короткая запись).
     */
    fun solve(n: Int, minScore: Int = 4): Solved? {
        if (frames.size < slotCount) return null
        // пробуем кадры как есть и выровненные; со штатива выравнивание ничего не добавляет
        val raw = solve(frames, n, minScore)
        val aligned = FrameAligner.align(frames, width, height)
        val stable = if (aligned.shakePx > 0.5f) solve(aligned.frames, n, minScore) else null
        val best = if (stable != null && stable.score > (raw?.score ?: 0)) stable else raw
        return best?.let { Solved(it.frames, it.score, it.timingError, aligned.shakePx, it === stable) }
    }

    private fun solve(src: List<ByteArray>, n: Int, minScore: Int): Solved? {
        val period = (times.last() - times.first()) / (times.size - 1).coerceAtLeast(1)
        val tMin = times.first()
        val tMax = times.last() - slotCount * slotNs
        if (tMax <= tMin) return null
        val cand = candidatePixels(src, 20_000)
        if (cand.isEmpty()) return null

        // грубый поиск по сетке в полкадра
        var bestT = tMin
        var bestS = -1
        var t = tMin
        while (t <= tMax) {
            val s = score(src, t, cand, n)
            if (s > bestS) { bestS = s; bestT = t }
            t += period / 2
        }
        if (bestS < minScore) return null

        // уточнение около лучшего и выбор середины «плато»: там кадры дальше всего от границ слотов
        val step = maxOf(period / 8, 1L)
        val ts = ArrayList<Long>()
        val ss = ArrayList<Int>()
        var u = bestT - period
        while (u <= bestT + period) {
            ts += u
            ss += score(src, u, cand, n)
            u += step
        }
        val top = ss.max()
        val ok = ss.map { it >= top * 0.9 }
        val bi = ss.indexOf(top)
        var a = bi
        var b = bi
        while (a > 0 && ok[a - 1]) a--
        while (b < ok.size - 1 && ok[b + 1]) b++
        val t0 = (ts[a] + ts[b]) / 2

        val idx = assign(t0) ?: return null
        return Solved(framesFor(src, idx), top, lastWorst.toDouble() / slotNs)
    }
}

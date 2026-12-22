package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Синтетическая сцена: лента из n светодиодов, камера снимает последовательность скана
 * (как её играет scan.ino) и сопровождается помехами: постоянные и мигающие источники света,
 * отражения, скрытые светодиоды, шум, неравномерный фон, дрожание времени кадров.
 */
class SyntheticScene(
    val w: Int,
    val h: Int,
    val n: Int,
    seed: Long,
    val slotMs: Int = 100,
    val fps: Double = 30.0,
    hiddenFraction: Double = 0.1,
    staticLights: Int = 4,
    flickerLights: Int = 3,
    reflections: Int = 8,
    val noise: Double = 3.0,
    val glitchAtMs: Double = -1.0,
    /** Амплитуда дрожи рук, пиксели; вместе с ней камера поворачивается и медленно «дышит». */
    val shake: Double = 0.0,
) {
    val rnd = Random(seed)
    val bits = GtProtocol.scanBits(n)
    val slots = GtProtocol.scanSlots(bits)
    val pos: List<Pt> = List(n) {
        val t = it.toDouble() / (n - 1)
        Pt((20 + (w - 40) * t).toFloat(), (h / 2 + 0.3 * h * sin(2 * PI * 2.5 * t)).toFloat())
    }
    val hidden = BooleanArray(n) { rnd.nextDouble() < hiddenFraction }
    val amp = DoubleArray(n) { 150 + 60 * rnd.nextDouble() }
    val staticSpots = List(staticLights) { Triple(rnd.nextDouble() * w, rnd.nextDouble() * h, 3.0) }
    val flickerSpots = List(flickerLights) { Triple(rnd.nextDouble() * w, rnd.nextDouble() * h, 2.5) }
    val reflect: Map<Int, Pt> = (0 until reflections).associate { rnd.nextInt(n) to Pt(35f + rnd.nextInt(20), 4f + rnd.nextInt(10)) }
    val effectLit = BooleanArray(n) { rnd.nextDouble() < 0.3 }

    /** Состояние светодиода i в слоте slot (то же, что делает прошивка). */
    fun lit(i: Int, slot: Int): Boolean {
        if (slot == 0) return true
        if (slot == 1) return false
        val q = (slot - 2) / 2
        val inv = (slot - 2) % 2 == 1
        val bit = bits - 1 - q
        val g = i xor (i shr 1)
        return (((g shr bit) and 1) == 1) != inv
    }

    private fun blob(buf: FloatArray, x: Double, y: Double, a: Double, sigma: Double) {
        val r = (3 * sigma).toInt() + 1
        val x0 = x.toInt()
        val y0 = y.toInt()
        for (py in (y0 - r)..(y0 + r)) for (px in (x0 - r)..(x0 + r)) {
            if (px < 0 || py < 0 || px >= w || py >= h) continue
            val dx = px + 0.5 - x
            val dy = py + 0.5 - y
            buf[py * w + px] += (a * exp(-(dx * dx + dy * dy) / (2 * sigma * sigma))).toFloat()
        }
    }

    /** Картинка [f], снятая дрожащей рукой в момент tMs. */
    private fun shaken(f: ByteArray, tMs: Double): ByteArray {
        val s = tMs / 1000.0
        val dx = shake * (0.6 * sin(2 * PI * 1.7 * s) + 0.25 * sin(2 * PI * 4.3 * s + 1.0))
        val dy = shake * (0.7 * sin(2 * PI * 0.3 * s + 2.0) + 0.3 * sin(2 * PI * 3.1 * s))
        val a = shake / 8.0 * sin(2 * PI * 0.9 * s) * PI / 180.0
        return ByteArray(w * h) {
            val u = it % w - w / 2 - dx
            val v = it / w - h / 2 - dy
            val x = Math.round(Math.cos(a) * u + Math.sin(a) * v).toInt() + w / 2
            val y = Math.round(Math.cos(a) * v - Math.sin(a) * u).toInt() + h / 2
            f[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
        }
    }

    /** Кадр для момента tMs; startMs — когда лента начала скан (вспышка в слоте 0). */
    fun render(tMs: Double, startMs: Double): ByteArray {
        val buf = FloatArray(w * h) { 15f + 25f * ((it % w).toFloat() / w) }
        for ((x, y, s) in staticSpots) blob(buf, x, y, 255.0, s)
        for ((x, y, s) in flickerSpots) if (rnd.nextBoolean()) blob(buf, x, y, 255.0, s)
        val slot = if (tMs < startMs) -1 else ((tMs - startMs) / slotMs).toInt()
        for (i in 0 until n) {
            if (hidden[i]) continue
            val on: Boolean
            var a = amp[i]
            if (slot < 0) { on = effectLit[i]; a *= 0.4 }      // до скана идёт обычный эффект
            else if (slot >= slots) on = false
            else on = lit(i, slot)
            if (!on) continue
            blob(buf, pos[i].x.toDouble(), pos[i].y.toDouble(), a, 1.1)
            reflect[i]?.let { blob(buf, pos[i].x + it.x.toDouble(), pos[i].y + it.y.toDouble(), a * 0.45, 1.3) }
        }
        if (glitchAtMs >= 0 && tMs in glitchAtMs..(glitchAtMs + 20)) {   // посторонняя вспышка в кадре
            for (py in 10 until 40) for (px in 10 until 40) buf[py * w + px] += 90f
        }
        val out = ByteArray(w * h) { (buf[it] + rnd.nextGaussian() * noise).toInt().coerceIn(0, 255).toByte() }
        return if (shake > 0) shaken(out, tMs) else out
    }
}

class ScanRun(val scene: SyntheticScene, val outcome: ScanOutcome?, val timing: Double, val frames: ScanFrames? = null)

private fun runScan(scene: SyntheticScene, rotationDeg: Int = 0, startMs: Double = 720.0): ScanRun {
    val rec = ScanRecorder(scene.w, scene.h, scene.slots, scene.slotMs)
    val period = 1000.0 / scene.fps
    val stopMs = startMs + scene.slots * scene.slotMs + 600.0      // как в приложении: скан + запас
    var k = 0
    while (true) {
        val ts = k * period + scene.rnd.nextDouble() * 2.0 - 1.0 + 7.0
        if (ts > stopMs) break
        rec.offer((ts * 1e6).toLong(), scene.render(ts + 16.0, startMs))   // кадр отражает момент через 16 мс после метки
        k++
    }
    val solved = rec.solve(scene.n) ?: return ScanRun(scene, null, 1.0)
    return ScanRun(scene, ScanPipeline.process(solved.frames, scene.n, rotationDeg), solved.timingError, solved.frames)
}

class ScanPipelineTest {

    @Test
    fun shakingHandsAreCompensated() {
        for (seed in 1L..3L) {
            val scene = SyntheticScene(320, 240, 100, seed, shake = 8.0)
            val rec = ScanRecorder(scene.w, scene.h, scene.slots, scene.slotMs)
            var k = 0
            while (k * 33.3 < 720.0 + scene.slots * scene.slotMs + 600.0) {
                val ts = k++ * 33.3
                rec.offer((ts * 1e6).toLong(), scene.render(ts + 16.0, 720.0))
            }
            val solved = rec.solve(scene.n)!!
            val visible = scene.hidden.count { !it }
            println("  дрожь seed=$seed: ${solved.score} из $visible, ${solved.shakePx} px")
            assertTrue(solved.stabilized)
            assertTrue("найдено ${solved.score} из $visible", solved.score >= visible * 8 / 10)
        }
    }

    private class Score(val recall: Double, val wrongRate: Double, val rms: Double, val found: Int)

    private fun score(run: ScanRun, rotationDeg: Int = 0): Score {
        val s = run.scene
        val o = run.outcome ?: return Score(0.0, 0.0, 0.0, 0)
        var visible = 0
        var good = 0
        var wrong = 0
        var sq = 0.0
        val got = o.anchors.associateBy { it.led }
        for (i in 0 until s.n) {
            val truth = ImageOps.rotatePoint(s.pos[i].x, s.pos[i].y, s.w, s.h, rotationDeg)
            if (!s.hidden[i]) visible++
            val a = got[i] ?: continue
            val err = hypot(a.x * o.width - truth.x, a.y * o.height - truth.y)
            if (!s.hidden[i] && err < 2.0) { good++; sq += err * err } else wrong++
        }
        return Score(good.toDouble() / visible, wrong.toDouble() / s.n, if (good > 0) Math.sqrt(sq / good) else 99.0, got.size)
    }

    private fun check(name: String, run: ScanRun, minRecall: Double = 0.9, maxWrong: Double = 0.02, rotationDeg: Int = 0) {
        assertTrue("$name: кадры не собраны", run.outcome != null)
        val sc = score(run, rotationDeg)
        println("  $name: recall=${"%.3f".format(sc.recall)} wrong=${"%.3f".format(sc.wrongRate)} rms=${"%.2f".format(sc.rms)}px found=${sc.found} timing=${"%.2f".format(run.timing)}")
        assertTrue("$name: найдено слишком мало (recall=${sc.recall})", sc.recall >= minRecall)
        assertTrue("$name: слишком много неверных (${sc.wrongRate})", sc.wrongRate <= maxWrong)
        assertTrue("$name: точность ${sc.rms} px", sc.rms <= 0.7)
    }

    @Test fun grayCodeRoundTripInScene() {
        val s = SyntheticScene(64, 48, 100, 1)
        // каждый номер однозначно задаётся своими разрядами Грея
        val codes = HashSet<String>()
        for (i in 0 until 100) codes += (2 until s.slots step 2).joinToString("") { if (s.lit(i, it)) "1" else "0" }
        assertEquals(100, codes.size)
    }

    @Test fun cleanSceneSixtyLeds() = check("чистая сцена n=60", runScan(SyntheticScene(320, 240, 60, 11, hiddenFraction = 0.0, staticLights = 0, flickerLights = 0, reflections = 0, noise = 1.0)), 0.97, 0.0)

    @Test fun withInterference() {
        for (seed in 20L..24L) check("помехи seed=$seed", runScan(SyntheticScene(320, 240, 60, seed)))
    }

    @Test fun denseStrip() = check("плотная лента n=120", runScan(SyntheticScene(320, 240, 120, 31)), 0.85, 0.03)

    @Test fun sixtyFpsShortSlot() = check("60 к/с, слот 60 мс", runScan(SyntheticScene(320, 240, 60, 41, slotMs = 60, fps = 60.0)))

    @Test fun slowCamera() = check("24 к/с, слот 120 мс", runScan(SyntheticScene(320, 240, 60, 42, slotMs = 120, fps = 24.0)))

    @Test fun roiKeepsOnlyLedsInsideTheBox() {
        for (deg in intArrayOf(0, 90)) {
            val run = runScan(SyntheticScene(320, 240, 60, 90), rotationDeg = deg)
            val all = run.outcome!!
            val box = Roi(0f, 0f, 0.5f, 1f)
            val cut = ScanPipeline.process(run.frames!!, 60, deg, box)
            println("  рамка, поворот $deg: без рамки ${all.anchors.size}, с рамкой ${cut.anchors.size}")
            assertTrue("рамка должна оставить часть точек", cut.anchors.size in 5 until all.anchors.size)
            assertTrue("точка вне рамки", cut.anchors.all { box.contains(it.x, it.y) })
            // внутри рамки результат совпадает с полным сканом: рамка только отсекает лишнее
            val full = all.anchors.associateBy { it.led }
            assertTrue(cut.anchors.all { a -> full[a.led]?.let { hypot((it.x - a.x) * all.width, (it.y - a.y) * all.height) < 1.5 } ?: false })
        }
    }

    @Test fun rotatedFrame() {
        for (deg in intArrayOf(90, 180, 270)) {
            val run = runScan(SyntheticScene(320, 240, 60, 50 + deg.toLong()), rotationDeg = deg)
            check("поворот $deg", run, rotationDeg = deg)
            assertEquals(if (deg == 180) 320 else 240, run.outcome!!.width)
        }
    }

    @Test fun glitchBeforeStartIsIgnored() = check("вспышка-помеха до старта", runScan(SyntheticScene(320, 240, 60, 61, glitchAtMs = 560.0)))

    @Test fun startPhaseDoesNotMatter() {
        for (start in doubleArrayOf(701.0, 713.0, 726.0, 744.0)) {
            check("старт $start мс", runScan(SyntheticScene(320, 240, 60, 70), startMs = start))
        }
    }

    @Test fun nothingVisibleGivesEmptyResult() {
        val run = runScan(SyntheticScene(320, 240, 40, 80, hiddenFraction = 1.0))
        // в кадре нет ни одного светодиода: скан не должен «найтись», а ошибок быть не должно
        assertTrue(run.outcome == null)
    }

    @Test fun reflectionsDoNotMoveLeds() {
        val s = SyntheticScene(320, 240, 60, 90, hiddenFraction = 0.0, reflections = 30)
        check("много отражений", runScan(s), 0.9, 0.03)
    }

    @Test fun rotateGrayMatchesRotatePoint() {
        val w = 7
        val h = 5
        val src = ByteArray(w * h) { it.toByte() }
        for (deg in intArrayOf(0, 90, 180, 270)) {
            val dst = ImageOps.rotateGray(src, w, h, deg)
            val (w2, _) = ImageOps.rotatedSize(w, h, deg)
            for (y in 0 until h) for (x in 0 until w) {
                val p = ImageOps.rotatePoint(x + 0.5f, y + 0.5f, w, h, deg)
                val idx = (p.y - 0.5f).toInt() * w2 + (p.x - 0.5f).toInt()
                assertEquals(src[y * w + x], dst[idx])
            }
        }
    }
}

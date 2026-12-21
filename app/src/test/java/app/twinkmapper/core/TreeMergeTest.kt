package app.twinkmapper.core

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.*

/** Синтетическая коническая ёлка со спиральной лентой и непрозрачной подложкой, камера-пинхол. */
class TreeMergeTest {
    private fun theta(i: Int, n: Int) = 2 * PI * 8 * i / (n - 1) + 0.7
    private fun z(i: Int, n: Int) = 0.1 + 1.6 * i / (n - 1)

    private fun shoot(n: Int, phi: Double, rnd: Random, drop: Double = 0.1): TreeView {
        val w = 1080
        val h = 1920
        val f = 1500.0
        val dist = 3.6 + rnd.nextDouble()
        val camZ = 0.8 + rnd.nextDouble() * 0.2
        val shift = rnd.nextGaussian() * 40
        val anchors = ArrayList<Anchor>()
        for (i in 0 until n) {
            val a = theta(i, n) - phi
            val zz = z(i, n)
            val r = 0.6 * (1 - zz / 1.9)
            if (cos(a) < r / dist + 0.02 || rnd.nextDouble() < drop) continue
            val depth = dist - r * cos(a)
            var x = w / 2.0 + shift + f * r * sin(a) / depth + rnd.nextGaussian() * 1.5
            val y = h / 2.0 - f * (zz - camZ) / depth + rnd.nextGaussian() * 1.5
            if (rnd.nextDouble() < 0.01) x += 150 // отражение или чужой огонёк
            anchors += Anchor(i, (x / w).toFloat(), (y / h).toFloat(), Anchor.DETECTED)
        }
        return TreeView(w, h, anchors)
    }

    private fun check(n: Int, count: Int, dir: Int, seed: Long, jitterDeg: Double, limitDeg: Double) {
        val rnd = Random(seed)
        val views = (0 until count).map { k ->
            val jitter = if (k == 0) 0.0 else Math.toRadians((rnd.nextDouble() * 2 - 1) * jitterDeg)
            shoot(n, dir * 2 * PI * k / count + jitter, rnd)
        }
        val start = System.currentTimeMillis()
        val res = TreeMerge.merge(views, n)
        assertNotNull(res)
        val seen = views.flatMap { v -> v.anchors.map { it.led } }.toSet()
        val errors = seen.map {
            var d = (res!!.theta[it] - theta(it, n)) % (2 * PI)
            if (d > PI) d -= 2 * PI
            if (d < -PI) d += 2 * PI
            abs(Math.toDegrees(d))
        }.sorted()
        val median = errors[errors.size / 2]
        println("n=$n views=$count dir=$dir: median ${"%.1f".format(median)} mean ${"%.1f".format(errors.average())} " +
            "p95 ${"%.1f".format(errors[errors.size * 95 / 100])} unseen=${res!!.report.filled} doubt=${res.report.doubtful} " +
            "ms=${System.currentTimeMillis() - start}")
        assertTrue("mean error ${errors.average()}", errors.average() < limitDeg)
        for (mode in TreeProjection.values()) {
            val map = TreeMerge.layout(res, mode, 90.0)
            assertTrue(map.anchors.size == n && map.anchors.all { it.x in 0f..1f && it.y in 0f..1f })
        }
    }

    @Test fun fourViews() = check(200, 4, 1, 1, 10.0, 5.0)
    @Test fun clockwise() = check(200, 4, -1, 2, 10.0, 5.0)
    // на трёх ракурсах перекрытие узкое: на части наборов ошибка доходит до 20°, поэтому советуем четыре
    @Test fun threeViewsRoughSteps() = check(200, 3, 1, 1, 15.0, 7.0)
    @Test fun maxStrip() = check(499, 4, 1, 4, 10.0, 5.0)

    @Test fun cannotMerge() {
        val rnd = Random(7)
        val a = shoot(200, 0.0, rnd)
        assertNull(TreeMerge.merge(listOf(a), 200))
        val even = TreeView(a.width, a.height, a.anchors.filter { it.led % 2 == 0 })
        val odd = TreeView(a.width, a.height, a.anchors.filter { it.led % 2 == 1 })
        assertNull(TreeMerge.merge(listOf(even, odd), 200))
    }
}

package app.twinkmapper.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Итог для одного светодиода: [doubtful] — было два кандидата (например отражение) или слишком мало пикселей. */
data class ScanPoint(val led: Int, val x: Float, val y: Float, val doubtful: Boolean)

class ScanReport(
    val points: List<ScanPoint>,
    val ledCount: Int,
    /** Сколько светодиодов расшифровано. */
    val found: Int,
    /** Из них сомнительных. */
    val doubtful: Int,
    /** Сколько найденных отброшено как выбросы (не лежат на цепочке соседей). */
    val rejected: Int,
)

/**
 * Приводит кандидатов к одной точке на светодиод, используя то, что светодиоды идут по ленте подряд:
 * расстояние между светодиодами i и j не может быть больше |i − j| шагов ленты.
 * Точки, нарушающие это условие, — выбросы (случайные совпадения кода, помехи).
 */
object ScanResolver {
    private const val NEIGHBORS = 3
    private const val STEP_FACTOR = 3f
    private const val WEAK_PIXELS = 2

    fun resolve(cands: List<LedCandidates>, n: Int): ScanReport {
        val sure = LinkedHashMap<Int, Cluster>()
        val ambiguous = ArrayList<LedCandidates>()
        for (c in cands) if (c.clusters.size == 1) sure[c.led] = c.clusters[0] else ambiguous += c

        var rejected = 0
        // 1. остов из однозначных светодиодов без выбросов
        val skeleton = sure.toSortedMap()
        val maxStep = maxStep(skeleton)
        if (maxStep != null) rejected += removeOutliers(skeleton, maxStep)

        // 2. неоднозначные: выбираем кандидата, лучше всего ложащегося на цепочку
        val chosen = HashMap<Int, Pair<Cluster, Boolean>>()
        for ((led, c) in skeleton) chosen[led] = c to (c.pixels <= WEAK_PIXELS)
        for (a in ambiguous) {
            val predicted = predict(skeleton, a.led)
            val pick = if (predicted == null) a.clusters[0]
            else a.clusters.minByOrNull { hypot(it.x - predicted.x, it.y - predicted.y) }!!
            if (maxStep != null && !fitsChain(skeleton, a.led, pick, maxStep)) {
                rejected++
                continue
            }
            chosen[a.led] = pick to true
        }

        val points = chosen.entries.sortedBy { it.key }
            .map { ScanPoint(it.key, it.value.first.x, it.value.first.y, it.value.second) }
        return ScanReport(points, n, points.size, points.count { it.doubtful }, rejected)
    }

    /** Допустимый шаг ленты: 90-й процентиль расстояний между соседями, с запасом. */
    private fun maxStep(m: Map<Int, Cluster>): Float? {
        val adj = ArrayList<Float>()
        for ((led, c) in m) m[led + 1]?.let { adj += hypot(it.x - c.x, it.y - c.y) }
        if (adj.size < 5) return null
        adj.sort()
        return max(adj[((adj.size - 1) * 0.9f).toInt()] * STEP_FACTOR, 3f)
    }

    /** Убирает точки, нарушающие ограничение по шагу, по одной — начиная с самой «виноватой». */
    private fun removeOutliers(m: MutableMap<Int, Cluster>, maxStep: Float): Int {
        var removed = 0
        while (true) {
            val ids = m.keys.sorted()
            val viol = IntArray(ids.size)
            for (a in ids.indices) for (d in 1..NEIGHBORS) {
                val b = a + d
                if (b >= ids.size) break
                val ca = m[ids[a]]!!
                val cb = m[ids[b]]!!
                if (hypot(ca.x - cb.x, ca.y - cb.y) > (ids[b] - ids[a]) * maxStep) {
                    viol[a]++
                    viol[b]++
                }
            }
            val worst = viol.indices.maxByOrNull { viol[it] } ?: break
            if (viol[worst] == 0) break
            m.remove(ids[worst])
            removed++
        }
        return removed
    }

    /** Ожидаемое положение светодиода [led] по ближайшим соседям остова. */
    private fun predict(m: Map<Int, Cluster>, led: Int): Pt? {
        val prev = m.keys.filter { it < led }.maxOrNull()
        val next = m.keys.filter { it > led }.minOrNull()
        return when {
            prev != null && next != null -> {
                val a = m[prev]!!
                val b = m[next]!!
                val t = (led - prev).toFloat() / (next - prev)
                Pt(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
            }
            prev != null -> m[prev]!!.let { Pt(it.x, it.y) }
            next != null -> m[next]!!.let { Pt(it.x, it.y) }
            else -> null
        }
    }

    private fun fitsChain(m: Map<Int, Cluster>, led: Int, c: Cluster, maxStep: Float): Boolean {
        val prev = m.keys.filter { it < led }.maxOrNull()
        val next = m.keys.filter { it > led }.minOrNull()
        for (j in listOfNotNull(prev, next)) {
            val o = m[j]!!
            if (hypot(c.x - o.x, c.y - o.y) > abs(j - led) * maxStep) return false
        }
        return true
    }
}

package app.twinkmapper.core

import kotlin.math.*

/** Один ракурс скана ёлки: точки в долях кадра (как в [ScanOutcome]) и размер кадра в пикселях. */
class TreeView(val width: Int, val height: Int, val anchors: List<Anchor>)

/** [UNWRAP] - развёртка по кругу, [PROJECT] - вид сбоку (зад зеркалит перёд). */
enum class TreeProjection { UNWRAP, PROJECT }

class TreeReport(
    val ledCount: Int,
    val seen: Int,
    val seenTwice: Int,
    val filled: Int,
    val doubtful: Int,
    val usedViews: Int,
    /** Средняя ошибка совпадения модели с кадрами, в тысячных долях длинной стороны кадра. */
    val error: Double,
    /** Угол камеры каждого использованного ракурса относительно первого, градусы 0..360. */
    val viewAnglesDeg: List<Double>,
)

/** Положения на ёлке: азимут [theta] (0..2π), высота [h] (вверх), радиус ёлки [r] на этой высоте, [kinds] - виды [Anchor]. */
class TreeResult(val theta: DoubleArray, val h: DoubleArray, val r: DoubleArray, val kinds: IntArray, val report: TreeReport)

/** Плоская карта для редактора: размер «фото» и точки в его долях. */
class TreeMap(val width: Int, val height: Int, val anchors: List<Anchor>)

/**
 * Сшивает сканы ёлки с разных сторон. Подбирает одну общую модель: для каждой камеры полное положение (угол вокруг
 * ёлки, расстояние, высота, повороты, в том числе наклон вниз), общее фокусное расстояние и для каждого светодиода
 * азимут, высоту и расстояние от ствола. Радиус лишь притягивается к плавному профилю ёлки: лента лежит на ветках,
 * а не на идеальном конусе. Задняя сторона может просвечивать сквозь редкую ёлку, поэтому запрет на неё мягкий.
 * Подбор - Левенберг-Марквардт с устойчивой к ложным точкам ошибкой; светодиоды исключаются из общей системы
 * (дополнение Шура).
 */
object TreeMerge {
    private const val TWO_PI = 2 * PI
    private const val MIN_POINTS = 8
    private const val MIN_SHARED = 3
    private const val KNOTS = 4
    private const val CAM = 6 // угол, ln расстояния, высота, рыскание, наклон, крен
    private const val LED = 3 // азимут, высота, ln радиуса
    private const val FOCAL = 0.78 // в длинах длинной стороны кадра, обычная камера телефона
    private const val PIXEL_SIGMA = 0.004 // ожидаемая ошибка точки в тех же долях
    private const val CAUCHY = 2.0
    private const val RADIUS_SIGMA = 0.4
    private const val TYPICAL_RADIUS = 0.18 // в расстояниях до первой камеры
    private const val SURROUND_SIGMA = 0.05
    private const val MAX_RADIUS = 0.35 // в расстояниях до первой камеры: ёлку снимают не в упор
    private const val Z_SPAN = 0.45
    private const val ITERATIONS = 80
    private const val BAD_ERROR = 0.012

    /** [u], [v] - смещение от центра кадра в долях длинной стороны. */
    private class Obs(val view: Int, val u: Double, val v: Double, val w: Double, val doubtful: Boolean)

    private fun wrap(a: Double): Double {
        var x = a % TWO_PI
        if (x > PI) x -= TWO_PI
        if (x < -PI) x += TWO_PI
        return x
    }

    private fun wrap2Pi(a: Double): Double = wrap(a).let { if (it < 0) it + TWO_PI else it }

    private class Model(val obs: Array<List<Obs>>, val views: Int) {
        val g = DoubleArray(1 + views * CAM + KNOTS) // ln f, камеры, ln радиуса в узлах профиля
        val p = Array(obs.size) { DoubleArray(LED) }
        private val knot0 = 1 + views * CAM

        fun profile(g: DoubleArray, z: Double): Double {
            val t = ((z + Z_SPAN) / (2 * Z_SPAN) * (KNOTS - 1)).coerceIn(0.0, KNOTS - 1.0)
            val k = min(t.toInt(), KNOTS - 2)
            return g[knot0 + k] * (1 - (t - k)) + g[knot0 + k + 1] * (t - k)
        }

        /** Проекция точки в кадр камеры [o]: ошибки по x и y и мягкий штраф за вид сквозь ёлку. */
        private fun reproject(o: Obs, g: DoubleArray, led: DoubleArray, out: DoubleArray) {
            val c = 1 + o.view * CAM
            val f = exp(g[0])
            val dist = exp(g[c + 1])
            val r = exp(led[2])
            val a = led[0] - g[c]
            val right = r * sin(a)
            val forward = dist - r * cos(a)
            val up = led[1] - g[c + 2]
            val yaw = g[c + 3]
            val pitch = g[c + 4]
            val roll = g[c + 5]
            val forward2 = forward * cos(pitch) - up * sin(pitch)
            val up2 = forward * sin(pitch) + up * cos(pitch)
            val x = right * cos(yaw) - forward2 * sin(yaw)
            val depth = max(right * sin(yaw) + forward2 * cos(yaw), 0.1)
            val px = f * x / depth
            val py = -f * up2 / depth
            out[0] = (cos(roll) * px - sin(roll) * py - o.u) * o.w / PIXEL_SIGMA
            out[1] = (sin(roll) * px + cos(roll) * py - o.v) * o.w / PIXEL_SIGMA
            out[2] = 3 * max(0.0, r / dist - cos(a))
        }

        /** Слабые ограничения на общие параметры: задают начало отсчёта и не дают им уплыть. */
        private fun priors(g: DoubleArray): DoubleArray {
            val out = ArrayList<Double>()
            for (i in 0 until 3) out += 1000 * g[1 + i] // первая камера: угол 0, расстояние 1, высота 0
            out += (g[0] - ln(FOCAL)) / 0.08
            val sigma = doubleArrayOf(0.15, 0.15, 0.2, 0.35, 0.04)
            for (v in 0 until views) for (i in 1 until CAM) out += g[1 + v * CAM + i] / sigma[i - 1]
            for (k in 0 until KNOTS) out += (g[knot0 + k] - ln(TYPICAL_RADIUS)) / 0.8
            // без этого подбор находит ложное решение: огромная «ёлка» почти до камеры и все ракурсы с одной стороны
            for (k in 0 until KNOTS) out += max(0.0, g[knot0 + k] - ln(MAX_RADIUS)) / 0.05
            for (k in 1 until KNOTS - 1) out += (g[knot0 + k - 1] - 2 * g[knot0 + k] + g[knot0 + k + 1]) / 0.3
            // камеры окружают ёлку: без этого подбор может «съехать» все ракурсы на одну сторону
            if (views >= 3) {
                out += (0 until views).sumOf { cos(g[1 + it * CAM]) } / views / SURROUND_SIGMA
                out += (0 until views).sumOf { sin(g[1 + it * CAM]) } / views / SURROUND_SIGMA
            }
            return out.toDoubleArray()
        }

        private fun robust(e2: Double) = CAUCHY * CAUCHY * ln(1 + e2 / (CAUCHY * CAUCHY))

        private fun cost(g: DoubleArray, p: Array<DoubleArray>): Double {
            val r = DoubleArray(3)
            var sum = priors(g).sumOf { it * it }
            for (i in obs.indices) {
                if (obs[i].isEmpty()) continue
                for (o in obs[i]) {
                    reproject(o, g, p[i], r)
                    sum += robust(r[0] * r[0] + r[1] * r[1]) + r[2] * r[2]
                }
                val d = (p[i][2] - profile(g, p[i][1])) / RADIUS_SIGMA
                sum += d * d
            }
            return sum
        }

        private class Normal(n: Int, ng: Int) {
            val hgg = Array(ng) { DoubleArray(ng) }
            val bg = DoubleArray(ng)
            val hpp = Array(n) { Array(LED) { DoubleArray(LED) } }
            val bp = Array(n) { DoubleArray(LED) }
            val hpg = Array(n) { Array(LED) { DoubleArray(ng) } }
        }

        /**
         * Добавляет в нормальные уравнения блок невязок [f], зависящий от светодиода [i] (-1 - ни от какого)
         * и общих параметров [idx]. Производные численные. [weight] - веса строк.
         */
        private fun add(n: Normal, i: Int, idx: IntArray, r: DoubleArray, weight: DoubleArray, f: (DoubleArray) -> Unit) {
            val eps = 1e-6
            val rows = r.size
            val tmp = DoubleArray(rows)
            val locals = if (i >= 0) LED else 0
            val vars = locals + idx.size
            val j = Array(vars) { DoubleArray(rows) }
            for (a in 0 until vars) {
                val arr = if (a < locals) p[i] else g
                val k = if (a < locals) a else idx[a - locals]
                val old = arr[k]
                arr[k] = old + eps
                f(tmp)
                arr[k] = old
                for (q in 0 until rows) j[a][q] = (tmp[q] - r[q]) / eps * weight[q]
            }
            for (a in 0 until vars) {
                var b0 = 0.0
                for (q in 0 until rows) b0 += j[a][q] * r[q] * weight[q]
                if (a < locals) n.bp[i][a] += b0 else n.bg[idx[a - locals]] += b0
                for (b in 0 until vars) {
                    var h = 0.0
                    for (q in 0 until rows) h += j[a][q] * j[b][q]
                    if (h == 0.0) continue
                    when {
                        a < locals && b < locals -> n.hpp[i][a][b] += h
                        a < locals -> n.hpg[i][a][idx[b - locals]] += h
                        b >= locals -> n.hgg[idx[a - locals]][idx[b - locals]] += h
                    }
                }
            }
        }

        private fun linearize(): Normal {
            val ng = g.size
            val n = Normal(obs.size, ng)
            val knots = IntArray(KNOTS) { knot0 + it }
            val r = DoubleArray(3)
            for (i in obs.indices) {
                if (obs[i].isEmpty()) continue
                for (o in obs[i]) {
                    reproject(o, g, p[i], r)
                    val w = 1 / sqrt(1 + (r[0] * r[0] + r[1] * r[1]) / (CAUCHY * CAUCHY))
                    val idx = intArrayOf(0) + IntArray(CAM) { 1 + o.view * CAM + it }
                    add(n, i, idx, r, doubleArrayOf(w, w, 1.0)) { reproject(o, g, p[i], it) }
                }
                val radius = { out: DoubleArray -> out[0] = (p[i][2] - profile(g, p[i][1])) / RADIUS_SIGMA }
                val d = DoubleArray(1).also(radius)
                add(n, i, knots, d, doubleArrayOf(1.0), radius)
            }
            val pr = priors(g)
            add(n, -1, IntArray(ng) { it }, pr, DoubleArray(pr.size) { 1.0 }) { priors(g).copyInto(it) }
            return n
        }

        fun solve(): Double {
            val ng = g.size
            var lambda = 1e-3
            var best = cost(g, p)
            for (iteration in 0 until ITERATIONS) {
                val n = linearize()
                var gain = -1.0
                while (gain < 0 && lambda < 1e8) {
                    val s = Array(ng) { n.hgg[it].copyOf() }
                    val rhs = DoubleArray(ng) { -n.bg[it] }
                    for (j in 0 until ng) s[j][j] += lambda * (n.hgg[j][j] + 1e-3)
                    val inv = Array(obs.size) { i ->
                        val a = Array(LED) { n.hpp[i][it].copyOf() }
                        for (d in 0 until LED) a[d][d] = a[d][d] * (1 + lambda) + 1e-6
                        invert3(a)
                    }
                    for (i in obs.indices) {
                        if (obs[i].isEmpty()) continue
                        for (a in 0 until LED) for (j in 0 until ng) {
                            var k = 0.0
                            for (b in 0 until LED) k += n.hpg[i][b][j] * inv[i][b][a]
                            if (k == 0.0) continue
                            rhs[j] += k * n.bp[i][a]
                            for (m in 0 until ng) s[j][m] -= k * n.hpg[i][a][m]
                        }
                    }
                    val dg = gauss(s, rhs)
                    val trialG = DoubleArray(ng) { g[it] + dg[it] }
                    val trialP = Array(obs.size) { i ->
                        val b = DoubleArray(LED) { a ->
                            var x = -n.bp[i][a]
                            for (j in 0 until ng) x -= n.hpg[i][a][j] * dg[j]
                            x
                        }
                        DoubleArray(LED) { a -> p[i][a] + (0 until LED).sumOf { inv[i][a][it] * b[it] } }
                    }
                    val c = cost(trialG, trialP)
                    if (c < best) {
                        gain = (best - c) / best
                        best = c
                        trialG.copyInto(g)
                        for (i in p.indices) trialP[i].copyInto(p[i])
                        lambda = max(lambda / 4, 1e-6)
                    } else {
                        lambda *= 8
                    }
                }
                if (gain < 1e-5) break
            }
            return best
        }

        /** Типичная ошибка проекции светодиода [i] (медиана по кадрам), в долях кадра. */
        fun error(i: Int): Double {
            val r = DoubleArray(3)
            val e = obs[i].map { reproject(it, g, p[i], r); hypot(r[0], r[1]) / it.w * PIXEL_SIGMA }.sorted()
            return e[(e.size - 1) / 2 + if (e.size == 2) 1 else 0]
        }
    }

    private fun invert3(m: Array<DoubleArray>): Array<DoubleArray> {
        val c = Array(3) { i ->
            DoubleArray(3) { j ->
                m[(j + 1) % 3][(i + 1) % 3] * m[(j + 2) % 3][(i + 2) % 3] -
                    m[(j + 1) % 3][(i + 2) % 3] * m[(j + 2) % 3][(i + 1) % 3]
            }
        }
        val det = m[0][0] * c[0][0] + m[0][1] * c[1][0] + m[0][2] * c[2][0]
        for (row in c) for (j in 0 until 3) row[j] /= det
        return c
    }

    private fun gauss(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        for (c in 0 until n) {
            var piv = c
            for (r in c + 1 until n) if (abs(a[r][c]) > abs(a[piv][c])) piv = r
            a[c] = a[piv].also { a[piv] = a[c] }
            b[c] = b[piv].also { b[piv] = b[c] }
            if (abs(a[c][c]) < 1e-12) a[c][c] = 1e-12
            for (r in c + 1 until n) {
                val f = a[r][c] / a[c][c]
                if (f == 0.0) continue
                for (k in c until n) a[r][k] -= f * a[c][k]
                b[r] -= f * b[c]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = b[r]
            for (k in r + 1 until n) s -= a[r][k] * x[k]
            x[r] = s / a[r][r]
        }
        return x
    }

    /**
     * Начальное приближение. [dir] = +-1 - ровный обход в эту сторону, 0 - камеры ставятся по общим светодиодам
     * (для любого порядка и числа ракурсов). [pitch] - начальный наклон телефона вниз.
     * null, если какой-то ракурс не связан с остальными.
     */
    private fun start(obs: Array<List<Obs>>, views: Int, dir: Int, pitch: Double): Model? {
        val all = obs.flatMap { it }
        val byView = (0 until views).map { k -> all.filter { it.view == k } }
        val mid = DoubleArray(views) { k ->
            val u = byView[k].map { it.u }.sorted()
            (u[u.size / 50] + u[u.size - 1 - u.size / 50]) / 2
        }
        val half = max((0 until views).maxOf { k -> byView[k].maxOf { abs(it.u - mid[k]) } }, 0.02)
        val meanV = DoubleArray(views) { k -> byView[k].sumOf { it.v } / byView[k].size }
        val bottom = all.maxOf { it.v }
        val top = all.minOf { it.v }
        // ёлка сужается кверху: грубая ширина на высоте точки
        val beta = { o: Obs ->
            val width = half * (0.2 + 0.8 * (o.v - top) / max(bottom - top, 1e-6))
            asin(((o.u - mid[o.view]) / (width + 0.03)).coerceIn(-1.0, 1.0))
        }
        val phi = DoubleArray(views) { dir * TWO_PI * it / views }
        val placed = BooleanArray(views)
        placed[0] = true

        fun place(k: Int, apply: Boolean): Int {
            var sx = 0.0
            var sy = 0.0
            var count = 0
            for (list in obs) {
                val mine = list.firstOrNull { it.view == k } ?: continue
                for (o in list) {
                    if (o.view == k || !placed[o.view]) continue
                    val d = phi[o.view] + beta(o) - beta(mine)
                    sx += cos(d)
                    sy += sin(d)
                    count++
                }
            }
            if (apply && dir == 0 && count >= MIN_SHARED) phi[k] = atan2(sy, sx)
            return count
        }
        repeat(views - 1) {
            val k = (0 until views).filter { !placed[it] }.maxByOrNull { place(it, false) }!!
            if (place(k, true) < MIN_SHARED) return null
            placed[k] = true
        }
        repeat(4) { for (k in 1 until views) place(k, true) }

        val m = Model(obs, views)
        m.g[0] = ln(FOCAL)
        for (k in 0 until views) {
            val c = 1 + k * CAM
            m.g[c] = phi[k]
            m.g[c + 2] = if (k == 0) 0.0 else tan(pitch)
            m.g[c + 3] = -atan(mid[k] / FOCAL)
            m.g[c + 4] = pitch
        }
        for (q in 0 until KNOTS) m.g[1 + views * CAM + q] = ln(TYPICAL_RADIUS)
        for (i in obs.indices) {
            val list = obs[i]
            if (list.isEmpty()) continue
            m.p[i][0] = atan2(list.sumOf { sin(phi[it.view] + beta(it)) }, list.sumOf { cos(phi[it.view] + beta(it)) })
            m.p[i][1] = list.sumOf { -(it.v - meanV[it.view]) / FOCAL } / list.size
            m.p[i][2] = ln(TYPICAL_RADIUS)
        }
        return m
    }

    /** null - сшить нельзя: меньше двух ракурсов с точками или у какого-то нет общих светодиодов с остальными. */
    fun merge(views: List<TreeView>, n: Int): TreeResult? {
        val obs = Array(n) { ArrayList<Obs>() }
        var count = 0
        for (v in views) {
            val pts = v.anchors.filter { it.led in 0 until n }.distinctBy { it.led }
            if (pts.size < MIN_POINTS) continue
            val side = max(v.width, v.height).toDouble()
            for (a in pts) {
                val doubt = a.kind == Anchor.DOUBTFUL
                obs[a.led].add(Obs(count, (a.x - 0.5) * v.width / side, (a.y - 0.5) * v.height / side, if (doubt) 0.4 else 1.0, doubt))
            }
            count++
        }
        if (count < 2) return null

        val all: Array<List<Obs>> = Array(n) { obs[it] }
        var model: Model? = null
        var best = Double.MAX_VALUE
        // у подбора есть ложные минимумы, поэтому несколько стартов и берётся лучший
        for (dir in intArrayOf(0, 1, -1)) for (pitch in doubleArrayOf(0.0, 0.4)) {
            val m = start(all, count, dir, pitch) ?: return null
            val c = m.solve()
            if (c < best) {
                best = c
                model = m
            }
        }
        return result(model ?: return null, count, n)
    }

    /**
     * Убирает из [idx] точки, выпрыгивающие из линии ленты (ложное срабатывание, принятое за светодиод): пока самая
     * далёкая от прямой между соседями дальше трёх обычных шагов. Возвращает убранные номера.
     */
    private fun removeSpikes(idx: MutableList<Int>, theta: DoubleArray, h: DoubleArray, r: DoubleArray): List<Int> {
        fun point(i: Int) = doubleArrayOf(r[i] * sin(theta[i]), r[i] * cos(theta[i]), h[i])
        fun distance(a: DoubleArray, b: DoubleArray) = sqrt((0 until 3).sumOf { (a[it] - b[it]) * (a[it] - b[it]) })
        val steps = idx.zipWithNext().filter { it.second - it.first == 1 }.map { distance(point(it.first), point(it.second)) }.sorted()
        if (steps.isEmpty()) return emptyList()
        val limit = 3 * steps[steps.size / 2]
        val removed = ArrayList<Int>()
        while (idx.size > 2) {
            var worst = -1
            var far = limit
            for (q in 1 until idx.size - 1) {
                val a = point(idx[q - 1])
                val b = point(idx[q + 1])
                val t = (idx[q] - idx[q - 1]).toDouble() / (idx[q + 1] - idx[q - 1])
                val d = distance(point(idx[q]), DoubleArray(3) { a[it] + (b[it] - a[it]) * t })
                if (d > far) {
                    far = d
                    worst = q
                }
            }
            if (worst < 0) break
            removed += idx.removeAt(worst)
        }
        return removed
    }

    private fun result(m: Model, views: Int, n: Int): TreeResult? {
        val theta = DoubleArray(n)
        val h = DoubleArray(n)
        val r = DoubleArray(n)
        val known = BooleanArray(n)
        var seen = 0
        var errorSum = 0.0
        for (i in 0 until n) {
            if (m.obs[i].isEmpty()) continue
            seen++
            val e = m.error(i)
            errorSum += min(e, 5 * BAD_ERROR)
            theta[i] = wrap2Pi(m.p[i][0])
            h[i] = m.p[i][1]
            r[i] = min(exp(m.p[i][2]), 1.5 * exp(m.profile(m.g, h[i])))
            // не сошедшиеся с кадрами не показываем где попало, а достраиваем по соседям
            known[i] = e <= BAD_ERROR && !m.obs[i].all { it.doubtful }
        }
        val idx = (0 until n).filter { known[it] }
        if (idx.size < 2) return null

        // Видимый одним ракурсом может быть и спереди, и за стволом. Выбираем сразу по всей ленте (динамическое
        // программирование): так, чтобы путь по светодиодам был самым коротким.
        val options = idx.map { i ->
            if (m.obs[i].size > 1) doubleArrayOf(theta[i])
            else doubleArrayOf(theta[i], wrap2Pi(2 * m.g[1 + m.obs[i][0].view * CAM] + PI - theta[i]))
        }
        val cost = options.map { DoubleArray(it.size) }
        val from = options.map { IntArray(it.size) }
        for (q in 1 until idx.size) {
            val i = idx[q]
            val j = idx[q - 1]
            for (a in options[q].indices) {
                val length = DoubleArray(options[q - 1].size) { b ->
                    val t = options[q][a]
                    val u = options[q - 1][b]
                    val dx = r[i] * sin(t) - r[j] * sin(u)
                    val dy = r[i] * cos(t) - r[j] * cos(u)
                    cost[q - 1][b] + sqrt(dx * dx + dy * dy + (h[i] - h[j]) * (h[i] - h[j])) / (i - j)
                }
                from[q][a] = length.indices.minByOrNull { length[it] }!!
                cost[q][a] = length[from[q][a]]
            }
        }
        var pick = cost.last().indices.minByOrNull { cost.last()[it] }!!
        for (q in idx.indices.reversed()) {
            theta[idx[q]] = options[q][pick]
            pick = from[q][pick]
        }

        removeSpikes(idx.toMutableList(), theta, h, r).forEach { known[it] = false }
        // соседи по проводу дальше шага - явная ошибка: такие точки достраиваются заново
        fun distance(a: Int, b: Int): Double {
            val x = r[a] * sin(theta[a]) - r[b] * sin(theta[b])
            val z = r[a] * cos(theta[a]) - r[b] * cos(theta[b])
            val y = h[a] - h[b]
            return sqrt(x * x + y * y + z * z)
        }
        StepCheck.outliers(idx.filter { known[it] }, ::distance).forEach { known[it] = false }
        val good = idx.filter { known[it] }

        // остальные: вдоль ленты по (азимут, высота); обычный шаг азимута подсказывает, сколько витков в пропуске
        val steps = good.zipWithNext().filter { it.second - it.first == 1 }.map { wrap(theta[it.second] - theta[it.first]) }.sorted()
        val step = if (steps.isEmpty()) 0.0 else steps[steps.size / 2]
        for (i in 0 until n) {
            if (known[i]) continue
            val a = good.lastOrNull { it < i }
            val b = good.firstOrNull { it > i }
            if (a == null || b == null) {
                val c = a ?: b!!
                theta[i] = wrap2Pi(theta[c] + step * (i - c))
                h[i] = h[c]
                r[i] = r[c]
            } else {
                val t = (i - a).toDouble() / (b - a)
                val expected = step * (b - a)
                theta[i] = wrap2Pi(theta[a] + (expected + wrap(theta[b] - theta[a] - expected)) * t)
                h[i] = h[a] + (h[b] - h[a]) * t
                r[i] = r[a] + (r[b] - r[a]) * t
            }
        }
        val kinds = IntArray(n) {
            if (known[it]) Anchor.DETECTED else if (m.obs[it].isEmpty()) Anchor.MANUAL else Anchor.DOUBTFUL
        }
        val report = TreeReport(
            ledCount = n,
            seen = seen,
            seenTwice = (0 until n).count { m.obs[it].size >= 2 },
            filled = n - seen,
            doubtful = kinds.count { it == Anchor.DOUBTFUL },
            usedViews = views,
            error = 1000 * errorSum / seen,
            viewAnglesDeg = (0 until views).map { Math.toDegrees(wrap2Pi(m.g[1 + it * CAM])) },
        )
        return TreeResult(theta, h, r, kinds, report)
    }

    /**
     * Плоская карта. [turnDeg] - для [TreeProjection.PROJECT] азимут передней стороны, для [TreeProjection.UNWRAP]
     * место шва развёртки. Большая сторона «фото» около 1024.
     */
    fun layout(res: TreeResult, mode: TreeProjection, turnDeg: Double, mirror: Boolean = false): TreeMap {
        val n = res.theta.size
        val turn = Math.toRadians(turnDeg)
        val rm = if (mode == TreeProjection.UNWRAP) res.r.average() else res.r.max()
        val xs = DoubleArray(n) {
            if (mode == TreeProjection.UNWRAP) wrap2Pi(res.theta[it] - turn) * rm else res.r[it] * sin(res.theta[it] - turn) + rm
        }
        val spanX = max(if (mode == TreeProjection.UNWRAP) TWO_PI * rm else 2 * rm, 1e-6)
        val hMin = res.h.min()
        val hMax = res.h.max()
        val spanY = max(hMax - hMin, 1e-6)
        val pad = 40.0
        val s = (1024 - 2 * pad) / max(spanX, spanY)
        val w = ceil(spanX * s + 2 * pad).toInt()
        val hgt = ceil(spanY * s + 2 * pad).toInt()
        return TreeMap(w, hgt, (0 until n).map {
            val x = ((pad + xs[it] * s) / w).toFloat()
            Anchor(it, if (mirror) 1 - x else x, ((pad + (hMax - res.h[it]) * s) / hgt).toFloat(), res.kinds[it])
        })
    }
}

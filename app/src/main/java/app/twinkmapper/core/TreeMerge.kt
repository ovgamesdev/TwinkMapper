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
 * Сшивает сканы ёлки с разных сторон. Подбирает одну общую модель: для каждой камеры угол, расстояние и положение
 * оси в кадре, общее фокусное расстояние, профиль радиуса ёлки по высоте и для каждого светодиода азимут и высоту.
 * Подбор - метод Левенберга-Марквардта по ошибке проекции в кадры; светодиоды исключаются из общей системы
 * (дополнение Шура), поэтому и 500 штук считаются быстро. Непрозрачная подложка учтена условием видимости:
 * камера видит только обращённую к ней сторону ёлки.
 */
object TreeMerge {
    private const val TWO_PI = 2 * PI
    private const val MIN_POINTS = 8
    private const val MIN_SHARED = 3
    private const val KNOTS = 5
    private const val VIEW_PARAMS = 4 // угол, ln расстояния, cx, cy
    private const val ROWS = 3
    private const val HUBER = 4.0
    private const val ITERATIONS = 60
    private const val BAD_ERROR = 12.0

    private class Obs(val view: Int, val x: Double, val y: Double, val w: Double, val doubtful: Boolean)

    private class Init(var cx: Double, var cy: Double, val r0: Double, val r1: Double) {
        var phi = 0.0
    }

    private fun wrap(a: Double): Double {
        var x = a % TWO_PI
        if (x > PI) x -= TWO_PI
        if (x < -PI) x += TWO_PI
        return x
    }

    private fun wrap2Pi(a: Double): Double = wrap(a).let { if (it < 0) it + TWO_PI else it }

    private class Model(val obs: Array<List<Obs>>, val views: Int, val f0: Double, val zLo: Double, val zHi: Double) {
        val g = DoubleArray(1 + views * VIEW_PARAMS + KNOTS) // ln f, камеры, ln радиусов в узлах
        val p = Array(obs.size) { DoubleArray(2) } // азимут, высота
        private val knot0 = 1 + views * VIEW_PARAMS

        fun radius(g: DoubleArray, z: Double): Double {
            val t = ((z - zLo) / (zHi - zLo) * (KNOTS - 1)).coerceIn(0.0, KNOTS - 1.0)
            val k = min(t.toInt(), KNOTS - 2)
            return exp(g[knot0 + k] * (1 - (t - k)) + g[knot0 + k + 1] * (t - k))
        }

        /** Невязки одной точки: по x и y (тысячные доли кадра) и штраф «эту сторону камера не видит». */
        private fun residual(o: Obs, g: DoubleArray, th: Double, z: Double, out: DoubleArray) {
            val base = 1 + o.view * VIEW_PARAMS
            val f = exp(g[0])
            val dist = exp(g[base + 1])
            val r = radius(g, z)
            val a = th - g[base]
            val depth = max(dist - r * cos(a), 0.2 * dist)
            out[0] = 1000 * o.w * (g[base + 2] + f * r * sin(a) / depth - o.x)
            out[1] = 1000 * o.w * (g[base + 3] - f * z / depth - o.y)
            out[2] = 30 * max(0.0, r / dist - cos(a))
        }

        /** Слабые ограничения на общие параметры: задают начало отсчёта и не дают им уплыть. */
        private fun priors(g: DoubleArray): DoubleArray {
            val out = ArrayList<Double>()
            out += 1000 * g[1]                       // угол первой камеры = 0
            out += 1000 * g[2]                       // расстояние первой камеры = 1
            for (v in 1 until views) out += 5 * g[1 + v * VIEW_PARAMS + 1]
            out += 4 * (g[0] - ln(f0))
            for (k in 1 until KNOTS - 1) out += 8 * (g[knot0 + k - 1] - 2 * g[knot0 + k] + g[knot0 + k + 1])
            return out.toDoubleArray()
        }

        private fun huber(e: Double): Double = if (e <= HUBER) e * e else 2 * HUBER * e - HUBER * HUBER

        private fun ledCost(i: Int, g: DoubleArray, th: Double, z: Double): Double {
            val res = DoubleArray(ROWS)
            var c = 0.0
            for (o in obs[i]) {
                residual(o, g, th, z, res)
                c += huber(hypot(res[0], res[1])) + res[2] * res[2]
            }
            return c
        }

        private fun cost(g: DoubleArray, p: Array<DoubleArray>): Double =
            obs.indices.sumOf { ledCost(it, g, p[it][0], p[it][1]) } + priors(g).sumOf { it * it }

        fun solve(): Double {
            val ng = g.size
            var lambda = 1e-3
            var best = cost(g, p)
            val eps = 1e-6
            for (iteration in 0 until ITERATIONS) {
                val hgg = Array(ng) { DoubleArray(ng) }
                val bg = DoubleArray(ng)
                val hpp = Array(obs.size) { DoubleArray(3) }
                val bp = Array(obs.size) { DoubleArray(2) }
                val hpg = Array(obs.size) { Array(2) { DoubleArray(ng) } }
                val r0 = DoubleArray(ROWS)
                val r1 = DoubleArray(ROWS)
                for (i in obs.indices) for (o in obs[i]) {
                    val th = p[i][0]
                    val z = p[i][1]
                    residual(o, g, th, z, r0)
                    val e = hypot(r0[0], r0[1])
                    val hw = if (e <= HUBER) 1.0 else sqrt(HUBER / e)
                    val jp = Array(2) { DoubleArray(ROWS) }
                    for (a in 0 until 2) {
                        residual(o, g, if (a == 0) th + eps else th, if (a == 1) z + eps else z, r1)
                        for (q in 0 until ROWS) jp[a][q] = (r1[q] - r0[q]) / eps
                    }
                    // от общих параметров точка зависит только через фокус, свою камеру и узлы радиуса
                    val base = 1 + o.view * VIEW_PARAMS
                    val idx = intArrayOf(0, base, base + 1, base + 2, base + 3) + IntArray(KNOTS) { knot0 + it }
                    val jg = Array(idx.size) { DoubleArray(ROWS) }
                    for ((a, j) in idx.withIndex()) {
                        val old = g[j]
                        g[j] = old + eps
                        residual(o, g, th, z, r1)
                        g[j] = old
                        for (q in 0 until ROWS) jg[a][q] = (r1[q] - r0[q]) / eps
                    }
                    for (q in 0 until ROWS) {
                        val w = if (q < 2) hw else 1.0
                        val res = r0[q] * w
                        val p0 = jp[0][q] * w
                        val p1 = jp[1][q] * w
                        hpp[i][0] += p0 * p0; hpp[i][1] += p0 * p1; hpp[i][2] += p1 * p1
                        bp[i][0] += p0 * res; bp[i][1] += p1 * res
                        for ((a, j) in idx.withIndex()) {
                            val x = jg[a][q] * w
                            if (x == 0.0) continue
                            bg[j] += x * res
                            hpg[i][0][j] += p0 * x
                            hpg[i][1][j] += p1 * x
                            for ((b, k) in idx.withIndex()) hgg[j][k] += x * jg[b][q] * w
                        }
                    }
                }
                val pr = priors(g)
                for (j in 0 until ng) {
                    val old = g[j]
                    g[j] = old + eps
                    val pj = priors(g)
                    g[j] = old
                    val dj = DoubleArray(pr.size) { (pj[it] - pr[it]) / eps }
                    for (q in pr.indices) {
                        if (dj[q] == 0.0) continue
                        bg[j] += dj[q] * pr[q]
                        for (k in 0 until ng) {
                            val old2 = g[k]
                            g[k] = old2 + eps
                            val d2 = (priors(g)[q] - pr[q]) / eps
                            g[k] = old2
                            hgg[j][k] += dj[q] * d2
                        }
                    }
                }

                var improved = false
                while (!improved && lambda < 1e8) {
                    val s = Array(ng) { hgg[it].copyOf() }
                    val rhs = DoubleArray(ng) { -bg[it] }
                    for (j in 0 until ng) s[j][j] += lambda * (hgg[j][j] + 1e-3)
                    val inv = Array(obs.size) { DoubleArray(3) }
                    for (i in obs.indices) {
                        if (obs[i].isEmpty()) continue
                        val a = hpp[i][0] * (1 + lambda) + 1e-6
                        val b = hpp[i][1]
                        val c = hpp[i][2] * (1 + lambda) + 1e-6
                        val det = a * c - b * b
                        inv[i][0] = c / det; inv[i][1] = -b / det; inv[i][2] = a / det
                        val u = hpg[i][0]
                        val v = hpg[i][1]
                        for (j in 0 until ng) {
                            val k0 = inv[i][0] * u[j] + inv[i][1] * v[j]
                            val k1 = inv[i][1] * u[j] + inv[i][2] * v[j]
                            if (k0 == 0.0 && k1 == 0.0) continue
                            rhs[j] += k0 * bp[i][0] + k1 * bp[i][1]
                            for (k in 0 until ng) s[j][k] -= k0 * u[k] + k1 * v[k]
                        }
                    }
                    val dg = gauss(s, rhs)
                    val ng2 = DoubleArray(ng) { g[it] + dg[it] }
                    val np = Array(obs.size) { i ->
                        var x = -bp[i][0]
                        var y = -bp[i][1]
                        for (j in 0 until ng) {
                            x -= hpg[i][0][j] * dg[j]
                            y -= hpg[i][1][j] * dg[j]
                        }
                        doubleArrayOf(
                            p[i][0] + inv[i][0] * x + inv[i][1] * y,
                            p[i][1] + inv[i][1] * x + inv[i][2] * y,
                        )
                    }
                    val c = cost(ng2, np)
                    if (c < best) {
                        improved = true
                        val gain = (best - c) / best
                        best = c
                        ng2.copyInto(g)
                        for (i in p.indices) np[i].copyInto(p[i])
                        lambda = max(lambda / 4, 1e-6)
                        if (gain < 1e-6) return best
                    } else {
                        lambda *= 8
                    }
                }
                if (!improved) break
            }
            return best
        }

        /** Средняя ошибка проекции светодиода [i] по всем его кадрам. */
        fun error(i: Int): Double {
            val res = DoubleArray(ROWS)
            return obs[i].sumOf { residual(it, g, p[i][0], p[i][1], res); hypot(res[0], res[1]) / it.w } / obs[i].size
        }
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

    /** Начальная ось и радиус (линейный по высоте кадра) по крайним точкам в горизонтальных полосах. */
    private fun envelope(x: DoubleArray, y: DoubleArray): Init? {
        val lo = y.min()
        val hi = y.max()
        if (hi - lo < 1e-6) return null
        val nb = (x.size / 8).coerceIn(2, 10)
        val bins = x.indices.groupBy { ((y[it] - lo) / (hi - lo) * nb).toInt().coerceAtMost(nb - 1) }
            .values.filter { it.size >= 3 }
        if (bins.isEmpty()) return null
        val mids = bins.map { b -> (b.minOf { x[it] } + b.maxOf { x[it] }) / 2 }
        val half = bins.map { b -> (b.maxOf { x[it] } - b.minOf { x[it] }) / 2 }
        val ys = bins.map { b -> b.sumOf { y[it] } / b.size }
        val my = ys.average()
        val mr = half.average()
        val vy = ys.sumOf { (it - my) * (it - my) }
        val r1 = if (vy > 1e-9) ys.indices.sumOf { (ys[it] - my) * (half[it] - mr) } / vy else 0.0
        return Init(mids.average(), y.average(), mr - r1 * my, r1)
    }

    /** Начальное приближение для фокуса [f]; null, если какой-то ракурс не связан с остальными общими светодиодами. */
    private fun start(obs: Array<List<Obs>>, init: List<Init>, f: Double, dir: Int): Model? {
        val views = init.size
        val cy = DoubleArray(views) { init[it].cy }
        val phi = DoubleArray(views)
        val half = { o: Obs -> max(init[o.view].r0 + init[o.view].r1 * o.y, 0.02) }
        val beta = { o: Obs -> asin(((o.x - init[o.view].cx) / half(o)).coerceIn(-1.0, 1.0)) }
        val height = { o: Obs -> (cy[o.view] - o.y) / f }
        val placed = BooleanArray(views)
        placed[0] = true

        // ставим камеру [k] по светодиодам, общим с уже поставленными; возвращает их число
        fun place(k: Int, apply: Boolean): Int {
            var sx = 0.0
            var sy = 0.0
            val dz = ArrayList<Double>()
            for (list in obs) {
                val mine = list.firstOrNull { it.view == k } ?: continue
                val others = list.filter { it.view != k && placed[it.view] }
                if (others.isEmpty()) continue
                for (o in others) {
                    val d = phi[o.view] + beta(o) - beta(mine)
                    sx += cos(d) * mine.w * o.w
                    sy += sin(d) * mine.w * o.w
                }
                dz += others.sumOf { height(it) } / others.size - height(mine)
            }
            if (apply && dz.size >= MIN_SHARED) {
                phi[k] = atan2(sy, sx)
                cy[k] += dz.sorted()[dz.size / 2] * f
            }
            return dz.size
        }
        repeat(views - 1) {
            val k = (0 until views).filter { !placed[it] }.maxByOrNull { place(it, false) }!!
            if (place(k, true) < MIN_SHARED) return null
            placed[k] = true
        }
        repeat(4) { for (k in 1 until views) place(k, true) }
        // при узком перекрытии подбор застревает в ложном минимуме, поэтому пробуем и ровный обход в обе стороны
        if (dir != 0) for (k in 0 until views) phi[k] = dir * TWO_PI * k / views

        val zs = obs.flatMap { list -> list.map(height) }
        val zLo = zs.min()
        val zHi = max(zs.max(), zLo + 1e-3)
        val m = Model(obs, views, f, zLo, zHi)
        m.g[0] = ln(f)
        for (k in 0 until views) {
            val base = 1 + k * VIEW_PARAMS
            m.g[base] = phi[k]
            m.g[base + 2] = init[k].cx
            m.g[base + 3] = cy[k]
        }
        for (q in 0 until KNOTS) {
            val z = zLo + (zHi - zLo) * q / (KNOTS - 1)
            val r = init.indices.sumOf { k -> max(init[k].r0 + init[k].r1 * (cy[k] - z * f), 0.02) } / views / f
            m.g[1 + views * VIEW_PARAMS + q] = ln(r)
        }
        for (i in obs.indices) {
            val list = obs[i]
            if (list.isEmpty()) continue
            m.p[i][0] = atan2(list.sumOf { sin(phi[it.view] + beta(it)) * it.w }, list.sumOf { cos(phi[it.view] + beta(it)) * it.w })
            m.p[i][1] = list.sumOf(height) / list.size
        }
        return m
    }

    /** null - сшить нельзя: меньше двух ракурсов с точками или у какого-то нет общих светодиодов с остальными. */
    fun merge(views: List<TreeView>, n: Int): TreeResult? {
        val obs = Array(n) { ArrayList<Obs>() }
        val init = ArrayList<Init>()
        for (v in views) {
            val pts = v.anchors.filter { it.led in 0 until n }.distinctBy { it.led }
            if (pts.size < MIN_POINTS) continue
            val side = max(v.width, v.height).toDouble()
            val x = DoubleArray(pts.size) { pts[it].x * v.width / side }
            val y = DoubleArray(pts.size) { pts[it].y * v.height / side }
            val e = envelope(x, y) ?: continue
            for ((q, a) in pts.withIndex()) {
                val doubt = a.kind == Anchor.DOUBTFUL
                obs[a.led].add(Obs(init.size, x[q], y[q], if (doubt) 0.4 else 1.0, doubt))
            }
            init += e
        }
        if (init.size < 2) return null

        val all: Array<List<Obs>> = Array(n) { obs[it] }
        var model: Model? = null
        var best = Double.MAX_VALUE
        for (f in doubleArrayOf(0.5, 0.75, 1.15)) for (dir in intArrayOf(0, 1, -1)) {
            val m = start(all, init, f, dir) ?: return null
            val c = m.solve()
            if (c < best) {
                best = c
                model = m
            }
        }
        return result(model!!, init.size, n)
    }

    private fun result(m: Model, views: Int, n: Int): TreeResult {
        val theta = DoubleArray(n)
        val h = DoubleArray(n)
        val kinds = IntArray(n) { Anchor.MANUAL }
        val known = (0 until n).filter { m.obs[it].isNotEmpty() }
        var doubtful = 0
        var errorSum = 0.0
        for (i in known) {
            theta[i] = wrap2Pi(m.p[i][0])
            h[i] = m.p[i][1]
            val e = m.error(i)
            errorSum += e
            val list = m.obs[i]
            val edge = list.size == 1 && cos(theta[i] - m.g[1 + list[0].view * VIEW_PARAMS]) < 0.25
            val bad = e > BAD_ERROR || edge || list.all { it.doubtful }
            kinds[i] = if (bad) Anchor.DOUBTFUL else Anchor.DETECTED
            if (bad) doubtful++
        }

        // не увиденные никем: вдоль ленты по (азимут, высота); обычный шаг азимута подсказывает, сколько витков в пропуске
        val steps = known.zipWithNext().filter { it.second - it.first == 1 }.map { wrap(theta[it.second] - theta[it.first]) }.sorted()
        val step = if (steps.isEmpty()) 0.0 else steps[steps.size / 2]
        for (i in 0 until n) {
            if (m.obs[i].isNotEmpty()) continue
            val a = known.lastOrNull { it < i }
            val b = known.firstOrNull { it > i }
            if (a == null || b == null) {
                val c = a ?: b!!
                theta[i] = wrap2Pi(theta[c] + step * (i - c))
                h[i] = h[c]
            } else {
                val t = (i - a).toDouble() / (b - a)
                val expected = step * (b - a)
                val diff = expected + wrap(theta[b] - theta[a] - expected)
                theta[i] = wrap2Pi(theta[a] + diff * t)
                h[i] = h[a] + (h[b] - h[a]) * t
            }
        }
        val report = TreeReport(
            ledCount = n,
            seen = known.size,
            seenTwice = known.count { m.obs[it].size >= 2 },
            filled = n - known.size,
            doubtful = doubtful,
            usedViews = views,
            error = errorSum / known.size,
            viewAnglesDeg = (0 until views).map { Math.toDegrees(wrap2Pi(m.g[1 + it * VIEW_PARAMS])) },
        )
        return TreeResult(theta, h, DoubleArray(n) { m.radius(m.g, h[it]) }, kinds, report)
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

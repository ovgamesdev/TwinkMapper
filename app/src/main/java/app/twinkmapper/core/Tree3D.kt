package app.twinkmapper.core

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3D-модель ёлки в будущих координатах ленты, все оси 0..255 с одним масштабом:
 * x - вправо, y - вверх, z - к зрителю (спереди больше). Ось ствола: x = z = 128.
 */
class Tree3D(val points: List<Point>) {
    data class Point(val x: Int, val y: Int, val z: Int, val doubtful: Boolean, val filled: Boolean = false)

    /** Точка на экране: смещение от центра ёлки (вправо, вниз) и глубина (больше - ближе). */
    class Screen(val x: Float, val y: Float, val depth: Float)

    /** Поворот вокруг ствола на [yaw], затем наклон к зрителю на [pitch] (радианы). Проекция без перспективы. */
    fun project(yaw: Float, pitch: Float, midY: Float = middle()): List<Screen> {
        return points.map {
            val x = it.x - 128f
            val y = it.y - midY
            val z = it.z - 128f
            val rx = x * cos(yaw) - z * sin(yaw)
            val rz = x * sin(yaw) + z * cos(yaw)
            Screen(rx, -(y * cos(pitch) - rz * sin(pitch)), y * sin(pitch) + rz * cos(pitch))
        }
    }

    fun middle(): Float = (points.maxOf { it.y } + points.minOf { it.y }) / 2f

    private fun replace(i: Int, p: Point) = Tree3D(points.mapIndexed { k, old -> if (k == i) p else old })

    private fun byteOf(v: Float) = v.roundToInt().coerceIn(0, 255)

    /** Сдвигает точку [i] в плоскости экрана: [du] вправо, [dv] вниз, в единицах модели. */
    fun move(i: Int, du: Float, dv: Float, yaw: Float, pitch: Float): Tree3D {
        val p = points[i]
        val rz = dv * sin(pitch)
        return replace(i, Point(
            byteOf(p.x + du * cos(yaw) + rz * sin(yaw)),
            byteOf(p.y - dv * cos(pitch)),
            byteOf(p.z - du * sin(yaw) + rz * cos(yaw)),
            false,
        ))
    }

    /** Ставит точку [i] по спирали между ближайшими несомнительными соседями; null - соседа с одной стороны нет. */
    fun between(i: Int): Tree3D? {
        val a = (i - 1 downTo 0).firstOrNull { !points[it].doubtful } ?: return null
        val b = (i + 1 until points.size).firstOrNull { !points[it].doubtful } ?: return null
        val t = (i - a).toFloat() / (b - a)
        fun angle(p: Point) = atan2(p.x - 127.5f, p.z - 127.5f)
        fun radius(p: Point) = hypot(p.x - 127.5f, p.z - 127.5f)
        val pa = points[a]
        val pb = points[b]
        var turn = angle(pb) - angle(pa)
        if (turn > PI) turn -= (2 * PI).toFloat()
        if (turn < -PI) turn += (2 * PI).toFloat()
        val th = angle(pa) + turn * t
        val r = radius(pa) + (radius(pb) - radius(pa)) * t
        return replace(i, Point(byteOf(127.5f + r * sin(th)), byteOf(pa.y + (pb.y - pa.y) * t), byteOf(127.5f + r * cos(th)), false))
    }

    /** Поворачивает модель вокруг ствола так, что вид под углом [yaw] становится передом. */
    fun turned(yaw: Float) = Tree3D(points.map {
        val x = it.x - 127.5f
        val z = it.z - 127.5f
        Point(byteOf(127.5f + x * cos(yaw) - z * sin(yaw)), it.y, byteOf(127.5f + x * sin(yaw) + z * cos(yaw)), it.doubtful, it.filled)
    })

    /** Номера i, у которых отрезок от i-1 длиннее, чем позволяет шаг ленты. */
    fun longLinks(): Set<Int> {
        val d = (1 until points.size).map {
            val a = points[it - 1]
            val b = points[it]
            val x = (a.x - b.x).toDouble()
            val y = (a.y - b.y).toDouble()
            val z = (a.z - b.z).toDouble()
            kotlin.math.sqrt(x * x + y * y + z * z)
        }
        val max = StepCheck.limit(d)
        return d.indices.filter { d[it] > max }.map { it + 1 }.toSet()
    }

    fun encode(): String = points.joinToString("\n") { "${it.x} ${it.y} ${it.z} ${if (it.doubtful) 1 else if (it.filled) 2 else 0}" }

    companion object {
        fun decode(text: String): Tree3D? {
            val points = text.lines().filter { it.isNotBlank() }.map { line ->
                val v = line.trim().split(' ').map { it.toIntOrNull() ?: return null }
                if (v.size != 4 || v.take(3).any { it !in 0..255 }) return null
                Point(v[0], v[1], v[2], v[3] == 1, v[3] == 2)
            }
            return if (points.isEmpty()) null else Tree3D(points)
        }

        /** [turnDeg] - азимут передней стороны, [mirror] - как в [TreeMerge.layout]. */
        fun from(res: TreeResult, turnDeg: Double, mirror: Boolean): Tree3D {
            val turn = Math.toRadians(turnDeg)
            val hMin = res.h.min()
            val k = 255.0 / max(max(res.h.max() - hMin, 2 * res.r.max()), 1e-6)
            fun byte(v: Double) = v.roundToInt().coerceIn(0, 255)
            return Tree3D(res.theta.indices.map {
                val side = res.r[it] * sin(res.theta[it] - turn) * if (mirror) -1 else 1
                Point(
                    byte(127.5 + side * k),
                    byte((res.h[it] - hMin) * k),
                    byte(127.5 + res.r[it] * cos(res.theta[it] - turn) * k),
                    res.kinds[it] == Anchor.DOUBTFUL,
                    res.kinds[it] == Anchor.MANUAL, // ни в одном ракурсе не виден: достроен
                )
            })
        }
    }
}

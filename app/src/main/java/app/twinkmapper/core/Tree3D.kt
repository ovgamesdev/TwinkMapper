package app.twinkmapper.core

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3D-модель ёлки в будущих координатах ленты, все оси 0..255 с одним масштабом:
 * x - вправо, y - вверх, z - к зрителю (спереди больше). Ось ствола: x = z = 128.
 */
class Tree3D(val points: List<Point>) {
    data class Point(val x: Int, val y: Int, val z: Int, val doubtful: Boolean)

    /** Точка на экране: смещение от центра ёлки (вправо, вниз) и глубина (больше - ближе). */
    class Screen(val x: Float, val y: Float, val depth: Float)

    /** Поворот вокруг ствола на [yaw], затем наклон к зрителю на [pitch] (радианы). Проекция без перспективы. */
    fun project(yaw: Float, pitch: Float): List<Screen> {
        val midY = (points.maxOf { it.y } + points.minOf { it.y }) / 2f
        return points.map {
            val x = it.x - 128f
            val y = it.y - midY
            val z = it.z - 128f
            val rx = x * cos(yaw) - z * sin(yaw)
            val rz = x * sin(yaw) + z * cos(yaw)
            Screen(rx, -(y * cos(pitch) - rz * sin(pitch)), y * sin(pitch) + rz * cos(pitch))
        }
    }

    fun encode(): String = points.joinToString("\n") { "${it.x} ${it.y} ${it.z} ${if (it.doubtful) 1 else 0}" }

    companion object {
        fun decode(text: String): Tree3D? {
            val points = text.lines().filter { it.isNotBlank() }.map { line ->
                val v = line.trim().split(' ').map { it.toIntOrNull() ?: return null }
                if (v.size != 4 || v.take(3).any { it !in 0..255 }) return null
                Point(v[0], v[1], v[2], v[3] == 1)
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
                )
            })
        }
    }
}

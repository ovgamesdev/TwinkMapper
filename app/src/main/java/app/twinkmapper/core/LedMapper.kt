package app.twinkmapper.core

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Опорная точка: светодиод с номером [led] стоит в (x, y). Единицы по обеим осям одинаковые.
 * [kind]: поставлена вручную, найдена сканом, найдена сканом, но сомнительная.
 */
data class Anchor(val led: Int, val x: Float, val y: Float, val kind: Int = MANUAL) {
    companion object {
        const val MANUAL = 0
        const val DETECTED = 1
        const val DOUBTFUL = 2
    }
}

data class Pt(val x: Float, val y: Float)

/** Координаты в формате прошивки: byte xy[LED_MAX][2]. */
data class DevPt(val x: Int, val y: Int)

object LedMapper {

    /**
     * Заданы ли первый и последний светодиоды (иначе края нечем определить).
     * [skipFirst]: первый светодиод отключён, точка №0 не требуется; его положение
     * берётся от ближайшей опорной точки (см. [interpolate]).
     */
    fun coversStrip(anchors: List<Anchor>, n: Int, skipFirst: Boolean = false): Boolean =
        n >= 1 && (skipFirst || anchors.any { it.led == 0 }) && anchors.any { it.led == n - 1 }

    /** Сколько опорных точек выйдет за пределы ленты (0 until [n]) после сдвига номеров на [delta]. */
    fun shiftLost(anchors: List<Anchor>, delta: Int, n: Int): Int =
        anchors.count { it.led in 0 until n && it.led + delta !in 0 until n }

    /**
     * Сдвигает номера всех точек на [delta] (положения на фото не меняются). Точки, оказавшиеся
     * за пределами ленты (0 until [n]), отбрасываются. Результат упорядочен по номеру.
     */
    fun shiftNumbers(anchors: List<Anchor>, delta: Int, n: Int): List<Anchor> =
        anchors.map { it.copy(led = it.led + delta) }.filter { it.led in 0 until n }.sortedBy { it.led }

    /** Сдвиг для сообщений: «+1», «−2», «0». */
    fun signed(delta: Int): String = when {
        delta > 0 -> "+$delta"
        delta < 0 -> "−${-delta}"
        else -> "0"
    }

    /**
     * Положения всех [n] светодиодов: линейная интерполяция между опорными точками.
     * Светодиоды вне диапазона опорных получают координаты ближайшей. null — опорных точек нет.
     */
    fun interpolate(anchors: List<Anchor>, n: Int): List<Pt>? {
        val a = anchors.filter { it.led in 0 until n }.distinctBy { it.led }.sortedBy { it.led }
        if (a.isEmpty()) return null
        val out = ArrayList<Pt>(n)
        var k = 0 // a[k] — последняя опорная с led <= i
        for (i in 0 until n) {
            while (k + 1 < a.size && a[k + 1].led <= i) k++
            val p = a[k]
            val q = a.getOrNull(k + 1)
            out += when {
                i <= a.first().led -> Pt(a.first().x, a.first().y)
                q == null -> Pt(p.x, p.y)
                else -> {
                    val t = (i - p.led).toFloat() / (q.led - p.led)
                    Pt(p.x + (q.x - p.x) * t, p.y + (q.y - p.y) * t)
                }
            }
        }
        return out
    }

    /**
     * Приводит координаты к байтам 0..255 с одним масштабом по обеим осям
     * (пропорции фото сохраняются, большая сторона занимает 0..255).
     * [flipY]: true — «вверх» на фото даёт большее значение Y.
     */
    fun toDevice(points: List<Pt>, flipY: Boolean = true): List<DevPt> {
        require(points.isNotEmpty())
        val minX = points.minOf { it.x }
        val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val span = max(maxX - minX, maxY - minY)
        val k = if (span > 0f) 255f / span else 0f
        val res = points.map { p ->
            val x = (p.x - minX) * k
            val y = if (flipY) (maxY - p.y) * k else (p.y - minY) * k
            DevPt(x.roundToInt().coerceIn(0, 255), y.roundToInt().coerceIn(0, 255))
        }.toMutableList()

        // Прошивка делит на высоту (mm.h = maxY - minY); при нуле она падает.
        if (res.all { it.y == res[0].y }) {
            val last = res.lastIndex
            res[last] = res[last].copy(y = if (res[last].y < 255) res[last].y + 1 else res[last].y - 1)
        }
        return res
    }
}

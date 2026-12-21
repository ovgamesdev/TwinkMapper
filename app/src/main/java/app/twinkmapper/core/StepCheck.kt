package app.twinkmapper.core

/**
 * Проверка по шагу ленты: соседи по проводу не бывают дальше шага. Шаг в единицах модели неизвестен,
 * поэтому предел - [FACTOR] медианных расстояний между соседними номерами.
 */
object StepCheck {
    private const val FACTOR = 2.5
    private const val MAX_RUN = 6 // столько номеров подряд считаем случайным выбросом

    fun limit(dist: List<Double>): Double =
        if (dist.isEmpty()) Double.MAX_VALUE else maxOf(dist.sorted()[dist.size / 2], 1e-9) * FACTOR

    /** Номера из [known] (по возрастанию), которые стоят не на своём месте; [distance] - между двумя номерами. */
    fun outliers(known: List<Int>, distance: (Int, Int) -> Double): Set<Int> {
        if (known.size < 4) return emptySet()
        val max = limit(known.zipWithNext().map { distance(it.first, it.second) / (it.second - it.first) })
        fun fits(a: Int, b: Int) = distance(known[a], known[b]) <= max * (known[b] - known[a])
        val bad = (0 until known.lastIndex).filter { !fits(it, it + 1) }
        val out = HashSet<Int>()
        // два разрыва рядом, а без куска между ними лента сходится
        bad.zipWithNext().forEach { (a, b) ->
            if (known[b] - known[a] <= MAX_RUN && fits(a, b + 1)) for (k in a + 1..b) out.add(known[k])
        }
        // одиночная точка на конце ленты
        if (0 in bad && 1 !in bad) out.add(known.first())
        if (known.lastIndex - 1 in bad && known.lastIndex - 2 !in bad) out.add(known.last())
        return out
    }
}

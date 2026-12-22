package app.twinkmapper.core

/**
 * Правка эффекта-генератора в редакторе: чистая логика без Android. Все операции возвращают новый корректный
 * эффект (позиции точек палитры строго возрастают, точек от 2 до [GenEngine.MAX_PTS], имя до 11 байт).
 */
object GenEditor {
    val TYPE_NAMES = listOf("Линия", "Волны", "Шум", "Плазма", "Искры")
    val SHAPE_NAMES = listOf("Пила", "Треугольник", "Синус")

    /** Бит «обратное направление» в [GenEffect.flags]. */
    const val FLAG_REVERSE = 4

    /** Ползунок параметра формы: [index] - номер в [GenEffect.p]. */
    class Param(val index: Int, val label: String, val min: Int = 0, val max: Int = 255)

    /** Ползунки формы для типа [type]; форма волны, направление и октавы шума задаются отдельно. */
    fun params(type: Int, mode: Int = 0): List<Param> = when (type) {
        GenEngine.LINE -> listOfNotNull(lineParamLabel(mode)?.let { Param(0, it) })
        GenEngine.RADIAL -> listOf(Param(0, "Центр X"), Param(1, "Центр Y"))
        GenEngine.NOISE -> listOf(Param(1, "Контраст, %", 20, 255))
        GenEngine.PLASMA -> listOf(Param(0, "Частота по X"), Param(1, "Частота по Y"), Param(2, "Частота от центра"))
        GenEngine.SPARKS -> listOf(Param(0, "Плотность"), Param(1, "Сдвиг цвета"), Param(2, "Затухание"))
        else -> emptyList()
    }

    /** Подпись параметра линии в режиме [mode]; null - режим его не использует. */
    fun lineParamLabel(mode: Int): String? = when (mode) {
        0 -> "Угол (0-255 = 0-360°)"
        8 -> "Закрутка"
        32 -> "Наклон"
        else -> null
    }

    /** Есть ли у эффекта форма волны: «Кольца», «Разрез» и «Снег» её не используют. */
    fun hasShape(type: Int, mode: Int = 0) =
        type == GenEngine.RADIAL || (type == GenEngine.LINE && (mode == 0 || mode == 8))

    /** Есть ли у типа направление. */
    fun hasDirection(type: Int) = type == GenEngine.LINE || type == GenEngine.RADIAL

    /** Параметры формы по умолчанию для типа. */
    fun defaultParams(type: Int): IntArray = when (type) {
        GenEngine.LINE -> intArrayOf(40, 0, 0)
        GenEngine.RADIAL -> intArrayOf(128, 128, 0)
        GenEngine.NOISE -> intArrayOf(1, 100, 0)
        GenEngine.PLASMA -> intArrayOf(60, 25, 130)
        GenEngine.SPARKS -> intArrayOf(120, 0, 60)
        else -> intArrayOf(0, 0, 0)
    }

    /** Контраст шума: 0 в p1 прошивка читает как 100 %. */
    fun noiseContrast(e: GenEffect): Int = if (e.p[1] == 0) 100 else e.p[1]

    fun withParam(e: GenEffect, index: Int, value: Int): GenEffect =
        e.copy(p = e.p.copyOf().also { it[index] = value.coerceIn(0, 255) })

    fun withType(e: GenEffect, type: Int): GenEffect =
        if (type == e.type) e else e.copy(type = type, p = defaultParams(type), flags = 0)

    /** Режимы линии для ёлки: биты [GenEffect.flags] и подписи. */
    val LINE_MODES = listOf(0 to "Обычная", 8 to "Вокруг оси", 16 to "Кольца", 32 to "Разрез", 64 to "Снег")
    private const val MODE_MASK = 8 or 16 or 32 or 64

    fun lineMode(e: GenEffect): Int = e.flags and MODE_MASK

    fun withLineMode(e: GenEffect, mode: Int): GenEffect = e.copy(flags = (e.flags and MODE_MASK.inv()) or mode)

    fun withShape(e: GenEffect, shape: Int): GenEffect = e.copy(flags = (e.flags and 3.inv()) or shape.coerceIn(0, 2))

    fun withReverse(e: GenEffect, on: Boolean): GenEffect =
        e.copy(flags = if (on) e.flags or FLAG_REVERSE else e.flags and FLAG_REVERSE.inv())

    /** Имя помещается в 11 байт UTF-8 (последний байт - завершающий ноль). */
    fun nameFits(name: String): Boolean = name.toByteArray(Charsets.UTF_8).size <= GenEngine.NAME_LEN - 1

    /** Эффект можно записывать на ленту: он корректен и у него есть имя. */
    fun canSave(e: GenEffect): Boolean = e.isValid() && e.name.isNotBlank()

    /** Новый эффект: пример с именем «Effect N», где N - первый свободный номер среди [taken]. */
    fun newEffect(taken: Collection<String>): GenEffect {
        var n = 1
        while ("Effect $n" in taken) n++
        return GenExamples.all[0].copy(name = "Effect $n")
    }

    // ---------- палитра ----------

    /**
     * Меняет точку [i]: позиция зажимается между соседями, чтобы порядок не нарушался.
     * Цвет задаётся по каналам; null оставляет канал как был.
     */
    fun setPoint(e: GenEffect, i: Int, pos: Int? = null, r: Int? = null, g: Int? = null, b: Int? = null): GenEffect {
        val pts = e.points
        val old = pts[i]
        val lo = if (i == 0) 0 else pts[i - 1].pos + 1
        val hi = if (i == pts.lastIndex) 255 else pts[i + 1].pos - 1
        val np = GenPoint(
            (pos ?: old.pos).coerceIn(lo, maxOf(lo, hi)),
            (r ?: old.r).coerceIn(0, 255),
            (g ?: old.g).coerceIn(0, 255),
            (b ?: old.b).coerceIn(0, 255),
        )
        return e.copy(points = pts.toMutableList().also { it[i] = np })
    }

    /**
     * Добавляет точку посередине самого широкого промежутка, цвет - среднее соседей.
     * Возвращает эффект и номер новой точки; null, если точек уже [GenEngine.MAX_PTS] или промежутков нет.
     */
    fun addPoint(e: GenEffect): Pair<GenEffect, Int>? {
        val pts = e.points
        if (pts.size >= GenEngine.MAX_PTS) return null
        val k = (0 until pts.lastIndex).maxByOrNull { pts[it + 1].pos - pts[it].pos } ?: return null
        val a = pts[k]
        val b = pts[k + 1]
        if (b.pos - a.pos < 2) return null
        val np = GenPoint((a.pos + b.pos) / 2, (a.r + b.r) / 2, (a.g + b.g) / 2, (a.b + b.b) / 2)
        return e.copy(points = pts.toMutableList().also { it.add(k + 1, np) }) to (k + 1)
    }

    /** Убирает точку [i]; null, если останется меньше двух. */
    fun removePoint(e: GenEffect, i: Int): GenEffect? =
        if (e.points.size <= 2) null else e.copy(points = e.points.toMutableList().also { it.removeAt(i) })

    /** Палитра встроенного эффекта (номер палитры 0..10) в виде [GenEngine.MAX_PTS] равноотстоящих точек. */
    fun withBuiltinPalette(e: GenEffect, palette: Int): GenEffect {
        val n = GenEngine.MAX_PTS
        val pts = (0 until n).map { k ->
            val pos = k * 255 / (n - 1)
            val c = EffectPalettes.color(palette, pos)
            GenPoint(pos, (c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)
        }
        return e.copy(points = pts)
    }
}

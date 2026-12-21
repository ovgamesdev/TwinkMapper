package app.twinkmapper.core

/**
 * Последнее, что лента рассказала об эффектах: показывается сразу, пока ответы ленты ещё в пути.
 * [slots] null - своих эффектов у прошивки нет или они ещё не читались.
 */
data class EffectsCache(
    val index: Int = 0,
    val params: Map<Int, EffectParams> = emptyMap(),
    val globals: GlobalEffectParams? = null,
    val genVersion: Int = 0,
    val slots: List<GenEffect?>? = null,
) {
    fun encode(): String = buildString {
        appendLine("i $index")
        globals?.let {
            val fav = it.favorites?.joinToString(",", prefix = "f") ?: "-"
            appendLine("g ${it.version} ${it.scaleGradient} ${it.scaleNoise} ${it.speed} $fav")
        }
        params.forEach { (i, p) -> appendLine("e $i ${bit(p.favorite)} ${p.scale} ${p.speed} ${bit(p.ownScale)} ${bit(p.ownSpeed)}") }
        slots?.let { list ->
            appendLine("u $genVersion ${list.size}")
            list.forEachIndexed { i, e -> if (e != null && e.isValid()) appendLine("s $i ${bit(e.fav)} ${GenShare.encode(e)}") }
        }
    }

    companion object {
        private fun bit(b: Boolean) = if (b) 1 else 0

        /** Испорченные строки пропускаются: кэш не должен мешать запуску. */
        fun decode(text: String?): EffectsCache {
            var index = 0
            var globals: GlobalEffectParams? = null
            var version = 0
            var slots: MutableList<GenEffect?>? = null
            val params = LinkedHashMap<Int, EffectParams>()
            text?.lineSequence()?.forEach { line ->
                runCatching {
                    val a = line.trim().split(' ')
                    fun n(i: Int) = a[i].toInt()
                    when (a[0]) {
                        "i" -> index = n(1)
                        "g" -> globals = GlobalEffectParams(
                            n(1), n(2), n(3), n(4),
                            if (a[5] == "-") null else a[5].drop(1).split(',').filter { it.isNotEmpty() }.map { it.toInt() }.toSet(),
                        )
                        "e" -> params[n(1)] = EffectParams(n(2) == 1, n(3), n(4), n(5) == 1, n(6) == 1)
                        "u" -> {
                            version = n(1)
                            slots = MutableList(n(2).coerceIn(0, 64)) { null }
                        }
                        "s" -> slots?.set(n(1), GenShare.decode(a[3])?.let { withFav(it, n(2) == 1) })
                    }
                }
            }
            return EffectsCache(index, params, globals, version, slots)
        }

        private fun withFav(e: GenEffect, fav: Boolean) =
            GenEffect(e.type, e.p, e.flags, e.points, e.name, fav, e.scale, e.speed)
    }
}

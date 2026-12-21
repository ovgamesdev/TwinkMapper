package app.twinkmapper.core

/**
 * Последнее, что лента рассказала о себе: показывается сразу, пока ответы ленты ещё в пути.
 * [slots] null - своих эффектов у прошивки нет или они ещё не читались.
 * [config] - питание, яркость, таймер и автосмена; [scheduleStatus] и [rules] - расписание (null - прошивка без него).
 */
data class EffectsCache(
    val index: Int = 0,
    val params: Map<Int, EffectParams> = emptyMap(),
    val globals: GlobalEffectParams? = null,
    val genVersion: Int = 0,
    val slots: List<GenEffect?>? = null,
    val config: DeviceConfig? = null,
    val scheduleStatus: ScheduleStatus? = null,
    val rules: List<ScheduleRule>? = null,
) {
    fun encode(): String = buildString {
        appendLine("i $index")
        globals?.let {
            val fav = it.favorites?.joinToString(",", prefix = "f") ?: "-"
            appendLine("g ${it.version} ${it.scaleGradient} ${it.scaleNoise} ${it.speed} $fav")
        }
        config?.let {
            appendLine("c ${it.ledCount} ${bit(it.power)} ${it.bright} ${bit(it.autoSwitch)} ${bit(it.random)} ${it.periodMin} ${bit(it.offTimer)} ${it.offMinutes}")
        }
        if (scheduleStatus != null && rules != null) {
            val s = scheduleStatus
            appendLine("t ${s.timeSource} ${s.hour} ${s.minute} ${s.weekday} ${s.tzMinutes} ${s.ruleCount} ${s.version} ${rules.size}")
            rules.forEachIndexed { i, r -> appendLine("r $i ${r.days} ${r.onMin} ${r.offMin} ${bit(r.enabled)}") }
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
            var config: DeviceConfig? = null
            var status: ScheduleStatus? = null
            var ruleTotal = -1
            val ruleMap = HashMap<Int, ScheduleRule>()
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
                        "c" -> config = DeviceConfig(n(1), n(2) == 1, n(3), n(4) == 1, n(5) == 1, n(6), n(7) == 1, n(8))
                        "t" -> {
                            status = ScheduleStatus(n(1), n(2), n(3), n(4), n(5), n(6), n(7))
                            ruleTotal = n(8)
                        }
                        "r" -> ruleMap[n(1)] = ScheduleRule(n(2), n(3), n(4), n(5) == 1)
                        "e" -> params[n(1)] = EffectParams(n(2) == 1, n(3), n(4), n(5) == 1, n(6) == 1)
                        "u" -> {
                            version = n(1)
                            slots = MutableList(n(2).coerceIn(0, 64)) { null }
                        }
                        "s" -> slots?.set(n(1), GenShare.decode(a[3])?.let { withFav(it, n(2) == 1) })
                    }
                }
            }
            // правила нужны целиком: половина расписания хуже, чем никакого
            val st = status
            val whole = st != null && ruleTotal == ruleMap.size && (0 until ruleTotal).all { it in ruleMap }
            val rules = if (whole) (0 until ruleTotal).map { ruleMap.getValue(it) } else null
            return EffectsCache(index, params, globals, version, slots, config, if (whole) st else null, rules)
        }

        private fun withFav(e: GenEffect, fav: Boolean) =
            GenEffect(e.type, e.p, e.flags, e.points, e.name, fav, e.scale, e.speed)
    }
}

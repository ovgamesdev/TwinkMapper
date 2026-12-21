package app.twinkmapper.core

/** Итог копирования эффектов на другую ленту. */
data class GenCopyResult(val copied: Int, val duplicates: Int, val noRoom: Int, val failed: Int)

/**
 * Перенос эффектов-генераторов с одной ленты на другую: что куда записать. Чистая логика без сети.
 * Эффекты ложатся в свободные слоты целевой ленты, занятые слоты не трогаются.
 */
object GenTransfer {
    /** [assignments] - пары (слот целевой ленты, эффект); [duplicates] - уже есть на ленте; [noRoom] - не хватило слотов. */
    class Plan(val assignments: List<Pair<Int, GenEffect>>, val duplicates: Int, val noRoom: Int)

    /** Тот же эффект: всё одинаково, кроме отметки «избранный». */
    fun same(a: GenEffect, b: GenEffect): Boolean = a.copy(fav = true) == b.copy(fav = true)

    /**
     * Раскладывает [effects] по свободным слотам [target] (null - слот свободен), по порядку.
     * Эффект, который на ленте уже есть (или повторяется в самом списке), пропускается.
     */
    fun plan(effects: List<GenEffect>, target: List<GenEffect?>): Plan {
        val slots = target.toMutableList()
        val assignments = ArrayList<Pair<Int, GenEffect>>()
        var duplicates = 0
        var noRoom = 0
        for (e in effects) {
            if (slots.any { it != null && same(it, e) }) {
                duplicates++
                continue
            }
            val free = slots.indexOfFirst { it == null }
            if (free < 0) {
                noRoom++
                continue
            }
            slots[free] = e
            assignments += free to e
        }
        return Plan(assignments, duplicates, noRoom)
    }

    /** Текст итога для сообщения. */
    fun summary(stripName: String, r: GenCopyResult): String {
        if (r.copied == 0 && r.failed == 0 && r.noRoom == 0) {
            return if (r.duplicates > 0) "На ленте «$stripName» эти эффекты уже есть" else "Нечего копировать"
        }
        val parts = ArrayList<String>()
        parts += "на ленту «$stripName» скопировано: ${r.copied}"
        if (r.duplicates > 0) parts += "уже были: ${r.duplicates}"
        if (r.noRoom > 0) parts += "не хватило свободных слотов: ${r.noRoom}"
        if (r.failed > 0) parts += "не записалось: ${r.failed} (проверьте связь и повторите)"
        return parts.joinToString("; ").replaceFirstChar { it.uppercase() }
    }
}

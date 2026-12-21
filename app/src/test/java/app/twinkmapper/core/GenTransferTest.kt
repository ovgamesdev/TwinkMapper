package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GenTransferTest {
    private val a = GenExamples.all[0]
    private val b = GenExamples.all[1]
    private val c = GenExamples.all[2]

    @Test fun fillsFreeSlotsInOrder() {
        val plan = GenTransfer.plan(listOf(a, b, c), listOf(null, c.copy(name = "Other"), null, null))
        assertEquals(listOf(0 to a, 2 to b, 3 to c), plan.assignments)
        assertEquals(0, plan.duplicates)
        assertEquals(0, plan.noRoom)
    }

    @Test fun skipsEffectsAlreadyOnTarget() {
        // совпадает всё, кроме отметки «избранный»: это тот же эффект
        val target = listOf(a.copy(fav = false), null, null)
        val plan = GenTransfer.plan(listOf(a, b), target)
        assertEquals(listOf(1 to b), plan.assignments)
        assertEquals(1, plan.duplicates)
        // другое имя или параметры - другой эффект
        assertEquals(1, GenTransfer.plan(listOf(a.copy(name = "Copy")), target).assignments.size)
        assertEquals(1, GenTransfer.plan(listOf(a.copy(scale = a.scale + 1)), target).assignments.size)
    }

    @Test fun repeatsInsideListAreCopiedOnce() {
        val plan = GenTransfer.plan(listOf(a, a.copy(fav = false), b), listOf(null, null, null))
        assertEquals(listOf(0 to a, 1 to b), plan.assignments)
        assertEquals(1, plan.duplicates)
    }

    @Test fun countsEffectsThatDoNotFit() {
        val plan = GenTransfer.plan(listOf(a, b, c), listOf(b.copy(name = "x"), c.copy(name = "y"), null))
        assertEquals(listOf(2 to a), plan.assignments)
        assertEquals(2, plan.noRoom)
        // на целевой ленте все слоты заняты
        val full = GenTransfer.plan(listOf(a), listOf(b.copy(name = "x")))
        assertTrue(full.assignments.isEmpty())
        assertEquals(1, full.noRoom)
    }

    @Test fun emptyInputs() {
        assertTrue(GenTransfer.plan(emptyList(), listOf(null)).assignments.isEmpty())
        assertTrue(GenTransfer.plan(listOf(a), emptyList()).assignments.isEmpty())
    }

    @Test fun summaryTexts() {
        assertEquals("На ленту «Кухня» скопировано: 3", GenTransfer.summary("Кухня", GenCopyResult(3, 0, 0, 0)))
        assertEquals(
            "На ленту «Кухня» скопировано: 2; уже были: 1; не хватило свободных слотов: 4; не записалось: 1 (проверьте связь и повторите)",
            GenTransfer.summary("Кухня", GenCopyResult(2, 1, 4, 1)),
        )
        assertEquals("На ленте «Кухня» эти эффекты уже есть", GenTransfer.summary("Кухня", GenCopyResult(0, 2, 0, 0)))
        assertEquals("Нечего копировать", GenTransfer.summary("Кухня", GenCopyResult(0, 0, 0, 0)))
        assertEquals("На ленту «Кухня» скопировано: 0; не хватило свободных слотов: 1", GenTransfer.summary("Кухня", GenCopyResult(0, 0, 1, 0)))
    }
}

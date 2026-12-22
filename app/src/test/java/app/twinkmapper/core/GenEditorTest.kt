package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenEditorTest {
    private val base = GenExamples.all[0]

    @Test fun typeChangeResetsShape() {
        val e = GenEditor.withType(GenEditor.withShape(GenEditor.withReverse(base, true), 2), GenEngine.PLASMA)
        assertEquals(GenEngine.PLASMA, e.type)
        assertEquals(0, e.flags)
        assertEquals(GenEditor.defaultParams(GenEngine.PLASMA).toList(), e.p.toList())
        assertEquals(base.points, e.points)
        assertTrue(e.isValid())
        // тот же тип ничего не сбрасывает
        assertEquals(base, GenEditor.withType(base, base.type))
    }

    @Test fun everyTypeIsValidWithDefaults() {
        for (t in 0 until GenEngine.TYPES) {
            val e = GenEditor.withType(base, t)
            assertTrue("тип $t", e.isValid())
            for (p in GenEditor.params(t)) assertTrue(p.index in 0..2 && p.min < p.max)
        }
    }

    @Test fun shapeAndReverseFlags() {
        var e = GenEditor.withShape(base, 2)
        assertEquals(2, e.flags and 3)
        e = GenEditor.withReverse(e, true)
        assertEquals(6, e.flags)
        e = GenEditor.withShape(e, 1)
        assertEquals(5, e.flags)
        e = GenEditor.withReverse(e, false)
        assertEquals(1, e.flags)
    }

    @Test fun paramsAreClamped() {
        assertEquals(255, GenEditor.withParam(base, 0, 999).p[0])
        assertEquals(0, GenEditor.withParam(base, 0, -5).p[0])
        assertEquals(100, GenEditor.noiseContrast(base.copy(p = intArrayOf(1, 0, 0))))
        assertEquals(180, GenEditor.noiseContrast(base.copy(p = intArrayOf(1, 180, 0))))
    }

    @Test fun nameLimits() {
        assertTrue(GenEditor.nameFits("Rainbow1234"))      // 11 байт
        assertFalse(GenEditor.nameFits("Rainbow12345"))    // 12 байт
        assertTrue(GenEditor.nameFits("Зима"))
        assertFalse(GenEditor.nameFits("Северное"))        // 16 байт
        assertFalse(GenEditor.canSave(base.copy(name = "  ")))
        assertTrue(GenEditor.canSave(base))
        assertEquals("Effect 1", GenEditor.newEffect(emptyList()).name)
        assertEquals("Effect 3", GenEditor.newEffect(listOf("Effect 1", "Effect 2")).name)
        assertEquals("Effect 2", GenEditor.newEffect(listOf("Effect 1", "Effect 3")).name)
    }

    @Test fun setPointKeepsOrder() {
        val pts = base.points
        // позиция зажимается между соседями
        val e = GenEditor.setPoint(base, 1, pos = 0)
        assertEquals(pts[0].pos + 1, e.points[1].pos)
        val e2 = GenEditor.setPoint(base, 1, pos = 255)
        assertEquals(pts[2].pos - 1, e2.points[1].pos)
        assertTrue(e2.isValid())
        // у крайних точек границы 0 и 255
        assertEquals(0, GenEditor.setPoint(base, 0, pos = -4).points[0].pos)
        assertEquals(255, GenEditor.setPoint(base, pts.lastIndex, pos = 900).points.last().pos)
        // цвет по каналам
        val c = GenEditor.setPoint(base, 2, r = 300, g = -1)
        assertEquals(255, c.points[2].r)
        assertEquals(0, c.points[2].g)
        assertEquals(pts[2].b, c.points[2].b)
    }

    @Test fun addAndRemovePoints() {
        val two = GenEditor.withBuiltinPalette(base, 0).copy(points = listOf(GenPoint(0, 0, 0, 0), GenPoint(200, 100, 200, 50)))
        val (added, at) = GenEditor.addPoint(two)!!
        assertEquals(1, at)
        assertEquals(GenPoint(100, 50, 100, 25), added.points[1])
        assertTrue(added.isValid())
        // до восьми точек, дальше отказ
        var e = two
        while (e.points.size < GenEngine.MAX_PTS) e = GenEditor.addPoint(e)!!.first
        assertTrue(e.isValid())
        assertNull(GenEditor.addPoint(e))
        // удаление до двух точек
        while (e.points.size > 2) e = GenEditor.removePoint(e, 1)!!
        assertNull(GenEditor.removePoint(e, 0))
        assertTrue(e.isValid())
        // вставить некуда: соседние позиции
        val tight = base.copy(points = listOf(GenPoint(10, 0, 0, 0), GenPoint(11, 1, 1, 1)))
        assertNull(GenEditor.addPoint(tight))
    }

    @Test fun builtinPalette() {
        for (pal in 0 until 11) {
            val e = GenEditor.withBuiltinPalette(base, pal)
            assertEquals(GenEngine.MAX_PTS, e.points.size)
            assertTrue("палитра $pal", e.isValid())
            assertEquals(0, e.points.first().pos)
            assertEquals(255, e.points.last().pos)
            val c = EffectPalettes.color(pal, 0)
            assertEquals(GenPoint(0, (c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF), e.points[0])
        }
    }

    @Test fun equalsAndCopy() {
        val c = base.copy()
        assertEquals(base, c)
        assertEquals(base.hashCode(), c.hashCode())
        assertTrue(base != base.copy(scale = base.scale + 1))
        assertTrue(base != GenEditor.withParam(base, 0, base.p[0] + 1))
        // копия не делит массив параметров с оригиналом
        val before = base.p[0]
        GenEditor.withParam(base, 0, 7)
        assertEquals(before, base.p[0])
        assertNotNull(GenEffect.fromBytes(c.toBytes()))
    }

    @Test fun colorAtReadsPalette() {
        val pal = GenEngine.buildPalette(base)
        assertEquals(pal[0], GenEngine.colorAt(pal, 0))
        assertEquals(pal[5], GenEngine.colorAt(pal, 80))   // 80 = слот 5 без смешивания
        assertEquals(GenEngine.colorAt(pal, 3), GenEngine.colorAt(pal, 3 + 256))
    }

    @Test
    fun lineModesShowOnlyWorkingControls() {
        assertTrue(GenEditor.params(GenEngine.LINE, 16).isEmpty())   // кольца
        assertTrue(GenEditor.params(GenEngine.LINE, 64).isEmpty())   // снег
        assertEquals("Наклон", GenEditor.params(GenEngine.LINE, 32).single().label)
        assertEquals("Закрутка", GenEditor.params(GenEngine.LINE, 8).single().label)
        for (mode in listOf(16, 32, 64)) assertFalse(GenEditor.hasShape(GenEngine.LINE, mode))
        assertTrue(GenEditor.hasShape(GenEngine.LINE, 8))
        assertTrue(GenEditor.hasDirection(GenEngine.LINE))
    }
}

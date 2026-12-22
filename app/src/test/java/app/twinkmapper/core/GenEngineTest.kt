package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenEngineTest {
    private class Case(val name: String, val layout: Int, val scale: Int, val phase: Int, val effect: ByteArray, val rgb: List<Int>)

    private val layouts = HashMap<Int, Pair<IntArray, IntArray>>()
    private val cases = ArrayList<Case>()

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    init {
        // эталонные кадры считает прошивочный gen.h на ПК (scripts/gen_golden.sh), шум - настоящий inoise8 из FastLED
        val lines = javaClass.getResourceAsStream("/gen_golden.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() }
        assertEquals("GEN-GOLDEN 1", lines[0])
        var i = 1
        while (i < lines.size) {
            val t = lines[i].split(' ')
            if (t[0] == "L") {
                val n = t[2].toInt()
                layouts[t[1].toInt()] = IntArray(n) { t[3 + it * 2].toInt() } to IntArray(n) { t[4 + it * 2].toInt() }
                i++
            } else {
                val o = lines[i + 1].split(' ').drop(1).map { it.toInt(16) }
                cases += Case(t[1], t[2].toInt(), t[3].toInt(), t[4].toInt(), hex(t[5]), o)
                i += 2
            }
        }
    }

    @Test fun goldenFramesMatchFirmware() {
        assertTrue("эталонных случаев мало: ${cases.size}", cases.size >= 50)
        for (c in cases) {
            val e = GenEffect.fromBytes(c.effect)
            assertNotNull("эффект ${c.name} разбирается", e)
            val (xs, ys) = layouts.getValue(c.layout)
            val out = IntArray(xs.size)
            GenRenderer(e!!).render(PreviewLayout(xs, ys), c.scale, c.phase, out)
            for (k in out.indices) {
                assertEquals("${c.name}: светодиод $k", c.rgb[k], out[k] and 0xFFFFFF)
                assertEquals(0xFF, out[k] ushr 24)
            }
        }
    }

    @Test fun bytesRoundTrip() {
        for (c in cases) {
            val e = GenEffect.fromBytes(c.effect)!!
            assertArrayEquals(c.name, c.effect, e.toBytes())
        }
        for (e in GenExamples.all) assertArrayEquals(e.toBytes(), GenEffect.fromBytes(e.toBytes())!!.toBytes())
    }

    @Test fun validation() {
        val good = GenExamples.all[0]
        assertTrue(good.isValid())
        val raw = good.toBytes()
        assertEquals(GenEngine.EFFECT_SIZE, raw.size)
        assertNull("не тот размер", GenEffect.fromBytes(raw.copyOf(10)))
        assertNull("неизвестный тип", GenEffect.fromBytes(raw.copyOf().also { it[0] = 255.toByte() }))
        assertNull("мало точек", GenEffect.fromBytes(raw.copyOf().also { it[5] = 1 }))
        assertNull("много точек", GenEffect.fromBytes(raw.copyOf().also { it[5] = 9 }))
        assertNull("имя без нуля", GenEffect.fromBytes(raw.copyOf().also { it[49] = 65 }))
        // позиции точек должны строго возрастать
        assertNull(GenEffect.fromBytes(raw.copyOf().also { it[6 + 4] = it[6] }))
        assertFalse(GenEffect(GenEngine.LINE, intArrayOf(0, 0, 0), 0, good.points, "очень длинное имя").isValid())
    }

    @Test fun nameKeepsUtf8() {
        val e = GenEffect(GenEngine.LINE, intArrayOf(0, 0, 0), 0, GenExamples.all[0].points, "Зима")
        assertEquals("Зима", GenEffect.fromBytes(e.toBytes())!!.name)
    }

    @Test fun palette() {
        val e = GenEffect(GenEngine.LINE, intArrayOf(0, 0, 0), 0, listOf(GenPoint(0, 0, 0, 0), GenPoint(255, 255, 255, 255)), "Gray")
        val pal = GenEngine.buildPalette(e)
        assertEquals(0x000000, pal[0])
        assertEquals(0xF0F0F0, pal[15])        // последний слот стоит в позиции 240
        assertTrue("палитра растёт", (0 until 15).all { (pal[it] and 0xFF) < (pal[it + 1] and 0xFF) })
        // до первой точки и после последней цвет держится
        val e2 = GenEffect(GenEngine.LINE, intArrayOf(0, 0, 0), 0, listOf(GenPoint(100, 10, 20, 30), GenPoint(150, 40, 50, 60)), "Edge")
        val p2 = GenEngine.buildPalette(e2)
        assertEquals(0x0A141E, p2[0])
        assertEquals(0x28323C, p2[15])
    }

    @Test fun examplesRender() {
        val layout = PreviewLayout.grid(10, 7)
        val a = IntArray(layout.size)
        val b = IntArray(layout.size)
        for (e in GenExamples.all) {
            assertTrue(e.name, e.isValid())
            val r = GenRenderer(e)
            r.render(layout, e.scale, 0, a)
            r.render(layout, e.scale, 5000, b)
            assertTrue("${e.name} не одноцветный", a.toSet().size > 3)
            assertTrue("${e.name} двигается", !a.contentEquals(b))
        }
    }

    @Test
    fun sliceDoesNotStickNearTheTrunk() {
        val e = GenEffect(GenEngine.LINE, intArrayOf(0, 0, 0), 32, listOf(GenPoint(0, 255, 255, 255), GenPoint(255, 255, 255, 255)), "Slice")
        val pal = GenEngine.buildPalette(e)
        for (x in 124..132) for (z in 124..132) {
            val ang = (kotlin.math.atan2(z - 127.5, x - 127.5) * 40.7437 + 256).toInt() and 0xFF
            val lit = (0 until 256).count { GenEngine.pixel(e, pal, 50, it, 0, x, 250, z, ang) and 0xFFFFFF != 0 }
            assertTrue("x=$x z=$z горит $lit из 256", lit in 1..200)
        }
    }
}

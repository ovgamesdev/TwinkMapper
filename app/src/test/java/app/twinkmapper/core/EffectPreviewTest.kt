package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectPreviewTest {
    /** Значения получены от настоящего inoise8 из FastLED (lib/FastLED/src/noise.cpp), x, y, z, результат. */
    private val noiseRef = listOf(
        intArrayOf(6428, 7290, 3138, 100),
        intArrayOf(35090, 63409, 51785, 190),
        intArrayOf(62107, 24727, 39428, 176),
        intArrayOf(4148, 5092, 27073, 138),
        intArrayOf(16200, 56288, 6512, 126),
        intArrayOf(54742, 32753, 41775, 166),
        intArrayOf(6099, 2138, 25012, 124),
        intArrayOf(59463, 17122, 64271, 164),
        intArrayOf(35715, 23947, 57776, 106),
        intArrayOf(507, 6548, 18848, 168),
        intArrayOf(49809, 53089, 29018, 56),
        intArrayOf(43880, 44825, 22469, 122),
        intArrayOf(5514, 7689, 24605, 126),
        intArrayOf(13804, 31255, 64742, 126),
        intArrayOf(53680, 11992, 38965, 138),
        intArrayOf(1956, 5926, 30159, 138),
        intArrayOf(600, 50726, 61203, 176),
        intArrayOf(28757, 30772, 60559, 168),
        intArrayOf(5964, 6700, 64190, 138),
        intArrayOf(65350, 24803, 26970, 168),
        intArrayOf(16425, 63212, 1071, 144),
        intArrayOf(4642, 2025, 42087, 72),
        intArrayOf(46273, 2824, 61106, 76),
        intArrayOf(5337, 30062, 28881, 74),
    )

    @Test fun noiseMatchesFastLed() {
        for (r in noiseRef) assertEquals("inoise8(${r[0]}, ${r[1]}, ${r[2]})", r[3], FastNoise.inoise8(r[0], r[1], r[2]))
    }

    @Test fun palettes() {
        val opaque = 0xFF000000.toInt()
        assertEquals(opaque or 0x5500AB, EffectPalettes.color(0, 0))          // Party, первая запись
        assertEquals(opaque or (120 shl 16), EffectPalettes.color(3, 0))       // Sunset, первая запись
        assertEquals(opaque or (179 shl 16) or (22 shl 8), EffectPalettes.color(3, 16))
        // между записями цвет смешивается линейно
        val mid = EffectPalettes.color(1, 8)
        assertNotEquals(EffectPalettes.color(1, 0), mid)
        assertNotEquals(EffectPalettes.color(1, 16), mid)
    }

    @Test fun phase() {
        assertEquals(2, EffectCatalog.phaseStep(150))
        assertEquals(-2, EffectCatalog.phaseStep(100))
        assertEquals(0, EffectCatalog.phaseStep(125)) // как в C: деление с отсечением к нулю
        assertEquals(1, EffectCatalog.advance(0xFFFF, 150))
        assertEquals(0xFFFF - 1, EffectCatalog.advance(0, 100))
    }

    @Test fun noiseContrast() {
        val layout = PreviewLayout.grid(6, 6)
        val plain = IntArray(layout.size)
        val boosted = IntArray(layout.size)
        EffectCatalog.renderer(14).render(layout, 80, 400, plain)
        EffectCatalog.renderer(14, 300).render(layout, 80, 400, boosted)
        assertTrue(EffectCatalog.isNoise(14) && !EffectCatalog.isNoise(3))
        assertTrue("контраст меняет картинку шума", !plain.contentEquals(boosted))
        // градиенты контраст не трогает
        EffectCatalog.renderer(3).render(layout, 50, 400, plain)
        EffectCatalog.renderer(3, 300).render(layout, 50, 400, boosted)
        assertArrayEquals(plain, boosted)
    }

    @Test fun renderers() {
        val layout = PreviewLayout.grid(8, 8)
        assertEquals(64, layout.size)
        val a = IntArray(layout.size)
        val b = IntArray(layout.size)
        for (i in 0 until GtEffects.COUNT) {
            EffectCatalog.renderer(i).render(layout, 50, 100, a)
            assertTrue("эффект $i даёт цвета", a.all { it ushr 24 == 0xFF })
        }
        // и градиент, и шум двигаются со временем
        for (i in intArrayOf(0, 3, 11, 14)) {
            EffectCatalog.renderer(i).render(layout, 50, 0, a)
            EffectCatalog.renderer(i).render(layout, 50, 3000, b)
            assertTrue("эффект $i меняется", !a.contentEquals(b))
        }
        // один и тот же кадр считается одинаково
        EffectCatalog.renderer(12).render(layout, 80, 777, a)
        EffectCatalog.renderer(12).render(layout, 80, 777, b)
        assertArrayEquals(a, b)
    }
}

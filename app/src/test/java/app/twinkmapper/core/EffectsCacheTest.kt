package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EffectsCacheTest {
    @Test
    fun roundTrip() {
        val c = EffectsCache(
            index = 3,
            params = mapOf(3 to EffectParams(true, 10, 200, ownScale = true)),
            globals = GlobalEffectParams(2, 50, 60, 150, setOf(1, 3)),
        )
        assertEquals(c, EffectsCache.decode(c.encode()))
    }

    @Test
    fun brokenTextIsIgnored() {
        val c = EffectsCache.decode("мусор\ne 1 x\ni 5")
        assertEquals(5, c.index)
        assertNull(c.globals)
        assertEquals(0, c.params.size)
    }
}

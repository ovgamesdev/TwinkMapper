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
    fun configAndScheduleRoundTrip() {
        val c = EffectsCache(
            index = 1,
            config = DeviceConfig(120, true, 200, autoSwitch = false, random = true, periodMin = 3, offTimer = true, offMinutes = 45),
            scheduleStatus = ScheduleStatus(1, 18, 30, 2, 300, 2, 1),
            rules = listOf(ScheduleRule(0x7F, 18 * 60, 23 * 60, true), ScheduleRule(0, 0, 0, false)),
        )
        assertEquals(c, EffectsCache.decode(c.encode()))
    }

    @Test
    fun incompleteScheduleIsDropped() {
        val text = "t 1 18 30 2 300 2 1 2\nr 0 127 1080 1380 1"   // второго правила нет
        val c = EffectsCache.decode(text)
        assertNull(c.scheduleStatus)
        assertNull(c.rules)
    }

    @Test
    fun brokenTextIsIgnored() {
        val c = EffectsCache.decode("мусор\ne 1 x\ni 5")
        assertEquals(5, c.index)
        assertNull(c.globals)
        assertEquals(0, c.params.size)
    }
}

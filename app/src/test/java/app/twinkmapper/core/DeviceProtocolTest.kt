package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Команды и ответы вкладок «Лента» и «Эффекты» (формат по parsing.ino). */
class DeviceProtocolTest {

    private fun gt(vararg b: Int) = byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), *b.map { it.toByte() }.toByteArray())

    @Test fun commands() {
        assertArrayEquals(gt(0), GtProtocol.discover())
        assertArrayEquals(gt(2, 1, 1), GtProtocol.setPower(true))
        assertArrayEquals(gt(2, 1, 0), GtProtocol.setPower(false))
        assertArrayEquals(gt(2, 2, 255), GtProtocol.setBrightness(300))
        assertArrayEquals(gt(2, 3, 1), GtProtocol.setAutoSwitch(true))
        assertArrayEquals(gt(2, 4, 1), GtProtocol.setRandomSwitch(true))
        assertArrayEquals(gt(2, 5, 1), GtProtocol.setSwitchPeriod(0))
        assertArrayEquals(gt(2, 5, 10), GtProtocol.setSwitchPeriod(99))
        assertArrayEquals(gt(2, 6), GtProtocol.nextEffect())
        assertArrayEquals(gt(2, 7, 1), GtProtocol.setOffTimerEnabled(true))
        assertArrayEquals(gt(2, 8, 240), GtProtocol.setOffTimerMinutes(500))
    }

    @Test fun effectCommands() {
        assertArrayEquals(gt(4, 0, 5), GtProtocol.selectEffect(5))
        assertArrayEquals(gt(4, 0, 21), GtProtocol.selectEffect(99))
        assertArrayEquals(gt(4, 1, 1), GtProtocol.setFavorite(true))
        assertArrayEquals(gt(4, 2, 7), GtProtocol.setScale(7))
        assertArrayEquals(gt(4, 3, 255), GtProtocol.setSpeed(1000))
    }

    @Test fun configReply() {
        val r = gt(1, 1, 23, 1, 200, 0, 1, 5, 0, 30)
        assertEquals(DeviceConfig(123, true, 200, false, true, 5, false, 30), GtProtocol.parseConfig(r, r.size))
        assertNull(GtProtocol.parseConfig(r, 11))
        assertNull(GtProtocol.parseConfig(gt(3, 4, 1, 1, 1, 1, 1, 1, 1, 1), 12))
    }

    @Test fun effectReply() {
        val r = gt(4, 1, 200, 50)
        assertEquals(EffectParams(true, 200, 50), GtProtocol.parseEffect(r, r.size))
        assertNull(GtProtocol.parseEffect(gt(1, 1, 200, 50), 6))
    }

    @Test fun discoveryReply() {
        assertTrue(GtProtocol.parseDiscoveryReply(gt(0, 77), 4))
        assertFalse(GtProtocol.parseDiscoveryReply(gt(1, 77), 4))
    }

    @Test fun effectNames() {
        assertEquals(22, GtEffects.COUNT)
        assertEquals("0. Party_grad", GtEffects.label(0))
        assertEquals("11. Party_noise", GtEffects.label(11))
        assertEquals("21. RedWhite_noise", GtEffects.label(21))
    }
}

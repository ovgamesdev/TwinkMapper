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
        assertArrayEquals(gt(4, 10, 5), GtProtocol.viewEffect(5))
        assertArrayEquals(gt(4, 10, 21), GtProtocol.viewEffect(99))
        assertArrayEquals(gt(4, 0, 21), GtProtocol.selectEffect(99))
        assertArrayEquals(gt(4, 1, 1), GtProtocol.setFavorite(true))
        assertArrayEquals(gt(4, 2, 7), GtProtocol.setScale(7))
        assertArrayEquals(gt(4, 3, 255), GtProtocol.setSpeed(1000))
    }

    @Test fun configReply() {
        val r = gt(1, 1, 23, 1, 200, 0, 1, 5, 0, 30)
        assertEquals(DeviceConfig(123, true, 200, false, true, 5, false, 30), GtProtocol.parseConfig(r, r.size))
        assertNull(GtProtocol.parseConfig(r, 11))
        // новая прошивка добавляет 11-м байтом текущий эффект
        val r2 = gt(1, 1, 23, 1, 200, 0, 1, 5, 0, 30, 7)
        assertEquals(7, GtProtocol.parseConfig(r2, r2.size)!!.currentEffect)
        assertNull(GtProtocol.parseConfig(gt(1, 1, 23, 1, 200, 0, 1, 5, 0, 30, 99), 13)!!.currentEffect)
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

    @Test fun identityReply() {
        // старая прошивка: только последний октет IP, остальное неизвестно
        val old = GtProtocol.parseIdentity(gt(0, 77), 4)!!
        assertEquals(Identity(77, null, null), old)
        assertNull(old.disableFirst)

        // новая: октет, номер чипа (4 байта, старший первым) и возможности
        val r = gt(0, 77, 0x00, 0x12, 0xAB, 0xCD, 1)
        val id = GtProtocol.parseIdentity(r, r.size)!!
        assertEquals(0x0012ABCDL, id.chipId)
        assertEquals(true, id.disableFirst)

        val r2 = gt(0, 5, 0xFF, 0xFF, 0xFF, 0xFF, 0)
        val id2 = GtProtocol.parseIdentity(r2, r2.size)!!
        assertEquals(0xFFFFFFFFL, id2.chipId) // без знакового переполнения
        assertEquals(false, id2.disableFirst)

        assertNull(GtProtocol.parseIdentity(gt(1, 77), 4))
        assertNull(GtProtocol.parseIdentity(gt(0), 3))
    }

    @Test fun scheduleCommands() {
        assertArrayEquals(gt(5, 0), GtProtocol.scheduleStatusQuery())
        assertArrayEquals(gt(5, 2, 3), GtProtocol.readRule(3))
        // старшие байты берутся сдвигами, число — любое правдоподобное время
        val ep = 1797768000L
        assertArrayEquals(
            gt(5, 1, (ep shr 24).toInt() and 0xFF, (ep shr 16).toInt() and 0xFF, (ep shr 8).toInt() and 0xFF, ep.toInt() and 0xFF, 20, 1),
            GtProtocol.setTime(ep, 300, true),
        )
        assertArrayEquals(gt(5, 1, 0, 0, 0, 1, -12, 0), GtProtocol.setTime(1, -180, false))
        assertArrayEquals(
            gt(5, 3, 2, 0x1F, 22, 30, 6, 0, 1),
            GtProtocol.writeRule(2, ScheduleRule(0x1F, 22 * 60 + 30, 6 * 60, true)),
        )
        // лишние биты дней отбрасываются
        assertArrayEquals(gt(5, 3, 0, 0x7F, 0, 0, 0, 0, 0), GtProtocol.writeRule(0, ScheduleRule(0xFF, 0, 0, false)))
    }

    @Test fun scheduleReplies() {
        // источник 2 (телефон), 21:34, четверг (3), пояс +5 (20 шагов), 4 правила, версия 1
        val st = gt(5, 0, 2, 21, 34, 3, 20, 4, 1)
        assertEquals(ScheduleStatus(2, 21, 34, 3, 300, 4, 1), GtProtocol.parseScheduleStatus(st, st.size))
        // отрицательный пояс: -3:30 = -14 шагов
        val neg = gt(5, 0, 1, 0, 5, 6, -14, 4, 1)
        assertEquals(-210, GtProtocol.parseScheduleStatus(neg, neg.size)!!.tzMinutes)
        assertNull(GtProtocol.parseScheduleStatus(st, 10))
        val rule = gt(5, 2, 1, 0x1F, 22, 30, 6, 0, 1)
        assertEquals(1 to ScheduleRule(0x1F, 22 * 60 + 30, 6 * 60, true), GtProtocol.parseRule(rule, rule.size))
        // ответы разных подкоманд не путаются
        assertNull(GtProtocol.parseRule(st, st.size))
        assertNull(GtProtocol.parseScheduleStatus(rule, rule.size))
    }

    @Test fun effectNames() {
        assertEquals(22, GtEffects.COUNT)
        assertEquals("0. Party_grad", GtEffects.label(0))
        assertEquals("11. Party_noise", GtEffects.label(11))
        assertEquals("21. RedWhite_noise", GtEffects.label(21))
    }
}

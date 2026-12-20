package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Список лент: опознание по номеру чипа, смена IP, переход со старой прошивки на новую, имена. */
class StripBookTest {

    private fun ident(chip: Long?, caps: Int? = null, octet: Int = 10) = Identity(octet, chip, caps)

    @Test fun ids() {
        assertEquals("gt:0012abcd", StripBook.idOf(ident(0x12ABCDL), "192.168.0.5"))
        assertEquals("gt:ffffffff", StripBook.idOf(ident(0xFFFFFFFFL), "192.168.0.5"))
        assertEquals("ip:192.168.0.5", StripBook.idOf(ident(null), "192.168.0.5"))
        assertEquals("ip:192.168.0.5", StripBook.idOf(null, "192.168.0.5"))
    }

    @Test fun names() {
        assertEquals("Лента 1", StripBook.nextName(emptyList()))
        val a = Strip("a", "Лента 1", "1.1.1.1")
        val c = Strip("c", "Лента 3", "1.1.1.3")
        assertEquals("Лента 2", StripBook.nextName(listOf(a, c))) // свободный номер, не «количество + 1»
        assertEquals("Гостиная", StripBook.cleanName("  Гостиная ", "Лента 1"))
        assertEquals("Лента 1", StripBook.cleanName("   ", "Лента 1"))
        assertEquals(24, StripBook.cleanName("x".repeat(100), "Лента 1").length)
    }

    @Test fun newStripIsAdded() {
        val r = StripBook.upsert(emptyList(), "192.168.0.155", ident(0x1L, caps = 1))
        assertTrue(r.added)
        assertEquals("gt:00000001", r.id)
        val s = r.strips.single()
        assertEquals("Лента 1", s.name)
        assertEquals("192.168.0.155", s.host)
        assertEquals(true, s.firmwareSkipFirst)
        assertTrue(s.skipFirst)
        assertTrue(s.skipFirstFromFirmware)
    }

    @Test fun knownStripKeepsNameAndFollowsNewIp() {
        val first = StripBook.upsert(emptyList(), "192.168.0.155", ident(0x1L, caps = 0)).strips
        val renamed = first.map { it.copy(name = "Гостиная") }
        val r = StripBook.upsert(renamed, "192.168.0.201", ident(0x1L, caps = 0)) // роутер выдал другой адрес
        assertFalse(r.added)
        assertEquals(1, r.strips.size)
        assertEquals("Гостиная", r.strips[0].name)
        assertEquals("192.168.0.201", r.strips[0].host)
    }

    @Test fun twoStripsStaySeparate() {
        var list = StripBook.upsert(emptyList(), "192.168.0.155", ident(0x1L)).strips
        list = StripBook.upsert(list, "192.168.0.213", ident(0x2L)).strips
        assertEquals(listOf("Лента 1", "Лента 2"), list.map { it.name })
        assertEquals(listOf("192.168.0.155", "192.168.0.213"), list.map { it.host })
    }

    @Test fun legacyStripBecomesChipStripWithoutLosingName() {
        val legacy = listOf(Strip("ip:192.168.0.155", "Окно", "192.168.0.155", manualSkipFirst = true))
        val r = StripBook.upsert(legacy, "192.168.0.155", ident(0xABL, caps = 0))
        assertFalse(r.added)
        assertEquals("ip:192.168.0.155", r.rekeyedFrom)
        assertEquals("gt:000000ab", r.id)
        val s = r.strips.single()
        assertEquals("Окно", s.name)
        assertEquals(false, s.firmwareSkipFirst)
        assertFalse(s.skipFirst) // прошивка сказала «нет»: ручная отметка больше не действует
    }

    @Test fun oldFirmwareMatchesByIpAndKeepsManualFlag() {
        val legacy = listOf(Strip("ip:192.168.0.155", "Окно", "192.168.0.155", manualSkipFirst = true))
        val r = StripBook.upsert(legacy, "192.168.0.155", ident(null))
        assertFalse(r.added)
        assertNull(r.rekeyedFrom)
        assertNull(r.strips.single().firmwareSkipFirst)
        assertTrue(r.strips.single().skipFirst)
    }

    @Test fun unknownCapsDoNotEraseKnownFirmwareFlag() {
        val s = listOf(Strip("gt:00000001", "A", "1.1.1.1", firmwareSkipFirst = true))
        val r = StripBook.upsert(s, "1.1.1.1", ident(0x1L, caps = null))
        assertEquals(true, r.strips.single().firmwareSkipFirst)
    }

    @Test fun firmwareFlagWinsOverManual() {
        assertTrue(Strip("x", "n", "h", firmwareSkipFirst = true, manualSkipFirst = false).skipFirst)
        assertFalse(Strip("x", "n", "h", firmwareSkipFirst = false, manualSkipFirst = true).skipFirst)
        assertTrue(Strip("x", "n", "h", firmwareSkipFirst = null, manualSkipFirst = true).skipFirst)
    }

    @Test fun pickAfterRemove() {
        val l = listOf(Strip("a", "A", "1"), Strip("b", "B", "2"), Strip("c", "C", "3"))
        assertEquals("c", StripBook.pickAfterRemove(l, "b"))
        assertEquals("b", StripBook.pickAfterRemove(l, "c"))
        assertEquals("b", StripBook.pickAfterRemove(l, "a"))
        assertNull(StripBook.pickAfterRemove(l.take(1), "a"))
    }

    @Test fun mapSummary() {
        assertTrue(MapSummary(10, 10, false).complete)
        assertFalse(MapSummary(9, 10, true).complete)
        assertFalse(MapSummary(0, 0, false).complete)
    }
}

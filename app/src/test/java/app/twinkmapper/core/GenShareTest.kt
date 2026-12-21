package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenShareTest {
    private fun same(a: GenEffect, b: GenEffect) = a.copy(fav = true) == b.copy(fav = true)

    @Test fun roundTrip() {
        for (e in GenExamples.all) {
            val s = GenShare.encode(e)
            assertTrue(s.startsWith("GTFX1:"))
            assertTrue("строка короткая: ${s.length}", s.length <= 80)
            val back = GenShare.decode(s)
            assertNotNull(e.name, back)
            assertTrue(e.name, same(e, back!!))
            assertTrue("избранное при вставке включено", back.fav)
        }
    }

    @Test fun longestEffect() {
        val e = GenEditor.withBuiltinPalette(GenExamples.all[2], 3).copy(name = "Rainbow1234", p = intArrayOf(255, 255, 255))
        val s = GenShare.encode(e)
        assertTrue("строка: ${s.length}", s.length <= 80)
        assertTrue(same(e, GenShare.decode(s)!!))
    }

    @Test fun utf8Name() {
        val e = GenExamples.all[0].copy(name = "Зима")
        assertEquals("Зима", GenShare.decode(GenShare.encode(e))!!.name)
    }

    @Test fun foundAmongText() {
        val e = GenExamples.all[3]
        val text = GenShare.shareText(e)
        assertTrue(text.contains(e.name))
        assertTrue(same(e, GenShare.decode(text)!!))
        assertTrue(same(e, GenShare.decode("  привет!\n\n${GenShare.encode(e)}.\nпока")!!))
        assertTrue(same(e, GenShare.decode("${GenShare.encode(e)}\r\n")!!))
    }

    @Test fun garbageIsRejected() {
        val s = GenShare.encode(GenExamples.all[1])
        assertNull(GenShare.decode(""))
        assertNull(GenShare.decode("привет"))
        assertNull(GenShare.decode("GTFX1:"))
        assertNull(GenShare.decode("GTFX1:%%%"))
        assertNull(GenShare.decode("GTFX2:" + s.removePrefix("GTFX1:")))
        // обрезанная и дописанная строка
        assertNull(GenShare.decode(s.dropLast(4)))
        assertNull(GenShare.decode(s + "AAAA"))
        // испорченный символ в середине ломает контрольную сумму
        val mid = s.length / 2
        val flipped = s.substring(0, mid) + (if (s[mid] == 'A') 'B' else 'A') + s.substring(mid + 1)
        assertNull(GenShare.decode(flipped))
    }

    @Test fun invalidEffectWithGoodCrcIsRejected() {
        // правильная сумма, но точки палитры не по порядку: движок такой эффект не примет
        val e = GenExamples.all[0]
        val good = GenShare.encode(e)
        val raw = java.util.Base64.getUrlDecoder().decode(good.removePrefix("GTFX1:"))
        raw[8 + 4] = raw[8]   // позиция второй точки = позиции первой
        raw[raw.size - 1] = GenEngine.crc8(raw, 0, raw.size - 1).toByte()
        val bad = "GTFX1:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        assertNull(GenShare.decode(bad))
    }
}

package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Протокол генератора (группа 7). Стенограмма обмена записана прошивочным genproto.h на ПК
 * (scripts/gen_proto_test.sh), поэтому здесь сверяются и пакеты приложения, и разбор настоящих ответов ленты.
 */
class GenProtocolTest {
    private class Step(val q: ByteArray, val r: ByteArray?)

    private val steps: List<Step>

    private fun hex(line: String): ByteArray {
        val t = line.trim().split(' ').filter { it.isNotEmpty() }.drop(1)
        return ByteArray(t.size) { t[it].toInt(16).toByte() }
    }

    init {
        val lines = javaClass.getResourceAsStream("/gen_proto_transcript.txt")!!.bufferedReader().readLines().filter { it.isNotBlank() }
        assertEquals("GEN-PROTO 1", lines[0])
        steps = (1 until lines.size step 2).map { i ->
            assertTrue(lines[i].startsWith("Q"))
            assertTrue(lines[i + 1].startsWith("R"))
            Step(hex(lines[i]), hex(lines[i + 1]).takeIf { it.isNotEmpty() })
        }
    }

    private fun effectOf(q: ByteArray, from: Int) = GenEffect.fromBytes(q.copyOfRange(from, from + GenEngine.EFFECT_SIZE))

    @Test fun crc() {
        assertEquals(0xA1, GenEngine.crc8("123456789".toByteArray()))
        assertEquals(0, GenEngine.crc8(ByteArray(0)))
    }

    @Test fun packetsFitFirmwareBuffer() {
        // прошивка читает не больше 63 байт (MAX_UDP_PACKET - 1)
        for (s in steps) assertTrue(s.q.size <= 63)
        val e = GenExamples.all[0]
        assertTrue(GtProtocol.genWriteSlot(5, e).size <= 63)
        assertTrue(GtProtocol.genDraft(e).size <= 63)
        assertEquals(2 + 1 + 1 + 1 + GenEngine.EFFECT_SIZE + 1, GtProtocol.genWriteSlot(0, e).size)
    }

    @Test fun capabilities() {
        assertArrayEquals(steps[0].q, GtProtocol.genCapsQuery())
        val r0 = steps[0].r!!
        assertEquals(GenCaps(GenEngine.VERSION, GtEffects.SLOTS, 0), GtProtocol.parseGenCaps(r0, r0.size))
        val r10 = steps[10].r!!
        assertEquals(5, GtProtocol.parseGenCaps(r10, r10.size)!!.usedMask)
        assertNull(GtProtocol.parseGenCaps(r0, 6))
    }

    @Test fun writeAndReadSlot() {
        val e = effectOf(steps[1].q, 5)
        assertNotNull(e)
        assertArrayEquals("запись совпадает с пакетом, который лента приняла", steps[1].q, GtProtocol.genWriteSlot(2, e!!))
        val ack = steps[1].r!!
        assertEquals(2 to true, GtProtocol.parseGenSlotAck(ack, ack.size, 2))
        assertNull("ответ на запись не путается с ответом на удаление", GtProtocol.parseGenSlotAck(ack, ack.size, 3))

        assertArrayEquals(steps[2].q, GtProtocol.genReadSlot(2))
        val rd = steps[2].r!!
        val slot = GtProtocol.parseGenSlot(rd, rd.size)!!
        assertEquals(2, slot.slot)
        assertTrue(slot.used)
        assertArrayEquals(e.toBytes(), slot.effect!!.toBytes())

        val empty = steps[3].r!!
        val free = GtProtocol.parseGenSlot(empty, empty.size)!!
        assertFalse(free.used)
        assertNull(free.effect)
        assertNull(GtProtocol.parseGenSlot(rd, rd.size - 1))
    }

    @Test fun rejections() {
        // плохая сумма, номер слота, тип эффекта, порядок точек: лента отвечает отказом
        for (i in 4..7) {
            val r = steps[i].r!!
            val ack = GtProtocol.parseGenSlotAck(r, r.size, 2)!!
            assertFalse("шаг $i", ack.second)
        }
        assertEquals(3, GtProtocol.parseGenSlotAck(steps[4].r!!, steps[4].r!!.size, 2)!!.first)
        // слишком короткий пакет и неизвестная подкоманда остаются без ответа
        assertNull(steps[8].r)
        assertNull(steps.last().r)
    }

    @Test fun secondSlotDeleteAndDraft() {
        val b = effectOf(steps[9].q, 5)!!
        assertArrayEquals(steps[9].q, GtProtocol.genWriteSlot(0, b))

        assertArrayEquals(steps[11].q, GtProtocol.genDeleteSlot(2))
        val del = steps[11].r!!
        assertEquals(2 to true, GtProtocol.parseGenSlotAck(del, del.size, 3))
        assertArrayEquals(steps[12].q, GtProtocol.genDeleteSlot(7))
        val delBad = steps[12].r!!
        assertEquals(7 to false, GtProtocol.parseGenSlotAck(delBad, delBad.size, 3))

        val a = effectOf(steps[13].q, 4)!!
        assertArrayEquals(steps[13].q, GtProtocol.genDraft(a))
        val ok = steps[13].r!!
        assertEquals(true, GtProtocol.parseGenDraftAck(ok, ok.size))
        val bad = steps[14].r!!
        assertEquals(false, GtProtocol.parseGenDraftAck(bad, bad.size))
    }

    @Test fun effectNumbers() {
        assertEquals(22, GtEffects.COUNT)
        assertEquals(28, GtEffects.TOTAL)
        assertEquals(24, GtEffects.slotIndex(2))
        assertArrayEquals(byteArrayOf(71, 84, 4, 0, 27), GtProtocol.selectEffect(27, GtEffects.TOTAL))
        // без генератора номер выше встроенных обрезается: старая прошивка вышла бы за массив эффектов
        assertArrayEquals(byteArrayOf(71, 84, 4, 0, 21), GtProtocol.selectEffect(27))
        val withCurrent = intArrayOf(71, 84, 1, 1, 23, 1, 200, 0, 1, 5, 0, 30, 25).map { it.toByte() }.toByteArray()
        assertEquals(25, GtProtocol.parseConfig(withCurrent, withCurrent.size)!!.currentEffect)
    }
}

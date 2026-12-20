package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException

/** Быстрая запись координат пачками (xyproto.h, xyupload.ino): пакеты, CRC и отправка в эмулятор ленты. */
class FastUploadTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun testPoints(n: Int) = List(n) { DevPt((it * 5) % 256, (255 - it * 3) and 0xFF) }

    private fun assertWritten(dev: FakeTwink, pts: List<DevPt>) {
        for (i in pts.indices) {
            assertEquals("x[$i]", pts[i].x, dev.xy[i][0])
            assertEquals("y[$i]", pts[i].y, dev.xy[i][1])
        }
    }

    @Test fun crcMatchesFirmware() {
        // контрольный вектор CRC-16/CCITT-FALSE и значения, посчитанные прошивкой (scripts/xy_test.sh)
        assertEquals(0x29B1, GtProtocol.xyCrc16("123456789".toByteArray()))
        assertEquals(0xC768, GtProtocol.xyCrc16(GtProtocol.xyBytes(testPoints(300))))
        assertEquals(0xF9B7, GtProtocol.xyCrc16(GtProtocol.xyBytes(testPoints(21))))
    }

    @Test fun packets() {
        val pts = testPoints(100)
        val first = GtProtocol.xyChunk(0, pts)
        assertEquals(7 + 2 * 48, first.size)
        assertArrayEquals(bytes(71, 84, 3, 5, 0, 0, 48, pts[0].x, pts[0].y, pts[1].x, pts[1].y), first.copyOf(11))
        // последняя пачка короче: точки 96 и 97..99, номер первой точки 96 = 0x0060
        val last = GtProtocol.xyChunk(96, pts)
        assertEquals(7 + 2 * 4, last.size)
        assertArrayEquals(bytes(71, 84, 3, 5, 0, 96, 4, pts[96].x, pts[96].y), last.copyOf(9))
        // номер точки больше 255 идёт двумя байтами
        assertArrayEquals(bytes(1, 0xE0), GtProtocol.xyChunk(480, testPoints(500)).copyOfRange(4, 6))
        assertArrayEquals(bytes(71, 84, 3, 6, 1, 0xF4, 0xC7, 0x68), GtProtocol.xyCommit(500, 0xC768))
        // пачка в рамках MAX_UDP_PACKET прошивки (128 байт)
        assertTrue(first.size < 128)
    }

    @Test fun replies() {
        assertEquals(1, GtProtocol.parseXyVersion(bytes(71, 84, 3, 4, 1, 1), 6))
        assertEquals(0, GtProtocol.parseXyVersion(bytes(71, 84, 3, 4, 1), 5)) // старая прошивка
        assertNull(GtProtocol.parseXyVersion(bytes(71, 84, 3, 5, 1, 1), 6))
        assertNull(GtProtocol.parseXyVersion(bytes(71, 84, 3), 3))
        assertEquals(XyReply(GtProtocol.XY_MISSING, 0x0024), GtProtocol.parseXyCommit(bytes(71, 84, 3, 6, 1, 0, 0x24), 7))
        assertEquals(XyReply(GtProtocol.XY_OK, 0), GtProtocol.parseXyCommit(bytes(71, 84, 3, 6, 0, 0, 0), 7))
        assertNull(GtProtocol.parseXyCommit(bytes(71, 84, 3, 6, 1, 0), 6))
        assertNull(GtProtocol.parseXyCommit(bytes(71, 84, 3, 4, 1, 0, 0), 7))
    }

    @Test fun fastUploadWritesExactCoordinatesQuickly() {
        val dev = FakeTwink(ledAm = 100, fast = true).also { it.start() }
        try {
            val pts = testPoints(300)
            val seen = ArrayList<Int>()
            val c = TwinkClient("127.0.0.1", dev.port)
            val t0 = System.currentTimeMillis()
            c.upload(pts, intervalMs = 100, onProgress = { d, _ -> seen += d })
            val took = System.currentTimeMillis() - t0
            assertTrue(c.usedFastPath)
            assertTrue("слишком долго: $took мс", took < 2000)
            assertWritten(dev, pts)
            assertEquals(300, dev.ledAm)
            assertEquals(1, dev.xyCommits)
            assertEquals(7, dev.chunksSeen)
            assertEquals(0, dev.finished)       // калибровка не использовалась
            assertFalse(dev.calibrating)
            assertEquals(0, dev.dropped)
            assertEquals(300, seen.last())
        } finally { dev.close() }
    }

    @Test fun fastUploadHandlesBoundarySizes() {
        for (n in listOf(1, 47, 48, 49, 96, 500)) {
            val dev = FakeTwink(ledAm = 20, fast = true).also { it.start() }
            try {
                val pts = testPoints(n)
                val c = TwinkClient("127.0.0.1", dev.port)
                c.upload(pts)
                assertTrue("n=$n", c.usedFastPath)
                assertWritten(dev, pts)
                assertEquals("n=$n", n, dev.ledAm)
            } finally { dev.close() }
        }
    }

    @Test fun lostChunksAreResent() {
        val dev = FakeTwink(ledAm = 300, fast = true).also { it.start() }
        try {
            dev.dropChunkOnce += listOf(48, 240)   // пачки 1 и 5 теряются по разу
            val pts = testPoints(300)
            TwinkClient("127.0.0.1", dev.port).upload(pts)
            assertWritten(dev, pts)
            assertEquals(1, dev.xyCommits)
            assertEquals(7 + 2, dev.chunksSeen)    // всё один раз и две потерянные досланы
        } finally { dev.close() }
    }

    @Test fun lostFirstChunkIsResent() {
        val dev = FakeTwink(ledAm = 120, fast = true).also { it.start() }
        try {
            dev.dropChunkOnce += 0                 // первая пачка не дошла: приём ещё не начинался
            val pts = testPoints(100)
            TwinkClient("127.0.0.1", dev.port).upload(pts)
            assertWritten(dev, pts)
        } finally { dev.close() }
    }

    @Test fun changesLedCount() {
        val dev = FakeTwink(ledAm = 50, fast = true).also { it.start() }
        try {
            val pts = testPoints(12)
            TwinkClient("127.0.0.1", dev.port).upload(pts)
            assertEquals(12, dev.ledAm)
            assertWritten(dev, pts)
        } finally { dev.close() }
    }

    @Test fun cancelledFastUploadChangesNothing() {
        val dev = FakeTwink(ledAm = 100, fast = true).also { it.start() }
        try {
            var calls = 0
            try {
                TwinkClient("127.0.0.1", dev.port).upload(testPoints(300), isCancelled = { ++calls > 3 })
                throw AssertionError("ожидали отмену")
            } catch (e: CancellationException) { /* ok */ }
            Thread.sleep(100)
            assertEquals(0, dev.xyCommits)
            assertEquals(100, dev.ledAm)
            assertFalse(dev.calibrating)
            assertEquals(0, dev.xy[1][0])
        } finally { dev.close() }
    }

    @Test fun oldFirmwareFallsBackToSlowPath() {
        val dev = FakeTwink(ledAm = 15).also { it.start() }   // ответ на версию без байта пачек
        try {
            val pts = testPoints(15)
            val c = TwinkClient("127.0.0.1", dev.port)
            c.upload(pts, intervalMs = 60)
            assertFalse(c.usedFastPath)
            assertEquals(0, dev.dropped)
            assertEquals(1, dev.finished)
            assertWritten(dev, pts)
        } finally { dev.close() }
    }
}

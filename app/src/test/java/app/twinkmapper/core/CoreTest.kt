package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.math.abs

/** Эмулятор прошивки: разбор пакетов как в parsing.ino, включая «антидребезг» 50 мс. */
class FakeTwink(var ledAm: Int = 50, private val ledMax: Int = 500, private val fast: Boolean = false) : Thread() {
    val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    val xy = Array(ledMax) { intArrayOf(0, 0) }
    @Volatile var calibrating = false
    @Volatile var finished = 0
    @Volatile var dropped = 0
    @Volatile var outOfBounds = 0
    @Volatile var mmW = -1
    @Volatile var mmH = -1
    @Volatile var scanStarts = ArrayList<IntArray>()

    // быстрый протокол (xyupload.ino): буфер, битовая маска полученных точек
    private val stage = Array(ledMax) { intArrayOf(0, 0) }
    private val got = BooleanArray(ledMax)
    private var staging = false
    /** Первые пачки с этими номерами первой точки «теряются» (по разу). */
    val dropChunkOnce: MutableSet<Int> = java.util.Collections.synchronizedSet(HashSet<Int>())
    @Volatile var chunksSeen = 0
    @Volatile var xyCommits = 0
    val port get() = socket.localPort

    init { isDaemon = true }

    override fun run() {
        val buf = ByteArray(128) // MAX_UDP_PACKET
        var tmr = 0L
        while (!socket.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try { socket.receive(p) } catch (e: IOException) { break }
            val now = System.currentTimeMillis()
            val bulk = fast && p.length >= 4 && buf[2].toInt() == 3 && (buf[3].toInt() == 5 || buf[3].toInt() == 6)
            if (!bulk) {
                if (now - tmr < 50) { dropped++; continue }
                tmr = now
            }
            handle(buf, p)
        }
    }

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private fun handle(b: ByteArray, p: DatagramPacket) {
        if (b[0] != 'G'.code.toByte() || b[1] != 'T'.code.toByte()) return
        when (u(b, 2)) {
            1 -> {
                val r = byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), 1, (ledAm / 100).toByte(), (ledAm % 100).toByte(),
                    1, 100, 0, 0, 1, 0, 60)
                socket.send(DatagramPacket(r, r.size, p.address, p.port))
            }
            2 -> if (u(b, 3) == 0) ledAm = u(b, 4) * 100 + u(b, 5)
            3 -> when (u(b, 3)) {
                0 -> calibrating = true
                1 -> {
                    val cur = u(b, 4) * 100 + u(b, 5)
                    if (cur > 0) { xy[cur - 1][0] = u(b, 6); xy[cur - 1][1] = u(b, 7) }
                    if (cur >= ledMax) outOfBounds++
                }
                3 -> scanStarts.add(intArrayOf(u(b, 4), u(b, 5), u(b, 6)))
                4 -> {
                    val r = if (fast) byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), 3, 4, 1, 1)
                    else byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), 3, 4, 1)
                    socket.send(DatagramPacket(r, r.size, p.address, p.port))
                }
                5 -> if (fast) onChunk(b, p.length)
                6 -> if (fast) onCommit(b, p)
                2 -> {
                    calibrating = false
                    finished++
                    mmW = (0 until ledAm).maxOf { xy[it][0] } - (0 until ledAm).minOf { xy[it][0] }
                    mmH = (0 until ledAm).maxOf { xy[it][1] } - (0 until ledAm).minOf { xy[it][1] }
                }
            }
        }
    }

    private fun onChunk(b: ByteArray, n: Int) {
        val idx = (u(b, 4) shl 8) or u(b, 5)
        val cnt = u(b, 6)
        if (cnt == 0 || n < 7 + 2 * cnt || idx + cnt > ledMax) return
        chunksSeen++
        if (dropChunkOnce.remove(idx)) return
        if (!staging) { staging = true; java.util.Arrays.fill(got, false) }
        for (i in 0 until cnt) {
            stage[idx + i][0] = u(b, 7 + 2 * i)
            stage[idx + i][1] = u(b, 8 + 2 * i)
            got[idx + i] = true
        }
    }

    private fun onCommit(b: ByteArray, p: DatagramPacket) {
        val cnt = (u(b, 4) shl 8) or u(b, 5)
        val crc = (u(b, 6) shl 8) or u(b, 7)
        var status = GtProtocol.XY_OK
        var mask = 0
        if (!staging || cnt < 1 || cnt > ledMax) {
            status = GtProtocol.XY_BAD
            mask = 0xFFFF
        } else {
            for (i in 0 until cnt) if (!got[i]) mask = mask or (1 shl (i / GtProtocol.XY_CHUNK))
            if (mask != 0) {
                status = GtProtocol.XY_MISSING
            } else {
                val data = ByteArray(cnt * 2) { stage[it / 2][it % 2].toByte() }
                if (GtProtocol.xyCrc16(data) != crc) {
                    status = GtProtocol.XY_BADCRC
                    mask = 0xFFFF
                    java.util.Arrays.fill(got, false)
                }
            }
        }
        if (status == GtProtocol.XY_OK) {
            for (i in 0 until cnt) { xy[i][0] = stage[i][0]; xy[i][1] = stage[i][1] }
            ledAm = cnt
            staging = false
            xyCommits++
        }
        val r = byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), 3, 6, status.toByte(), (mask shr 8).toByte(), mask.toByte())
        socket.send(DatagramPacket(r, r.size, p.address, p.port))
    }

    fun close() = socket.close()
}

class CoreTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun protocolPackets() {
        assertArrayEquals(bytes(71, 84, 1), GtProtocol.requestSettings())
        assertArrayEquals(bytes(71, 84, 3, 0), GtProtocol.startCalibration())
        assertArrayEquals(bytes(71, 84, 3, 2), GtProtocol.finishCalibration())
        assertArrayEquals(bytes(71, 84, 2, 0, 4, 50), GtProtocol.setLedCount(450))
        // 305 -> 3*100 + 5; 200 и 7 — координаты предыдущего светодиода
        assertArrayEquals(bytes(71, 84, 3, 1, 3, 5, 200, 7), GtProtocol.calibrationStep(305, 200, 7))
    }

    @Test fun parseReply() {
        val r = bytes(71, 84, 1, 2, 37, 1, 100, 0, 0, 1, 0, 60)
        assertEquals(237, GtProtocol.parseLedCount(r, r.size))
        assertNull(GtProtocol.parseLedCount(bytes(71, 84, 0, 5), 4))
        assertNull(GtProtocol.parseLedCount(bytes(1, 2, 1, 2, 3), 5))
    }

    @Test fun interpolationBetweenAnchors() {
        val pts = LedMapper.interpolate(listOf(Anchor(10, 100f, 0f), Anchor(0, 0f, 0f), Anchor(20, 100f, 100f)), 21)!!
        assertEquals(21, pts.size)
        assertEquals(50f, pts[5].x, 1e-4f)
        assertEquals(0f, pts[5].y, 1e-4f)
        assertEquals(100f, pts[15].x, 1e-4f)
        assertEquals(50f, pts[15].y, 1e-4f)
        assertEquals(100f, pts[20].y, 1e-4f)
    }

    @Test fun interpolationClampsOutsideAnchors() {
        val pts = LedMapper.interpolate(listOf(Anchor(3, 10f, 20f), Anchor(6, 40f, 50f)), 10)!!
        assertEquals(Pt(10f, 20f), pts[0])
        assertEquals(Pt(40f, 50f), pts[9])
        assertNull(LedMapper.interpolate(emptyList(), 5))
        assertNull(LedMapper.interpolate(listOf(Anchor(7, 1f, 1f)), 5)) // вне диапазона
    }

    @Test fun coverage() {
        assertTrue(LedMapper.coversStrip(listOf(Anchor(0, 0f, 0f), Anchor(9, 1f, 1f)), 10))
        assertFalse(LedMapper.coversStrip(listOf(Anchor(0, 0f, 0f), Anchor(5, 1f, 1f)), 10))
        assertFalse(LedMapper.coversStrip(emptyList(), 10))
    }

    @Test fun coverageWithoutFirstLed() {
        val a = listOf(Anchor(1, 0.2f, 0.3f), Anchor(9, 1f, 1f))
        assertFalse(LedMapper.coversStrip(a, 10))
        assertTrue(LedMapper.coversStrip(a, 10, skipFirst = true))
        assertFalse(LedMapper.coversStrip(listOf(Anchor(1, 0f, 0f)), 10, skipFirst = true)) // последний всё равно нужен
        // №0 без собственной точки получает положение ближайшей (№1)
        val p = LedMapper.interpolate(a, 10)!!
        assertEquals(p[1], p[0])
    }

    @Test fun deviceScalingKeepsAspect() {
        val dev = LedMapper.toDevice(listOf(Pt(0f, 0f), Pt(100f, 50f), Pt(50f, 25f)), flipY = true)
        assertEquals(DevPt(0, 128), dev[0])     // верх фото -> большой Y
        assertEquals(DevPt(255, 0), dev[1])
        assertEquals(DevPt(128, 64), dev[2])
        val noFlip = LedMapper.toDevice(listOf(Pt(0f, 0f), Pt(100f, 50f)), flipY = false)
        assertEquals(DevPt(0, 0), noFlip[0])
        assertEquals(DevPt(255, 128), noFlip[1])
    }

    @Test fun flatStripDoesNotMakeZeroHeight() {
        val dev = LedMapper.toDevice(List(10) { Pt(it * 10f, 7f) })
        assertTrue(dev.maxOf { it.y } - dev.minOf { it.y } >= 1)
        assertEquals(1, LedMapper.toDevice(listOf(Pt(3f, 3f))).size)
    }

    private fun testPoints(n: Int) = List(n) { DevPt((it * 5) % 256, (255 - it * 3) and 0xFF) }

    @Test fun uploadWritesExactCoordinates() {
        val dev = FakeTwink(ledAm = 40).also { it.start() }
        try {
            val pts = testPoints(40)
            val seen = ArrayList<Int>()
            TwinkClient("127.0.0.1", dev.port).upload(pts, intervalMs = 60, onProgress = { d, _ -> seen += d })
            assertEquals(0, dev.dropped)
            assertEquals(1, dev.finished)
            assertFalse(dev.calibrating)
            for (i in pts.indices) {
                assertEquals("x[$i]", pts[i].x, dev.xy[i][0])
                assertEquals("y[$i]", pts[i].y, dev.xy[i][1])
            }
            assertEquals(40, dev.ledAm)
            assertEquals(0, dev.outOfBounds)
            assertEquals(41, seen.size)
        } finally { dev.close() }
    }

    @Test fun uploadChangesLedCountWhenDifferent() {
        val dev = FakeTwink(ledAm = 50).also { it.start() }
        try {
            val pts = testPoints(12)
            TwinkClient("127.0.0.1", dev.port).upload(pts, intervalMs = 60)
            assertEquals(12, dev.ledAm)
            assertEquals(0, dev.dropped)
            assertEquals(pts[11].x, dev.xy[11][0])
            assertEquals(pts[11].y, dev.xy[11][1])
        } finally { dev.close() }
    }

    @Test fun tooFastSendingLosesPackets() { // проверка, что эмулятор вообще умеет терять пакеты
        val dev = FakeTwink(ledAm = 30).also { it.start() }
        try {
            TwinkClient("127.0.0.1", dev.port).upload(testPoints(30), intervalMs = 5)
            assertTrue(dev.dropped > 0)
        } finally { dev.close() }
    }

    @Test fun cancelledUploadDoesNotCommit() {
        val dev = FakeTwink(ledAm = 20).also { it.start() }
        try {
            var calls = 0
            try {
                TwinkClient("127.0.0.1", dev.port).upload(testPoints(20), intervalMs = 60, isCancelled = { ++calls > 8 })
                throw AssertionError("ожидали отмену")
            } catch (e: java.util.concurrent.CancellationException) { /* ok */ }
            Thread.sleep(100)
            assertEquals(0, dev.finished)
            assertTrue(dev.calibrating)
        } finally { dev.close() }
    }

    @Test fun noReplyIsReported() {
        val dead = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port = dead.localPort
        dead.close()
        try {
            TwinkClient("127.0.0.1", port).queryLedCount(attempts = 2, timeoutMs = 200)
            throw AssertionError("ожидали NoReplyException")
        } catch (e: TwinkClient.NoReplyException) { /* ok */ }
    }

    @Test fun scanVersionAndStart() {
        val dev = FakeTwink(ledAm = 30).also { it.start() }
        try {
            val c = TwinkClient("127.0.0.1", dev.port)
            assertEquals(1, c.queryScanVersion())
            c.startScan(100, 9, 80)
            Thread.sleep(150)
            assertEquals(1, dev.scanStarts.size)
            assertArrayEquals(intArrayOf(100, 9, 80), dev.scanStarts[0])
        } finally { dev.close() }
        val dead = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port = dead.localPort
        dead.close()
        assertNull(TwinkClient("127.0.0.1", port).queryScanVersion(attempts = 1, timeoutMs = 150))
    }

    @Test fun scanHelpers() {
        assertEquals(9, GtProtocol.scanBits(499))
        assertEquals(9, GtProtocol.scanBits(500))
        assertEquals(8, GtProtocol.scanBits(256))
        assertEquals(9, GtProtocol.scanBits(257))
        assertEquals(1, GtProtocol.scanBits(1))
        assertEquals(20, GtProtocol.scanSlots(9))
        assertArrayEquals(bytes(71, 84, 3, 3, 100, 9, 80), GtProtocol.scanStart(100, 9, 80))
        assertEquals(1, GtProtocol.parseScanVersion(bytes(71, 84, 3, 4, 1), 5))
        assertNull(GtProtocol.parseScanVersion(bytes(71, 84, 3, 1, 1), 5))
    }

    @Test fun endToEndFromAnchors() {
        // 3 опорные точки, 21 светодиод -> интерполяция -> байты -> «лента»
        val anchors = listOf(Anchor(0, 0f, 0f), Anchor(10, 200f, 0f), Anchor(20, 200f, 100f))
        val dev0 = LedMapper.toDevice(LedMapper.interpolate(anchors, 21)!!, flipY = true)
        val dev = FakeTwink(ledAm = 21).also { it.start() }
        try {
            TwinkClient("127.0.0.1", dev.port).upload(dev0, intervalMs = 60)
            assertEquals(255, dev.mmW)
            assertEquals(128, dev.mmH)
            assertTrue(abs(dev.xy[5][0] - 128) <= 1) // середина первого отрезка
        } finally { dev.close() }
    }
}

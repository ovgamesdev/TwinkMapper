package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException

class EspImageTest {
    /** Образ как у tools/elf2bin.py: заголовок, сегменты, добивка нулями, последний байт 16-байтного блока - сумма. */
    private fun segmentImage(entry: Long, segments: List<Pair<Long, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xE9.toByte(), segments.size.toByte(), 3, 0x40)) // DOUT, 4 МБ, 40 МГц
        fun le32(v: Long) = repeat(4) { out.write(((v shr (8 * it)) and 0xFF).toInt()) }
        le32(entry)
        var checksum = 0xEF
        var total = 8
        for ((address, data) in segments) {
            le32(address)
            le32(data.size.toLong())
            out.write(data)
            for (x in data) checksum = checksum xor (x.toInt() and 0xFF)
            total += 8 + data.size
        }
        total += 1
        while (total % 16 != 0) {
            total++
            out.write(0)
        }
        out.write(checksum)
        return out.toByteArray()
    }

    private fun putLe32(b: ByteArray, at: Int, v: Long) = repeat(4) { b[at + it] = ((v shr (8 * it)) and 0xFF).toByte() }

    /** 8 нулевых байт под длину и CRC, строка прошивки и лесенка байт. */
    private fun payload(marker: String = "GyverTwink") = ByteArray(8) + marker.toByteArray() + ByteArray(1000) { (it * 7).toByte() }

    private fun app(payload: ByteArray = payload()) = segmentImage(
        0x401000C0L,
        listOf(0x40201010L to payload, 0x40100000L to ByteArray(100) { it.toByte() }),
    )

    private fun boot() = segmentImage(0x4010F480L, listOf(0x4010F000L to ByteArray(300) { (it + 1).toByte() }))

    /** Файл как firmware.bin: eboot, добивка 0xAA до 4096, приложение, в нём длина и CRC (эталон посчитан по elf2bin.py). */
    private fun firmware(): ByteArray {
        val head = ByteArray(4096) { 0xAA.toByte() }
        boot().copyInto(head)
        val all = head + app()
        putLe32(all, 4112, all.size.toLong())
        putLe32(all, 4116, 0xCFCF6345L)
        return all
    }

    private fun assertRejected(b: ByteArray, part: String? = null) {
        val e = assertThrows(IOException::class.java) { EspImage.inspect(b) }
        if (part != null) assertTrue(e.message.orEmpty(), part in e.message.orEmpty())
    }

    @Test fun acceptsBootloaderPlusApp() {
        val info = EspImage.inspect(firmware())
        assertTrue(info.hasBootloader)
        assertTrue(info.crcChecked)
        assertTrue(info.gyverTwink)
        assertEquals(4096, info.flashKb)
        assertEquals("DOUT", info.flashMode)
    }

    @Test fun acceptsAppOnlyWithoutCrc() {
        val info = EspImage.inspect(app())
        assertFalse(info.hasBootloader)
        assertFalse(info.crcChecked)
    }

    @Test fun foreignFirmwareIsAcceptedButFlagged() {
        assertFalse(EspImage.inspect(app(payload("WLED"))).gyverTwink)
    }

    @Test fun corruptionIsCaught() {
        val a = firmware().also { it[5000] = (it[5000] + 1).toByte() }
        assertRejected(a)
        // поле CRC: суммы образов целы, ловит CRC файла
        val b = firmware().also { it[4116] = (it[4116] + 1).toByte() }
        assertRejected(b, "CRC")
        // загрузчик
        val c = firmware().also { it[20] = (it[20] + 1).toByte() }
        assertRejected(c)
    }

    @Test fun truncationIsCaught() {
        val whole = firmware()
        assertRejected(whole.copyOf(whole.size - 100))
        assertRejected(whole.copyOf(whole.size - 1))
        assertRejected(whole.copyOf(3000))
        assertRejected(app().copyOf(500))
    }

    @Test fun lengthFieldMustMatchFile() {
        val b = firmware().also { putLe32(it, 4112, it.size - 16L) }
        assertRejected(b, "Длина")
    }

    @Test fun otherChipsAndFormatsAreRejected() {
        assertRejected(segmentImage(0x40083E68L, listOf(0x3FFB0000L to ByteArray(64))), "ESP32")
        assertRejected(byteArrayOf(0x1F, 0x8B.toByte(), 8, 0, 0, 0), ".gz")
        assertRejected(byteArrayOf(0x50, 0x4B, 3, 4))
        assertRejected(boot(), "не приложение") // загрузчик отдельно, без приложения
        assertRejected(ByteArray(EspOta.MAX_IMAGE + 1).also { it[0] = 0xE9.toByte() })
    }

    @Test fun releaseFileNameMustMatchStrip() {
        assertNull(EspImage.skipFirstMismatch("firmware.bin", true))
        assertNull(EspImage.skipFirstMismatch("gyvertwink-1.3.0.bin", false))
        assertNull(EspImage.skipFirstMismatch("gyvertwink-1.3.0-skipfirst.bin", true))
        assertTrue(EspImage.skipFirstMismatch("gyvertwink-1.3.0.bin", true) != null)
        assertTrue(EspImage.skipFirstMismatch("gyvertwink-1.3.0-skipfirst.bin", false) != null)
    }
}

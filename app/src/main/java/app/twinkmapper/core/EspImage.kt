package app.twinkmapper.core

import java.io.IOException

/** Что нашли в файле прошивки: показывается в окне подтверждения. */
data class ImageInfo(
    /** Размер флеша из заголовка образа, КБ; null - код не из известных. */
    val flashKb: Int?,
    val flashMode: String,
    /** Файл = загрузчик eboot + приложение (firmware.bin из PlatformIO и Arduino IDE 2.x ядра 3.x). */
    val hasBootloader: Boolean,
    /** CRC всего файла проверен (его пишет сборка ядра ESP8266 и проверяет загрузчик на ленте). */
    val crcChecked: Boolean,
    /** В файле есть строки этой прошивки (имя точки и хоста). Нет - возможно, чужой проект. */
    val gyverTwink: Boolean,
)

/**
 * Разбор образа ESP8266 так, как это делает загрузчик: заголовки, длины сегментов, контрольная сумма каждого
 * образа и CRC всего файла. Нужен, чтобы не залить на ленту обрезанный, повреждённый или чужой файл.
 * Раскладка взята из tools/elf2bin.py ядра ESP8266: eboot (до 4096 байт, добивка 0xAA), затем приложение;
 * в первых 8 байтах приложения после контрольной суммы записаны длина и CRC файла.
 */
object EspImage {
    private const val MAGIC = 0xE9
    private const val APP_OFFSET = 4096
    private const val CRC_SIZE_OFFSET = APP_OFFSET + 16
    private const val CRC_VALUE_OFFSET = APP_OFFSET + 20

    /** Куда ESP8266 может передать управление: IRAM (0x4010xxxx) и отображённая флеш (0x4020xxxx). У ESP32 адреса другие. */
    private const val ENTRY_MIN = 0x40100000L
    private const val ENTRY_MAX = 0x40300000L
    private const val IROM_MIN = 0x40200000L

    private val FLASH_MODES = arrayOf("QIO", "QOUT", "DIO", "DOUT")
    private val FLASH_KB = mapOf(0 to 512, 1 to 256, 2 to 1024, 3 to 2048, 4 to 4096, 5 to 2048, 6 to 4096, 8 to 8192, 9 to 16384)

    private class Parsed(val end: Int, val firstAddress: Long)

    /** Проверяет файл целиком; при любой проблеме бросает [IOException] с понятным текстом. */
    fun inspect(image: ByteArray): ImageInfo {
        if (image.size >= 2 && u8(image, 0) == 0x1F && u8(image, 1) == 0x8B) {
            throw IOException("Файл сжат (.gz): распакуйте его и выберите .bin")
        }
        EspOta.checkImage(image)
        val first = parse(image, 0, zeroFrom = -1)
        val hasBootloader = image.size > APP_OFFSET && u8(image, APP_OFFSET) == MAGIC
        var crcChecked = false
        if (hasBootloader) {
            if (first.end > APP_OFFSET) throw IOException("Загрузчик в начале файла длиннее 4 КБ: файл повреждён")
            if (first.firstAddress >= IROM_MIN) throw IOException("В начале файла приложение, а не загрузчик: файл собран иначе")
            val app = parse(image, APP_OFFSET, zeroFrom = CRC_SIZE_OFFSET)
            requireApp(app)
            crcChecked = checkCrc(image)
        } else {
            requireApp(first)
        }
        val flashByte = u8(image, 3) ushr 4
        return ImageInfo(
            flashKb = FLASH_KB[flashByte],
            flashMode = FLASH_MODES[u8(image, 2)],
            hasBootloader = hasBootloader,
            crcChecked = crcChecked,
            gyverTwink = contains(image, "gyvertwink"),
        )
    }

    /** Имя вида gyvertwink-1.3.0[-skipfirst].bin выдаёт, для какой ленты сборка. null - имя не из релиза или всё сходится. */
    fun skipFirstMismatch(fileName: String, stripSkipFirst: Boolean): String? {
        if (!Regex("""gyvertwink-.*\.bin""", RegexOption.IGNORE_CASE).matches(fileName)) return null
        val forSkipFirst = fileName.endsWith("-skipfirst.bin", ignoreCase = true)
        return when {
            forSkipFirst == stripSkipFirst -> null
            forSkipFirst -> "Это сборка для ленты с отключённым первым светодиодом, а у этой ленты он включён."
            else -> "Это обычная сборка, а у этой ленты первый светодиод отключён."
        }
    }

    private fun requireApp(app: Parsed) {
        if (app.firstAddress < IROM_MIN || app.firstAddress >= ENTRY_MAX) {
            throw IOException("Это не приложение для ESP8266 (возможно, загрузчик или другой формат)")
        }
    }

    /** Разбирает один образ, начиная с [start]. [zeroFrom] - где лежат 8 байт CRC, записанные после подсчёта суммы. */
    private fun parse(b: ByteArray, start: Int, zeroFrom: Int): Parsed {
        if (start + 8 > b.size || u8(b, start) != MAGIC) throw IOException("Нет заголовка образа ESP8266")
        val segments = u8(b, start + 1)
        if (segments !in 1..16) throw IOException("В заголовке неверное число сегментов: файл повреждён")
        if (u8(b, start + 2) > 3) throw IOException("В заголовке неверный режим флеша: файл повреждён")
        val entry = u32(b, start + 4)
        if (entry < ENTRY_MIN || entry >= ENTRY_MAX) {
            throw IOException("Адрес запуска не от ESP8266: возможно, это прошивка для ESP32 или другого чипа")
        }
        var pos = start + 8
        var checksum = 0xEF
        var firstAddress = 0L
        for (n in 0 until segments) {
            if (pos + 8 > b.size) throw IOException("Файл обрезан")
            val address = u32(b, pos)
            val length = u32(b, pos + 4)
            pos += 8
            if (length > b.size - pos) throw IOException("Файл обрезан или повреждён: сегмент длиннее файла")
            if (n == 0) firstAddress = address
            for (i in pos until pos + length.toInt()) {
                val zeroed = zeroFrom >= 0 && i >= zeroFrom && i < zeroFrom + 8
                if (!zeroed) checksum = checksum xor u8(b, i)
            }
            pos += length.toInt()
        }
        // после данных добивка нулями до границы 16 байт, последний байт блока - контрольная сумма
        val length = (pos - start + 1 + 15) and 15.inv()
        val sumAt = start + length - 1
        if (sumAt >= b.size) throw IOException("Файл обрезан: нет контрольной суммы")
        if (u8(b, sumAt) != checksum) throw IOException("Контрольная сумма образа не сходится: файл повреждён")
        return Parsed(start + length, firstAddress)
    }

    /** CRC и длина всего файла из первых байт приложения. false - сборка без CRC (старое ядро), проверять нечего. */
    private fun checkCrc(b: ByteArray): Boolean {
        val size = u32(b, CRC_SIZE_OFFSET)
        val expected = u32(b, CRC_VALUE_OFFSET)
        if (size == 0L && expected == 0L) return false
        if (size != b.size.toLong()) throw IOException("Длина файла не совпадает с записанной в нём: файл обрезан или изменён")
        if (crc8266(b) != expected) throw IOException("CRC файла не сходится: файл повреждён")
        return true
    }

    /** CRC загрузчика eboot (CRC-32/MPEG-2 без итогового xor), поля длины и CRC считаются нулями. */
    internal fun crc8266(b: ByteArray): Long {
        var crc = -1
        for (i in b.indices) {
            val v = if (i >= CRC_SIZE_OFFSET && i < CRC_SIZE_OFFSET + 8) 0 else u8(b, i)
            for (bit in 7 downTo 0) {
                val feedback = (crc ushr 31) xor ((v shr bit) and 1)
                crc = crc shl 1
                if (feedback != 0) crc = crc xor 0x04C11DB7
            }
        }
        return crc.toLong() and 0xFFFFFFFFL
    }

    private fun contains(b: ByteArray, text: String): Boolean {
        val t = text.lowercase().toByteArray(Charsets.US_ASCII)
        for (i in 0..b.size - t.size) {
            var j = 0
            while (j < t.size && lower(b[i + j]) == t[j]) j++
            if (j == t.size) return true
        }
        return false
    }

    private fun lower(x: Byte): Byte = if (x in 'A'.code.toByte()..'Z'.code.toByte()) (x + 32).toByte() else x

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    private fun u32(b: ByteArray, i: Int): Long =
        (u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16) or (u8(b, i + 3) shl 24)).toLong() and 0xFFFFFFFFL
}

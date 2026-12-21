package app.twinkmapper.core

import java.util.Base64

/**
 * Обмен эффектом-генератором короткой строкой: `GTFX1:` и base64 (URL-вариант без «=») от сжатой записи эффекта
 * с контрольной суммой, до ~70 символов. Строку можно отправить текстом, найти её среди слов при вставке
 * и проверить: чужие и испорченные строки не проходят. Избранное в строку не входит, при вставке оно включено.
 */
object GenShare {
    const val PREFIX = "GTFX1:"

    private const val HEADER = 8   // тип, три параметра, флаги, масштаб, скорость, число точек

    /** Строка эффекта; эффект должен быть корректным. */
    fun encode(e: GenEffect): String {
        check(e.isValid()) { "некорректный эффект" }
        val name = e.name.toByteArray(Charsets.UTF_8)
        val body = ByteArray(HEADER + e.points.size * 4 + 1 + name.size + 1)
        var o = 0
        fun put(v: Int) { body[o++] = v.toByte() }
        put(e.type); e.p.forEach(::put); put(e.flags); put(e.scale); put(e.speed); put(e.points.size)
        for (pt in e.points) { put(pt.pos); put(pt.r); put(pt.g); put(pt.b) }
        put(name.size)
        name.copyInto(body, o)
        o += name.size
        body[o] = GenEngine.crc8(body, 0, o).toByte()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(body)
    }

    /** Текст для отправки: название и строка эффекта. */
    fun shareText(e: GenEffect): String = "Эффект «${e.name}» для GyverTwink:\n${encode(e)}"

    /** Находит строку эффекта в [text] (среди других слов, с переносами и пробелами вокруг); null - строки нет или она испорчена. */
    fun decode(text: String): GenEffect? {
        val start = text.indexOf(PREFIX)
        if (start < 0) return null
        var end = start + PREFIX.length
        while (end < text.length && (text[end].isLetterOrDigit() && text[end].code < 128 || text[end] == '-' || text[end] == '_')) end++
        val b = try {
            Base64.getUrlDecoder().decode(text.substring(start + PREFIX.length, end))
        } catch (x: IllegalArgumentException) {
            return null
        }
        if (b.size < HEADER + 2 * 4 + 2) return null
        val u = { i: Int -> b[i].toInt() and 0xFF }
        val n = u(7)
        if (n !in 2..GenEngine.MAX_PTS) return null
        val nameAt = HEADER + n * 4
        if (b.size <= nameAt) return null
        val nameLen = u(nameAt)
        if (nameLen > GenEngine.NAME_LEN - 1 || b.size != nameAt + 1 + nameLen + 1) return null
        if (GenEngine.crc8(b, 0, b.size - 1) != u(b.size - 1)) return null
        val pts = (0 until n).map { k -> GenPoint(u(HEADER + k * 4), u(HEADER + k * 4 + 1), u(HEADER + k * 4 + 2), u(HEADER + k * 4 + 3)) }
        val name = String(b, nameAt + 1, nameLen, Charsets.UTF_8)
        val e = GenEffect(u(0), intArrayOf(u(1), u(2), u(3)), u(4), pts, name, fav = true, scale = u(5), speed = u(6))
        return e.takeIf { it.isValid() }
    }
}

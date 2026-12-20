package app.twinkmapper.core

import java.util.Locale

/**
 * Лента (устройство) со своими настройками и своей картой светодиодов.
 *
 * [id] не зависит от IP: у новой прошивки это номер чипа (`gt:0012ab34`), у старой — IP (`ip:192.168.0.5`).
 * Число светодиодов и признак «первый отключён» приложение берёт с прошивки, вводить их руками не нужно.
 */
data class Strip(
    val id: String,
    val name: String,
    val host: String,
    val port: Int = GtProtocol.DEFAULT_PORT,
    val ledCount: Int = 50,
    /** Что сообщила прошивка: true/false; null — старая прошивка этого не умеет. */
    val firmwareSkipFirst: Boolean? = null,
    /** Ручная отметка, только для старой прошивки (когда [firmwareSkipFirst] == null). */
    val manualSkipFirst: Boolean = false,
) {
    /** Первый светодиод (№0) отключён: точка №0 для отправки не нужна. */
    val skipFirst: Boolean get() = firmwareSkipFirst ?: manualSkipFirst

    /** Признак пришёл с прошивки, и переключать его руками нельзя. */
    val skipFirstFromFirmware: Boolean get() = firmwareSkipFirst != null

    val hasChipId: Boolean get() = id.startsWith(CHIP_PREFIX)

    companion object {
        const val CHIP_PREFIX = "gt:"
        const val IP_PREFIX = "ip:"
    }
}

/** Краткое состояние карты ленты для списка лент. [sent]: карта отправлена и после этого не менялась. */
data class MapSummary(val placed: Int, val total: Int, val sent: Boolean) {
    val complete: Boolean get() = total > 0 && placed >= total
}

/** Список лент: опознание, добавление, переименование. Чистая логика без Android. */
object StripBook {

    /** Результат [upsert]: новый список, id затронутой ленты, добавлена ли она и с какого id перешла (старая прошивка → новая). */
    data class Upsert(val strips: List<Strip>, val id: String, val added: Boolean, val rekeyedFrom: String? = null)

    fun idOf(identity: Identity?, host: String): String {
        val chip = identity?.chipId
        return if (chip != null) Strip.CHIP_PREFIX + String.format(Locale.ROOT, "%08x", chip) else Strip.IP_PREFIX + host
    }

    /** Первое свободное имя «Лента N». */
    fun nextName(strips: List<Strip>): String {
        val used = strips.mapTo(HashSet()) { it.name }
        var i = 1
        while ("Лента $i" in used) i++
        return "Лента $i"
    }

    /**
     * Лента найдена по [host]. Уже известную (по номеру чипа) только обновляет: IP мог поменяться,
     * признак «первый отключён» мог появиться с новой прошивкой. Ленту, которую знали по IP, а теперь
     * она назвала чип, переводит на новый id (карта сохраняется, это решает вызывающий).
     * Неизвестную добавляет.
     */
    fun upsert(strips: List<Strip>, host: String, identity: Identity?, port: Int = GtProtocol.DEFAULT_PORT): Upsert {
        val id = idOf(identity, host)
        val skip = identity?.disableFirst

        strips.indexOfFirst { it.id == id }.let { i ->
            if (i >= 0) return Upsert(strips.update(i) { it.refreshed(host, skip) }, id, added = false)
        }
        if (identity?.chipId != null) {
            val legacy = Strip.IP_PREFIX + host
            val i = strips.indexOfFirst { it.id == legacy }
            if (i >= 0) return Upsert(strips.update(i) { it.copy(id = id).refreshed(host, skip) }, id, added = false, rekeyedFrom = legacy)
        }
        val s = Strip(id = id, name = nextName(strips), host = host, port = port, firmwareSkipFirst = skip)
        return Upsert(strips + s, id, added = true)
    }

    private fun Strip.refreshed(host: String, skip: Boolean?) =
        copy(host = host, firmwareSkipFirst = skip ?: firmwareSkipFirst)

    private inline fun List<Strip>.update(i: Int, f: (Strip) -> Strip): List<Strip> =
        mapIndexed { k, s -> if (k == i) f(s) else s }

    /** Имя без пробелов по краям; пустое заменяется прежним. Одинаковые имена у разных лент допустимы, но различаются IP в списке. */
    fun cleanName(raw: String, fallback: String): String = raw.trim().take(24).ifEmpty { fallback }

    /** Какую ленту выбрать после удаления [removed]: соседнюю (следующую, иначе предыдущую); null — лент не осталось. */
    fun pickAfterRemove(before: List<Strip>, removed: String): String? {
        val i = before.indexOfFirst { it.id == removed }
        val rest = before.filter { it.id != removed }
        if (rest.isEmpty()) return null
        return rest[i.coerceIn(0, rest.lastIndex)].id
    }
}

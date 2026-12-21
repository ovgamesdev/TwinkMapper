package app.twinkmapper.data

import android.content.Context
import app.twinkmapper.core.Anchor
import app.twinkmapper.core.GtProtocol
import app.twinkmapper.core.Strip
import org.json.JSONArray
import org.json.JSONObject

/** Общие настройки приложения: одинаковы для всех лент. Всё, что зависит от ленты, лежит в [Strip]. */
data class Settings(
    /** Пауза между UDP-пакетами, мс. Меньше 60 прошивка начинает терять пакеты. */
    val intervalMs: Int = 100,
    /** true — «вверх» на фото соответствует большему Y. */
    val flipY: Boolean = false,
    val step: Int = 1,
    /** Длительность одного слота быстрого скана, мс (прошивка ограничивает 40–250). */
    val scanSlotMs: Int = 100,
    /** Яркость ленты во время скана, 1–255. */
    val scanBri: Int = 2,
    /** Пользователь уже выбрал яркость скана. */
    val scanSetupDone: Boolean = false,
    /** Инструкция уже показывалась. */
    val helpSeen: Boolean = false,
)

/**
 * Сохранённая карта одной ленты: фото и опорные точки (x, y — доли ширины и высоты фото).
 * [sent]: эта карта отправлена на ленту и после этого не менялась.
 */
data class Project(val uri: String, val anchors: List<Anchor>, val nextLed: Int, val sent: Boolean = false)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("twink", Context.MODE_PRIVATE)

    // ---------- что залито на ленту ----------

    /** "3d", "flat" или null (неизвестно): что последним отправлено на ленту с этого телефона. */
    fun uploaded(id: String): String? = sp.getString("uploaded_$id", null)

    fun setUploaded(id: String, kind: String) = sp.edit().putString("uploaded_$id", kind).apply()

    /** Отпечаток последней отправленной 3D-модели; null - отправляли до появления отметки. */
    fun sent3d(id: String): Int? = if (sp.contains("sent3d_$id")) sp.getInt("sent3d_$id", 0) else null

    fun setSent3d(id: String, hash: Int) = sp.edit().putInt("sent3d_$id", hash).apply()

    /** CRC 3D-карты, которая по словам ленты (или после отправки) сейчас на ней. */
    fun deviceCrc(id: String): Int? = sp.getInt("devcrc_$id", -1).takeIf { it >= 0 }

    fun setDeviceCrc(id: String, crc: Int) = sp.edit().putInt("devcrc_$id", crc).apply()

    // ---------- общие настройки ----------

    fun loadSettings(): Settings {
        val d = Settings()
        return Settings(
            intervalMs = sp.getInt("intervalMs", d.intervalMs),
            flipY = sp.getBoolean("flipY", d.flipY),
            step = sp.getInt("step", d.step),
            scanSlotMs = sp.getInt("scanSlotMs", d.scanSlotMs),
            scanBri = sp.getInt("scanBri", d.scanBri),
            scanSetupDone = sp.getBoolean("scanSetupDone", d.scanSetupDone),
            helpSeen = sp.getBoolean("helpSeen", d.helpSeen),
        )
    }

    fun saveSettings(s: Settings) {
        sp.edit()
            .putInt("intervalMs", s.intervalMs).putBoolean("flipY", s.flipY).putInt("step", s.step)
            .putInt("scanSlotMs", s.scanSlotMs).putInt("scanBri", s.scanBri)
            .putBoolean("scanSetupDone", s.scanSetupDone).putBoolean("helpSeen", s.helpSeen)
            .apply()
    }

    // ---------- ленты ----------

    fun loadStrips(): List<Strip> {
        val raw = sp.getString("strips", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Strip(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    host = o.getString("host"),
                    port = o.optInt("port", GtProtocol.DEFAULT_PORT),
                    ledCount = o.optInt("ledCount", 50),
                    firmwareSkipFirst = if (o.has("fwSkip")) o.getBoolean("fwSkip") else null,
                    manualSkipFirst = o.optBoolean("manualSkip", false),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveStrips(strips: List<Strip>) {
        val arr = JSONArray()
        strips.forEach {
            val o = JSONObject().put("id", it.id).put("name", it.name).put("host", it.host)
                .put("port", it.port).put("ledCount", it.ledCount).put("manualSkip", it.manualSkipFirst)
            it.firmwareSkipFirst?.let { v -> o.put("fwSkip", v) }
            arr.put(o)
        }
        sp.edit().putString("strips", arr.toString()).apply()
    }

    var activeId: String?
        get() = sp.getString("activeStrip", null)
        set(v) {
            sp.edit().putString("activeStrip", v).apply()
        }

    // ---------- карта каждой ленты ----------

    fun loadProject(id: String): Project? {
        val uri = sp.getString("p.$id.uri", null) ?: return null
        return try {
            Project(uri, parseAnchors(sp.getString("p.$id.anchors", "[]") ?: "[]"), sp.getInt("p.$id.next", 0), sp.getBoolean("p.$id.sent", false))
        } catch (e: Exception) {
            null
        }
    }

    /** null — удалить карту ленты. */
    fun saveProject(id: String, p: Project?) {
        val e = sp.edit()
        if (p == null) {
            removeProjectKeys(e, id)
        } else {
            val arr = JSONArray()
            p.anchors.forEach { arr.put(JSONObject().put("led", it.led).put("x", it.x.toDouble()).put("y", it.y.toDouble()).put("kind", it.kind)) }
            e.putString("p.$id.uri", p.uri).putString("p.$id.anchors", arr.toString())
                .putInt("p.$id.next", p.nextLed).putBoolean("p.$id.sent", p.sent)
        }
        e.apply()
    }

    /** Лента узнала себя по номеру чипа и сменила id: карта переезжает на новый ключ. */
    fun moveProject(from: String, to: String) {
        if (from == to) return
        val p = loadProject(from) ?: return
        saveProject(to, p)
        saveProject(from, null)
    }

    /** Кэш эффектов ленты (см. EffectsCache); null - удалить. */
    fun loadEffects(id: String): String? = sp.getString("fx.$id", null)

    fun saveEffects(id: String, text: String?) = sp.edit().putString("fx.$id", text).apply()

    private fun removeProjectKeys(e: android.content.SharedPreferences.Editor, id: String) {
        e.remove("p.$id.uri").remove("p.$id.anchors").remove("p.$id.next").remove("p.$id.sent")
    }

    private fun parseAnchors(raw: String): List<Anchor> {
        val arr = JSONArray(raw)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Anchor(o.getInt("led"), o.getDouble("x").toFloat(), o.getDouble("y").toFloat(), o.optInt("kind", Anchor.MANUAL))
        }
    }

    // ---------- переход со старой версии (одна лента, одна карта) ----------

    /**
     * Раньше хранилась одна лента (host, port, ledCount, skipFirst) и одна карта (projectUri…).
     * Один раз превращает их в первую ленту списка; на чистой установке ничего не делает.
     */
    fun migrateLegacy() {
        if (sp.contains("strips")) return
        val host = sp.getString("host", null)
        val uri = sp.getString("projectUri", null)
        if (host == null && uri == null) return

        val h = host ?: "192.168.0.155"
        val strip = Strip(
            id = Strip.IP_PREFIX + h,
            name = "Лента 1",
            host = h,
            port = sp.getInt("port", GtProtocol.DEFAULT_PORT),
            ledCount = sp.getInt("ledCount", 50),
            manualSkipFirst = sp.getBoolean("skipFirst", false),
        )
        val project = uri?.let {
            try {
                Project(it, parseAnchors(sp.getString("projectAnchors", "[]") ?: "[]"), sp.getInt("projectNext", 0))
            } catch (e: Exception) {
                null
            }
        }
        sp.edit()
            .remove("host").remove("port").remove("ledCount").remove("skipFirst")
            .remove("projectUri").remove("projectAnchors").remove("projectNext")
            .apply()
        saveStrips(listOf(strip))
        activeId = strip.id
        if (project != null) saveProject(strip.id, project)
    }
}

package app.twinkmapper.data

import android.content.Context
import app.twinkmapper.core.Anchor
import app.twinkmapper.core.GtProtocol
import org.json.JSONArray
import org.json.JSONObject

data class Settings(
    val host: String = "192.168.0.155",
    val port: Int = GtProtocol.DEFAULT_PORT,
    val ledCount: Int = 50,
    /** Пауза между UDP-пакетами, мс. Меньше 60 прошивка начинает терять пакеты. */
    val intervalMs: Int = 100,
    /** true — «вверх» на фото соответствует большему Y. */
    val flipY: Boolean = true,
    val step: Int = 1,
)

/** Сохранённая работа: фото и опорные точки (x, y — доли ширины и высоты фото). */
data class Project(val uri: String, val anchors: List<Anchor>, val nextLed: Int)

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("twink", Context.MODE_PRIVATE)

    fun loadSettings(): Settings {
        val d = Settings()
        return Settings(
            host = sp.getString("host", d.host) ?: d.host,
            port = sp.getInt("port", d.port),
            ledCount = sp.getInt("ledCount", d.ledCount),
            intervalMs = sp.getInt("intervalMs", d.intervalMs),
            flipY = sp.getBoolean("flipY", d.flipY),
            step = sp.getInt("step", d.step),
        )
    }

    fun saveSettings(s: Settings) {
        sp.edit()
            .putString("host", s.host).putInt("port", s.port).putInt("ledCount", s.ledCount)
            .putInt("intervalMs", s.intervalMs).putBoolean("flipY", s.flipY).putInt("step", s.step)
            .apply()
    }

    fun loadProject(): Project? {
        val uri = sp.getString("projectUri", null) ?: return null
        return try {
            val arr = JSONArray(sp.getString("projectAnchors", "[]"))
            val anchors = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Anchor(o.getInt("led"), o.getDouble("x").toFloat(), o.getDouble("y").toFloat())
            }
            Project(uri, anchors, sp.getInt("projectNext", 0))
        } catch (e: Exception) {
            null
        }
    }

    fun saveProject(uri: String?, anchors: List<Anchor>, nextLed: Int) {
        val arr = JSONArray()
        anchors.forEach { arr.put(JSONObject().put("led", it.led).put("x", it.x.toDouble()).put("y", it.y.toDouble())) }
        sp.edit()
            .putString("projectUri", uri)
            .putString("projectAnchors", arr.toString())
            .putInt("projectNext", nextLed)
            .apply()
    }
}

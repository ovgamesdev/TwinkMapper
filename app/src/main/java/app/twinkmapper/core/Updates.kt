package app.twinkmapper.core

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Откуда берутся обновления. Переименовали репозиторий - поправьте здесь. */
object UpdateRepos {
    const val APP = "ovgamesdev/TwinkMapper"
    const val FIRMWARE = "ovgamesdev/GyverTwink"
}

data class ReleaseAsset(val name: String, val size: Long, val url: String, val sha256: String?)

data class Release(val version: Version, val notes: String, val assets: List<ReleaseAsset>) {
    fun apk(): ReleaseAsset? = assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

    /** Сборка прошивки под плату: у платы с отключённым первым светодиодом своя. Чужая не подставляется. */
    fun firmware(skipFirst: Boolean): ReleaseAsset? = assets.firstOrNull {
        it.name.endsWith(".bin") && it.name.endsWith("-skipfirst.bin") == skipFirst
    }
}

/** Версия вида 1.2 или 1.2.3; тег может начинаться с "v". */
data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
    override fun compareTo(other: Version) = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val FORMAT = Regex("""v?(\d+)\.(\d+)(?:\.(\d+))?""")

        fun parse(text: String): Version? {
            val m = FORMAT.matchEntire(text.trim()) ?: return null
            val (a, b, c) = m.destructured
            return Version(a.toIntOrNull() ?: return null, b.toIntOrNull() ?: return null, c.toIntOrNull() ?: 0)
        }
    }
}

/** Релизы GitHub. Блокирующий: вызывать не из главного потока. */
object GitHubReleases {
    fun parse(json: String): Release {
        val o = JSONObject(json)
        val tag = o.getString("tag_name")
        val version = Version.parse(tag) ?: throw IOException("Непонятный тег релиза: $tag")
        val array = o.optJSONArray("assets")
        val assets = (0 until (array?.length() ?: 0)).map { i ->
            val a = array!!.getJSONObject(i)
            val digest = if (a.isNull("digest")) "" else a.optString("digest")
            ReleaseAsset(
                a.getString("name"),
                a.getLong("size"),
                a.getString("browser_download_url"),
                digest.removePrefix("sha256:").takeIf { digest.startsWith("sha256:") },
            )
        }
        return Release(version, if (o.isNull("body")) "" else o.optString("body").trim(), assets)
    }

    /** Последний релиз; null - релизов ещё нет (или репозиторий закрыт). */
    fun latest(repo: String): Release? {
        val c = open("https://api.github.com/repos/$repo/releases/latest")
        try {
            return when (val code = c.responseCode) {
                200 -> parse(c.inputStream.bufferedReader().use { it.readText() })
                404 -> null
                403, 429 -> throw IOException("GitHub ограничил число запросов, попробуйте позже")
                else -> throw IOException("GitHub ответил ошибкой $code")
            }
        } finally {
            c.disconnect()
        }
    }

    /** Скачивает [asset] в [dest] и сверяет размер и SHA-256 (если GitHub его прислал). */
    fun download(asset: ReleaseAsset, dest: File, progress: (Float) -> Unit) {
        val c = open(asset.url)
        try {
            if (c.responseCode != 200) throw IOException("Не удалось скачать: ошибка ${c.responseCode}")
            val sha = MessageDigest.getInstance("SHA-256")
            var done = 0L
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        sha.update(buffer, 0, n)
                        done += n
                        progress((done.toFloat() / asset.size).coerceAtMost(1f))
                    }
                }
            }
            val hash = sha.digest().joinToString("") { "%02x".format(it) }
            if (done != asset.size || (asset.sha256 != null && !hash.equals(asset.sha256, ignoreCase = true))) {
                dest.delete()
                throw IOException("Файл повреждён при загрузке, повторите")
            }
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "TwinkMapper")
    }
}

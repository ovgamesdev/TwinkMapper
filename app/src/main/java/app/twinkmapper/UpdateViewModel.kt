package app.twinkmapper

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.twinkmapper.core.EspImage
import app.twinkmapper.core.EspOta
import app.twinkmapper.core.GitHubReleases
import app.twinkmapper.core.ImageInfo
import app.twinkmapper.core.Release
import app.twinkmapper.core.Strip
import app.twinkmapper.core.TwinkClient
import app.twinkmapper.core.UpdateRepos
import app.twinkmapper.core.Version
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Найденная прошивка для конкретной ленты. [current] = null: прошивка старая и версию не сообщает. */
data class FirmwareOffer(val strip: Strip, val current: Version?, val release: Release, val skipFirst: Boolean) {
    val newer: Boolean get() = current == null || release.version > current
}

/** Файл прошивки, выбранный на телефоне и уже прочитанный в память. */
data class PickedFirmware(val name: String, val size: Int, val info: ImageInfo)

/** Обновление приложения и прошивки из релизов GitHub. */
class UpdateViewModel(app: Application) : AndroidViewModel(app) {
    val appVersion: String = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()

    var appRelease by mutableStateOf<Release?>(null)
        private set
    var appStatus by mutableStateOf("")
        private set
    var appBusy by mutableStateOf(false)
        private set
    var promptOpen by mutableStateOf(false)

    var offer by mutableStateOf<FirmwareOffer?>(null)
        private set
    var fwStatus by mutableStateOf("")
        private set
    var fwBusy by mutableStateOf(false)
        private set
    var fwProgress by mutableStateOf<Float?>(null)
        private set
    var passwordNeeded by mutableStateOf(false)
        private set

    /** Выбранный файл ждёт подтверждения; образ и лента хранятся отдельно, чтобы повторить после ввода пароля. */
    var picked by mutableStateOf<PickedFirmware?>(null)
        private set
    private var pickedImage: ByteArray? = null
    private var pickedStrip: Strip? = null

    private val dir get() = File(getApplication<Application>().cacheDir, "updates").apply { mkdirs() }

    init {
        ApkInstaller.onFailure = { appStatus = it }
        checkApp(silent = true)
    }

    /** [silent] - проверка при запуске: ошибки не показываются, о новой версии спрашивает окно. */
    fun checkApp(silent: Boolean = false) {
        if (appBusy) return
        appBusy = true
        if (!silent) appStatus = "Проверка…"
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { GitHubReleases.latest(UpdateRepos.APP) }
                val current = Version.parse(appVersion)
                appRelease = r?.takeIf { it.apk() != null && (current == null || it.version > current) }
                appStatus = if (appRelease != null) "" else if (silent) "" else "Обновлений нет"
                if (silent && appRelease != null) promptOpen = true
            } catch (e: Exception) {
                if (!silent) appStatus = e.message ?: "Не удалось проверить"
            }
            appBusy = false
        }
    }

    fun installApp() {
        val asset = appRelease?.apk() ?: return
        if (appBusy) return
        appBusy = true
        viewModelScope.launch {
            try {
                val started = withContext(Dispatchers.IO) {
                    val file = File(dir, "app.apk")
                    GitHubReleases.download(asset, file) { appStatus = "Загрузка ${(it * 100).toInt()}%" }
                    ApkInstaller.install(getApplication(), file)
                }
                appStatus = if (started) "Установка…" else "Разрешите установку и нажмите «Обновить» ещё раз"
            } catch (e: Exception) {
                appStatus = e.message ?: "Не удалось обновить"
            }
            appBusy = false
        }
    }

    fun checkFirmware(strip: Strip) = firmwareJob {
        offer = null
        fwStatus = "Проверка…"
        val found = withContext(Dispatchers.IO) {
            val client = TwinkClient(strip.host, strip.port)
            val id = client.queryIdentity() ?: throw TwinkClient.NoReplyException(strip.host, strip.port)
            // без этого признака не выбрать сборку, а угадывать нельзя
            val skipFirst = id.disableFirst
                ?: throw IOException("Прошивка слишком старая для обновления из приложения, прошейте ленту по проводу")
            val current = client.queryFirmwareVersion()
            val release = GitHubReleases.latest(UpdateRepos.FIRMWARE) ?: return@withContext null
            FirmwareOffer(strip, current, release, skipFirst)
        }
        offer = found
        fwStatus = if (found == null) "Релизов прошивки пока нет" else ""
    }

    /** Скачать, залить и убедиться, что лента вернулась с новой версией. [done] - после успеха. */
    fun flash(password: String?, done: () -> Unit) {
        val o = offer ?: return
        val asset = o.release.firmware(o.skipFirst)
        if (asset == null) {
            fwStatus = "В релизе нет сборки для этой платы"
            return
        }
        clearPicked()
        firmwareJob {
            passwordNeeded = false
            fwProgress = 0f
            fwStatus = "Загрузка с GitHub…"
            val image = withContext(Dispatchers.IO) {
                val file = File(dir, "firmware.bin")
                GitHubReleases.download(asset, file) { fwProgress = it }
                file.readBytes()
            }
            EspImage.inspect(image) // на случай испорченного релиза: на ленту уйдёт только целый файл
            fwStatus = "Прошивка… не выключайте ленту и не закрывайте приложение"
            fwProgress = 0f
            withContext(Dispatchers.IO) { EspOta.upload(o.strip.host, image, password) { fwProgress = it } }
            fwStatus = "Лента перезагружается…"
            fwProgress = null
            val version = waitForFirmware(o.strip, o.release.version)
            if (version == o.release.version) {
                offer = o.copy(current = version)
                fwStatus = "Готово: прошивка $version"
                done()
            } else {
                fwStatus = "Файл залит, но лента не подтвердила версию ${o.release.version}. Проверьте питание и найдите ленты заново"
            }
        }
    }

    /** Ждёт, пока лента вернётся: с версией [expected] или, если она неизвестна, с любой. */
    private suspend fun waitForFirmware(strip: Strip, expected: Version?): Version? = withContext(Dispatchers.IO) {
        val client = TwinkClient(strip.host, strip.port)
        var v: Version? = null
        var attempts = 0
        while (attempts++ < 20 && (if (expected != null) v != expected else v == null)) {
            delay(2000)
            v = runCatching { client.queryFirmwareVersion(attempts = 1) }.getOrNull()
        }
        v
    }

    /** Файл прошивки с телефона: скачанный релиз или собранный вручную. Заливается только после подтверждения. */
    fun pickFirmware(uri: Uri) {
        clearPicked()
        firmwareJob {
            fwStatus = "Чтение файла…"
            val (name, image) = withContext(Dispatchers.IO) { readFirmwareFile(uri) }
            val info = EspImage.inspect(image) // структура, суммы, CRC файла, чужой чип
            pickedImage = image
            picked = PickedFirmware(name, image.size, info)
            fwStatus = ""
        }
    }

    fun clearPicked() {
        picked = null
        pickedImage = null
        pickedStrip = null
    }

    /** Залить выбранный файл на [strip] и дождаться, что лента снова отвечает. Версию заранее знать нельзя. */
    fun flashPicked(strip: Strip, password: String?, done: () -> Unit) {
        val image = pickedImage ?: return
        picked = null
        pickedStrip = strip
        firmwareJob {
            passwordNeeded = false
            fwProgress = 0f
            fwStatus = "Прошивка… не выключайте ленту и не закрывайте приложение"
            withContext(Dispatchers.IO) { EspOta.upload(strip.host, image, password) { fwProgress = it } }
            fwStatus = "Лента перезагружается…"
            fwProgress = null
            val version = waitForFirmware(strip, null)
            if (version != null) {
                clearPicked()
                offer = null
                fwStatus = "Готово: лента ответила, прошивка $version"
                done()
            } else {
                fwStatus = "Файл залит, но лента не ответила. Проверьте питание и пин ленты, затем найдите ленты заново"
            }
        }
    }

    /** Пароль введён: повторить то, что его потребовало, - файл с телефона или релиз. */
    fun retryWithPassword(password: String, done: () -> Unit) {
        val strip = pickedStrip
        if (pickedImage != null && strip != null) flashPicked(strip, password, done) else flash(password, done)
    }

    private fun readFirmwareFile(uri: Uri): Pair<String, ByteArray> {
        val resolver = getApplication<Application>().contentResolver
        var name = "firmware.bin"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) name = it.getString(0)
        }
        val out = ByteArrayOutputStream()
        val input = resolver.openInputStream(uri) ?: throw IOException("Не удалось открыть файл")
        input.use {
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > EspOta.MAX_IMAGE) throw IOException("Файл слишком большой для прошивки ESP8266")
            }
        }
        return name to out.toByteArray()
    }

    fun cancelPassword() {
        passwordNeeded = false
        clearPicked()
    }

    private fun firmwareJob(block: suspend () -> Unit) {
        if (fwBusy) return
        fwBusy = true
        viewModelScope.launch {
            try {
                block()
            } catch (e: EspOta.PasswordException) {
                passwordNeeded = true
                fwStatus = e.message.orEmpty()
            } catch (e: Exception) {
                fwStatus = e.message ?: "Ошибка связи"
            }
            fwProgress = null
            fwBusy = false
        }
    }
}

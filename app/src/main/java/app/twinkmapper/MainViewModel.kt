package app.twinkmapper

import android.app.Application
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.twinkmapper.core.Anchor
import app.twinkmapper.core.GtProtocol
import app.twinkmapper.core.LedMapper
import app.twinkmapper.core.TwinkClient
import app.twinkmapper.data.Prefs
import app.twinkmapper.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.UnknownHostException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = Prefs(app)

    var settings by mutableStateOf(prefs.loadSettings())
        private set
    var image by mutableStateOf<ImageBitmap?>(null)
        private set

    /** Опорные точки; x, y — доли ширины и высоты фото (0..1). Отсортированы по номеру светодиода. */
    var anchors by mutableStateOf<List<Anchor>>(emptyList())
        private set
    var selectedLed by mutableStateOf<Int?>(null)
        private set

    /** Номер светодиода, который встанет на следующий тап; >= ledCount — все расставлены. */
    var nextLed by mutableIntStateOf(0)
        private set
    var sending by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    private var imageUri: Uri? = null
    private var sendJob: Job? = null

    init {
        prefs.loadProject()?.let { p ->
            viewModelScope.launch {
                val uri = Uri.parse(p.uri)
                val bmp = try {
                    withContext(Dispatchers.IO) { decode(uri) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (bmp != null) {
                    image = bmp
                    imageUri = uri
                    anchors = p.anchors
                    nextLed = p.nextLed
                }
            }
        }
    }

    fun messageShown() {
        message = null
    }

    // ---------- фото ----------

    fun openImage(uri: Uri) {
        try {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // не все провайдеры дают постоянный доступ — тогда после перезапуска фото придётся открыть заново
        }
        viewModelScope.launch {
            try {
                val bmp = withContext(Dispatchers.IO) { decode(uri) }
                image = bmp
                imageUri = uri
                anchors = emptyList()
                selectedLed = null
                nextLed = 0
                persist()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Не удалось открыть фото: ${e.message}"
            }
        }
    }

    /** ImageDecoder сам учитывает EXIF-поворот; крупные снимки уменьшаем, чтобы не съесть память. */
    private fun decode(uri: Uri): ImageBitmap {
        val src = ImageDecoder.createSource(getApplication<Application>().contentResolver, uri)
        val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height)
            if (longest > MAX_IMAGE_SIDE) {
                val k = MAX_IMAGE_SIDE.toFloat() / longest
                decoder.setTargetSize((info.size.width * k).roundToInt(), (info.size.height * k).roundToInt())
            }
        }
        return bmp.asImageBitmap()
    }

    // ---------- точки ----------

    fun select(led: Int?) {
        selectedLed = led
    }

    /** Тап по пустому месту: ставит светодиод [nextLed] сюда. */
    fun tapEmpty(nx: Float, ny: Float) {
        val n = settings.ledCount
        val led = nextLed
        if (led !in 0 until n) {
            selectedLed = null
            return
        }
        anchors = (anchors.filter { it.led != led } + Anchor(led, nx, ny)).sortedBy { it.led }
        selectedLed = led
        nextLed = if (led >= n - 1) n else min(led + settings.step, n - 1)
        persist()
    }

    fun moveAnchor(led: Int, nx: Float, ny: Float) {
        anchors = anchors.map { if (it.led == led) Anchor(led, nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f)) else it }
    }

    /** Вызывается, когда палец отпущен после перетаскивания. */
    fun moveFinished() = persist()

    fun deleteSelected() {
        val led = selectedLed ?: return
        anchors = anchors.filter { it.led != led }
        selectedLed = null
        nextLed = led // освободившийся номер можно сразу поставить заново
        persist()
    }

    fun clearAll() {
        anchors = emptyList()
        selectedLed = null
        nextLed = 0
        persist()
    }

    fun changeNextLed(v: Int) {
        nextLed = v.coerceIn(0, max(settings.ledCount - 1, 0))
    }

    fun setStep(step: Int) = updateSettings(settings.copy(step = step))

    fun updateSettings(s: Settings) {
        val fixed = s.copy(
            host = s.host.trim(),
            port = s.port.coerceIn(1, 65535),
            ledCount = s.ledCount.coerceIn(1, GtProtocol.MAX_LEDS),
            intervalMs = s.intervalMs.coerceIn(60, 1000),
        )
        settings = fixed
        prefs.saveSettings(fixed)
        nextLed = min(nextLed, fixed.ledCount)
        persist()
    }

    private fun persist() = prefs.saveProject(imageUri?.toString(), anchors, nextLed)

    // ---------- лента ----------

    fun queryLedCount(host: String, port: Int, onResult: (Int) -> Unit) {
        viewModelScope.launch {
            try {
                val n = withContext(Dispatchers.IO) { TwinkClient(host.trim(), port).queryLedCount() }
                onResult(n)
                message = "На ленте светодиодов: $n"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = describe(e, host.trim(), port)
            }
        }
    }

    fun send() {
        val img = image ?: return
        val s = settings
        val n = s.ledCount
        if (sending || !LedMapper.coversStrip(anchors, n)) return

        val px = anchors.map { Anchor(it.led, it.x * img.width, it.y * img.height) }
        val dev = LedMapper.toDevice(LedMapper.interpolate(px, n)!!, s.flipY)
        val client = TwinkClient(s.host, s.port)

        sendJob = viewModelScope.launch {
            sending = true
            progress = 0f
            val job = coroutineContext[Job]!!
            try {
                withContext(Dispatchers.IO) {
                    client.upload(
                        points = dev,
                        intervalMs = s.intervalMs.toLong(),
                        onProgress = { done, total -> progress = done.toFloat() / total },
                        isCancelled = { !job.isActive },
                    )
                }
                message = "Готово: координаты $n светодиодов записаны в ленту"
            } catch (e: CancellationException) {
                message = "Отправка прервана. Лента осталась в режиме калибровки — отправьте заново или перезапустите питание"
                throw e
            } catch (e: Exception) {
                message = describe(e, s.host, s.port) + ". Если лента погасла — отправьте заново или перезапустите питание"
            } finally {
                sending = false
            }
        }
    }

    fun cancelSend() {
        sendJob?.cancel()
    }

    private fun describe(e: Exception, host: String, port: Int): String = when (e) {
        is TwinkClient.NoReplyException ->
            "Лента не отвечает на $host:$port. Проверьте IP и что телефон в той же Wi-Fi сети"
        is UnknownHostException -> "Неверный адрес: $host"
        else -> e.message ?: e.javaClass.simpleName
    }

    private companion object {
        const val MAX_IMAGE_SIDE = 2560
    }
}

package app.twinkmapper

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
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
import app.twinkmapper.core.Roi
import app.twinkmapper.core.ScanFrames
import app.twinkmapper.core.ScanOutcome
import app.twinkmapper.core.ScanPipeline
import app.twinkmapper.core.TwinkClient
import app.twinkmapper.data.Prefs
import app.twinkmapper.data.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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

    /** Управление лентой: поиск, настройки, эффекты (вкладки «Лента» и «Эффекты»). */
    val device = DeviceController(
        scope = viewModelScope,
        host = { settings.host },
        port = { settings.port },
        onHost = { if (it != settings.host) updateSettings(settings.copy(host = it)) },
        onLedCount = { if (it != settings.ledCount) updateSettings(settings.copy(ledCount = it)) },
        onMessage = { message = it },
    )

    /** Открыт экран камеры. */
    var scanScreenOpen by mutableStateOf(false)
        private set
    var scanChecking by mutableStateOf(false)
        private set
    var processing by mutableStateOf(false)
        private set

    /** Рамка «искать только здесь» (доли кадра) и режим её рисования. */
    var roi by mutableStateOf<Roi?>(null)
        private set
    var roiMode by mutableStateOf(false)
        private set

    /** Кадры последнего скана (только в памяти): позволяют повторить расшифровку с рамкой без новой съёмки. */
    private var lastFrames: ScanFrames? = null
    private var lastRotation = 0
    private var imageIsScan = false
    val hasScanFrames get() = lastFrames != null && imageIsScan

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
                nextLed = firstLed()
                lastFrames = null
                imageIsScan = false
                roi = null
                roiMode = false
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
        val src = if (uri.scheme == "file") {
            ImageDecoder.createSource(File(uri.path!!))
        } else {
            ImageDecoder.createSource(getApplication<Application>().contentResolver, uri)
        }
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
        anchors = anchors.map { if (it.led == led) Anchor(led, nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f), Anchor.MANUAL) else it }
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
        nextLed = firstLed()
        persist()
    }

    /** Убирает точки, помеченные сомнительными (выбросы, отражения); пропуск достроится по соседям. */
    fun removeDoubtful() {
        val bad = anchors.count { it.kind == Anchor.DOUBTFUL }
        if (bad == 0) return
        anchors = anchors.filter { it.kind != Anchor.DOUBTFUL }
        if (selectedLed != null && anchors.none { it.led == selectedLed }) selectedLed = null
        nextLed = firstMissing()
        persist()
        message = "Убрано сомнительных точек: $bad. Положения достроены по соседям"
    }

    /** Номер, с которого начинается расстановка: №1, если первый светодиод отключён. */
    private fun firstLed(): Int = if (settings.skipFirst && settings.ledCount > 1) 1 else 0

    private fun firstMissing(): Int {
        val n = settings.ledCount
        val have = anchors.mapTo(HashSet()) { it.led }
        return (firstLed() until n).firstOrNull { it !in have } ?: n
    }

    /** Первый светодиод отключён: точка №0 не нужна, расстановка идёт с №1. */
    fun setSkipFirst(skip: Boolean) = updateSettings(settings.copy(skipFirst = skip))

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
            scanSlotMs = s.scanSlotMs.coerceIn(40, 250),
            scanBri = s.scanBri.coerceIn(1, 255),
        )
        settings = fixed
        prefs.saveSettings(fixed)
        nextLed = min(nextLed, fixed.ledCount)
        if (fixed.skipFirst && fixed.ledCount > 1 && nextLed == 0) nextLed = 1
        persist()
    }

    private fun persist() = prefs.saveProject(imageUri?.toString(), anchors, nextLed)

    // ---------- скан камерой ----------

    /** Проверяет ленту (число светодиодов, версию протокола скана) и открывает камеру. */
    fun startScanFlow() {
        if (scanChecking || sending || processing) return
        val s = settings
        viewModelScope.launch {
            scanChecking = true
            try {
                val (count, version) = withContext(Dispatchers.IO) {
                    val client = TwinkClient(s.host, s.port)
                    val c = client.queryLedCount()
                    Thread.sleep(80) // прошивка отбрасывает пакеты, пришедшие раньше 50 мс после предыдущего
                    c to client.queryScanVersion()
                }
                when {
                    version == null ->
                        message = "Прошивка ленты не поддерживает быстрый скан. Обновите её по OTA или расставляйте точки вручную"
                    version != SCAN_PROTOCOL ->
                        message = "Неизвестная версия протокола скана ($version). Обновите приложение или прошивку"
                    count > GtProtocol.MAX_LEDS ->
                        message = "На ленте $count светодиодов, приложение работает максимум с ${GtProtocol.MAX_LEDS}"
                    else -> {
                        if (count != s.ledCount) {
                            updateSettings(settings.copy(ledCount = count))
                            message = "Число светодиодов взято с ленты: $count"
                        }
                        scanScreenOpen = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = describe(e, s.host, s.port)
            } finally {
                scanChecking = false
            }
        }
    }

    fun closeScanScreen() {
        scanScreenOpen = false
    }

    /** Камера записала скан: расшифровываем и подменяем фото и точки результатом. */
    fun finishScan(frames: ScanFrames, rotationDeg: Int) {
        lastFrames = frames
        lastRotation = rotationDeg
        roi = null
        roiMode = false
        viewModelScope.launch { runProcessing(frames, rotationDeg, null, replaceImage = true) }
    }

    private suspend fun runProcessing(frames: ScanFrames, rotationDeg: Int, area: Roi?, replaceImage: Boolean) {
        processing = true
        try {
            val n = settings.ledCount
            val o = withContext(Dispatchers.Default) { ScanPipeline.process(frames, n, rotationDeg, area) }
            applyOutcome(o, replaceImage, area != null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "Не удалось обработать скан: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            processing = false
        }
    }

    private suspend fun applyOutcome(o: ScanOutcome, replaceImage: Boolean, inRoi: Boolean) {
        val r = o.report
        if (o.anchors.isEmpty()) {
            if (replaceImage) lastFrames = null
            message = if (inRoi) "В рамке светодиоды не найдены" else
                "Светодиоды не найдены. Проверьте: вся лента в кадре, свет приглушён, телефон неподвижен"
            return
        }
        if (replaceImage) {
            val bmp = Bitmap.createBitmap(o.displayArgb, o.width, o.height, Bitmap.Config.ARGB_8888)
            val file = File(getApplication<Application>().filesDir, "scan_frame.png")
            withContext(Dispatchers.IO) { file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            image = bmp.asImageBitmap()
            imageUri = Uri.fromFile(file)
            imageIsScan = true
        }
        anchors = o.anchors.sortedBy { it.led }
        selectedLed = null
        nextLed = firstMissing()
        persist()
        message = buildString {
            append("Найдено ${r.found} из ${r.ledCount}")
            if (r.doubtful > 0) append(", сомнительных ${r.doubtful}")
            if (r.rejected > 0) append(", отброшено выбросов ${r.rejected}")
            append(". Остальные достроены по соседям")
        }
    }

    // рамка «искать только здесь»

    fun startRoi() {
        if (hasScanFrames && !processing) roiMode = true
    }

    fun updateRoi(r: Roi) {
        roi = r
    }

    fun cancelRoi() {
        roiMode = false
        // рамка, которая уже применена, остаётся: её убирает resetRoi
    }

    /** Повторяет расшифровку тех же кадров, но только внутри рамки. Точки заменяются результатом. */
    fun applyRoi() {
        val area = roi ?: return
        val f = lastFrames ?: return
        roiMode = false
        viewModelScope.launch { runProcessing(f, lastRotation, area, replaceImage = false) }
    }

    /** Убирает рамку и расшифровывает те же кадры целиком. */
    fun resetRoi() {
        val f = lastFrames
        roi = null
        roiMode = false
        if (f != null) viewModelScope.launch { runProcessing(f, lastRotation, null, replaceImage = false) }
    }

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
        if (sending || !LedMapper.coversStrip(anchors, n, s.skipFirst)) return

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
        /** Версия протокола скана, с которой работает приложение (SCAN_VERSION в parsing.ino). */
        const val SCAN_PROTOCOL = 1
    }
}

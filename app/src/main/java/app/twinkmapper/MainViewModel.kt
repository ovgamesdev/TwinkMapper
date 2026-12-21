package app.twinkmapper

import android.os.SystemClock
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
import app.twinkmapper.core.Found
import app.twinkmapper.core.GtProtocol
import app.twinkmapper.core.Identity
import app.twinkmapper.core.LedMapper
import app.twinkmapper.core.MapSummary
import app.twinkmapper.core.PreviewLayout
import app.twinkmapper.core.Roi
import app.twinkmapper.core.ScanFrames
import app.twinkmapper.core.ScanOutcome
import app.twinkmapper.core.ScanPipeline
import app.twinkmapper.core.Strip
import app.twinkmapper.core.DevPt
import app.twinkmapper.core.History
import app.twinkmapper.core.Tree3D
import app.twinkmapper.core.TreeMerge
import app.twinkmapper.core.TreeProjection
import app.twinkmapper.core.TreeResult
import app.twinkmapper.core.TreeView
import app.twinkmapper.core.TreeViews
import app.twinkmapper.core.StripBook
import app.twinkmapper.core.TwinkClient
import app.twinkmapper.data.Prefs
import app.twinkmapper.data.Project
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

    private val prefs = Prefs(app).also { it.migrateLegacy() }

    /** Общие настройки (одинаковы для всех лент). */
    var settings by mutableStateOf(prefs.loadSettings())
        private set

    /** Сохранённые ленты; у каждой своя карта светодиодов. */
    var strips by mutableStateOf(prefs.loadStrips())
        private set

    /** Активная лента: её показывают все вкладки, на неё уходят команды и карта. null — лент ещё нет. */
    var activeId by mutableStateOf(prefs.activeId?.takeIf { id -> strips.any { it.id == id } } ?: strips.firstOrNull()?.id)
        private set
    val active: Strip? get() = strips.firstOrNull { it.id == activeId }

    /** Число светодиодов, «первый отключён» и адрес активной ленты; число и признак берутся с прошивки. */
    val ledCount: Int get() = active?.ledCount ?: 0
    val skipFirst: Boolean get() = active?.skipFirst ?: false

    /** Состояние карты каждой ленты для списка лент. */
    var summaries by mutableStateOf<Map<String, MapSummary>>(emptyMap())
        private set

    /** Карта активной ленты отправлена на ленту и после этого не менялась. */
    var mapSent by mutableStateOf(false)
        private set

    /** Идёт добавление ленты по IP. */
    var adding by mutableStateOf(false)
        private set

    var image by mutableStateOf<ImageBitmap?>(null)
        private set

    /** Опорные точки; x, y — доли ширины и высоты фото (0..1). Отсортированы по номеру светодиода. */
    /** Сохранённая 3D-модель текущей ленты. */
    var tree3d by mutableStateOf<Tree3D?>(null)

    var editing by mutableStateOf(false)
        private set
    var photoView by mutableStateOf(false)
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    private data class MapState(val anchors: List<Anchor>, val tree: Tree3D?)

    private val history = History<MapState>()
    private var entry: MapState? = null
    private var dragging = false
    private var dragBase: Tree3D? = null
    var viewYaw = 0f
    var viewPitch = 0f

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
        host = { active?.host.orEmpty() },
        port = { active?.port ?: GtProtocol.DEFAULT_PORT },
        onFound = { onFound(it) },
        onIdentity = { onIdentity(it) },
        onLedCount = { onLedCount(it) },
        onMessage = { message = it },
        stripId = { activeId },
        loadCache = { prefs.loadEffects(it) },
        saveCache = { id, text -> prefs.saveEffects(id, text) },
    )

    /** Открыт экран камеры. */
    var scanScreenOpen by mutableStateOf(false)

    // режим «Ёлка»: ракурсы и результат сшивки живут только в памяти, пока не сохранены как карта
    var treeOpen by mutableStateOf(false)
    var treeViews by mutableStateOf<List<TreeView>>(emptyList())
        private set
    var treeResult by mutableStateOf<TreeResult?>(null)
        private set
    var treeMode by mutableStateOf(TreeProjection.PROJECT)
    var treeTurn by mutableFloatStateOf(0f)
    var treeMirror by mutableStateOf(false)
    private var treeLedCount = 0
        private set

    /** Редактор карты развёрнут на весь экран: без заголовка, переключателя лент и нижней навигации. */
    var editorFullscreen by mutableStateOf(false)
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
    private var projectJob: Job? = null

    /** Карта активной ленты загружена; пока фото декодируется, сохранять нельзя: пустое состояние затёрло бы сохранённую карту. */
    private var projectReady = false

    /** Нельзя менять ленту: идёт отправка, скан или расшифровка. */
    val busy: Boolean get() = sending || processing || scanChecking || scanScreenOpen

    init {
        refreshSummaries()
        loadProjectOf(activeId)
    }

    // ---------- ленты ----------

    private fun storeStrips(list: List<Strip>) {
        strips = list
        prefs.saveStrips(list)
    }

    private fun updateStrip(id: String, f: (Strip) -> Strip) = storeStrips(strips.map { if (it.id == id) f(it) else it })

    /** Делает ленту [id] активной: сохранённая карта прежней уже на диске, карта новой загружается, состояние контроллера сбрасывается. */
    private fun activate(id: String?) {
        activeId = id
        prefs.activeId = id
        device.reset()
        loadProjectOf(id)
    }

    /** Выбор ленты в списке: переключает карту и подключается к ленте. */
    fun selectStrip(id: String) {
        if (id == activeId || strips.none { it.id == id }) return
        if (busy) {
            message = "Дождитесь окончания отправки или скана, потом переключайте ленту"
            return
        }
        activate(id)
        device.refresh()
    }

    fun renameStrip(id: String, raw: String) {
        val cur = strips.firstOrNull { it.id == id } ?: return
        updateStrip(id) { it.copy(name = StripBook.cleanName(raw, cur.name)) }
    }

    /** Убирает ленту из списка вместе с её картой (сама лента не меняется). */
    fun removeStrip(id: String) {
        if (id == activeId && busy) {
            message = "Дождитесь окончания отправки или скана"
            return
        }
        val next = StripBook.pickAfterRemove(strips, id)
        val project = prefs.loadProject(id)
        val wasActive = id == activeId
        storeStrips(strips.filter { it.id != id })
        prefs.saveProject(id, null)
        project?.let { deleteScanFile(it.uri) }
        summaries = summaries - id
        if (wasActive) {
            activate(next)
            if (next != null) device.refresh()
        }
        prefs.saveEffects(id, null)   // после activate: сброс контроллера мог записать кэш заново
    }

    /** Добавление ленты по IP (когда поиск её не видит, например другая подсеть). Число светодиодов берётся с ленты. */
    fun addStripByIp(raw: String) {
        val ip = raw.trim()
        if (ip.isEmpty() || adding) return
        viewModelScope.launch {
            adding = true
            try {
                val (cfg, id) = device.probe(ip, GtProtocol.DEFAULT_PORT)
                val r = StripBook.upsert(strips, ip, id)
                applyUpsert(r)
                updateStrip(r.id) { it.copy(ledCount = cfg.ledCount.coerceIn(1, GtProtocol.MAX_LEDS)) }
                val name = strips.first { it.id == r.id }.name
                if (r.id != activeId) activate(r.id)
                device.refresh()
                message = if (r.added) "Лента добавлена: $name" else "Такая лента уже есть: $name"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = describe(e, ip, GtProtocol.DEFAULT_PORT)
            } finally {
                adding = false
            }
        }
    }

    /** Применяет результат [StripBook.upsert]: сохраняет список и переносит карту, если лента сменила id. */
    private fun applyUpsert(r: StripBook.Upsert) {
        storeStrips(r.strips)
        r.rekeyedFrom?.let { old ->
            prefs.moveProject(old, r.id)
            prefs.uploaded(old)?.let { prefs.setUploaded(r.id, it) }
            prefs.sent3d(old)?.let { prefs.setSent3d(r.id, it) }
            summaries = summaries.mapKeys { if (it.key == old) r.id else it.key }
            if (activeId == old) {
                activeId = r.id
                prefs.activeId = r.id
            }
        }
    }

    /** Поиск нашёл ленты: добавляем новые, обновляем IP известных. Если активной ленты не было, берём первую найденную. */
    private fun onFound(found: List<Found>) {
        val before = strips.size
        found.forEach { applyUpsert(StripBook.upsert(strips, it.ip, it.identity)) }
        val added = strips.size - before
        if (active == null) {
            val f = found.first()
            activate(StripBook.idOf(f.identity, f.ip)) // подключение к ней запустит сам поиск
        }
        val a = active
        val activeSeen = a != null && found.any { StripBook.idOf(it.identity, it.ip) == a.id }
        message = when {
            added > 0 -> "Найдено лент: ${found.size}, новых: $added"
            a != null && !activeSeen -> "Лента «${a.name}» не ответила на поиск"
            else -> null
        } ?: message
    }

    /** Активная лента назвала себя: сверяем, что по этому адресу та самая лента, и берём с прошивки «первый отключён». */
    private fun onIdentity(id: Identity) {
        val a = active ?: return
        if (a.hasChipId && id.chipId == null) return // прошивку откатили на старую: ленту уже знаем, дубликат не заводим
        if (a.hasChipId && StripBook.idOf(id, a.host) != a.id) {
            message = "По адресу ${a.host} отвечает другая лента, не «${a.name}». Нажмите «Найти ленты»"
            device.reset()
            return
        }
        applyUpsert(StripBook.upsert(strips, a.host, id, a.port))
        if (skipFirst && nextLed == 0 && ledCount > 1 && anchors.none { it.led == 0 }) nextLed = 1
        persist(changed = false)
    }

    /** Число светодиодов активной ленты с прошивки. Если оно изменилось, готовая карта могла устареть. */
    private fun onLedCount(n: Int, warn: Boolean = true) {
        val a = active ?: return
        val v = n.coerceIn(1, GtProtocol.MAX_LEDS)
        if (v == a.ledCount) return
        val hadMap = anchors.isNotEmpty()
        updateStrip(a.id) { it.copy(ledCount = v) }
        nextLed = min(nextLed, v)
        if (skipFirst && v > 1 && nextLed == 0) nextLed = 1
        persist(changed = hadMap)
        if (warn && hadMap) message = "На ленте «${a.name}» теперь $v светодиодов (было ${a.ledCount}). Проверьте карту и отправьте заново"
    }

    /** Старая прошивка не сообщает, отключён ли первый светодиод; тогда это отмечается вручную. */
    fun setSkipFirst(skip: Boolean) {
        val a = active ?: return
        if (a.skipFirstFromFirmware) return
        updateStrip(a.id) { it.copy(manualSkipFirst = skip) }
        if (skip && nextLed == 0 && a.ledCount > 1) nextLed = 1
        persist(changed = false)
    }

    private fun summaryOf(strip: Strip, p: Project?): MapSummary? =
        p?.let { MapSummary(it.anchors.count { a -> a.led in 0 until strip.ledCount }, strip.ledCount, it.sent) }

    private fun refreshSummaries() {
        summaries = strips.mapNotNull { s -> summaryOf(s, prefs.loadProject(s.id))?.let { s.id to it } }.toMap()
    }

    // ---------- карта активной ленты ----------

    /** Загружает карту ленты [id] (или пустое состояние, если её нет или лент нет вообще). */
    private fun loadProjectOf(id: String?) {
        projectJob?.cancel()
        image = null
        imageUri = null
        anchors = emptyList()
        selectedLed = null
        nextLed = 0
        mapSent = false
        lastFrames = null
        imageIsScan = false
        roi = null
        roiMode = false
        projectReady = false
        treeOpen = false
        clearTree()
        editing = false
        photoView = false
        history.clear()
        refreshHistory()
        tree3d = runCatching { Tree3D.decode(tree3dFile().readText()) }.getOrNull()

        val p = id?.let { prefs.loadProject(it) }
        if (p == null) {
            nextLed = firstLed()
            projectReady = true
            return
        }
        projectJob = viewModelScope.launch {
            val uri = Uri.parse(p.uri)
            val bmp = try {
                withContext(Dispatchers.IO) { decode(uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (activeId != id) return@launch // пока декодировали, переключились на другую ленту
            if (bmp != null) {
                image = bmp
                imageUri = uri
                anchors = p.anchors
                nextLed = p.nextLed
                mapSent = p.sent
            } else {
                nextLed = firstLed()
                message = "Фото карты ленты «${active?.name}» больше недоступно. Откройте фото или отсканируйте ленту заново"
            }
            projectReady = true
        }
    }

    private fun scanFile(): File {
        val key = (activeId ?: "strip").filter { it.isLetterOrDigit() }
        return File(getApplication<Application>().filesDir, "scan_$key.png")
    }

    /** Снимок скана лежит в файле приложения; при удалении ленты удаляем и его (фото из галереи не трогаем). */
    private fun deleteScanFile(uri: String) {
        val u = Uri.parse(uri)
        if (u.scheme != "file") return
        val f = File(u.path ?: return)
        if (f.parentFile == getApplication<Application>().filesDir) f.delete()
    }

    fun messageShown() {
        message = null
    }

    // ---------- фото ----------

    fun openImage(uri: Uri) {
        val owner = activeId ?: return
        try {
            getApplication<Application>().contentResolver
                .takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // не все провайдеры дают постоянный доступ — тогда после перезапуска фото придётся открыть заново
        }
        viewModelScope.launch {
            try {
                val bmp = withContext(Dispatchers.IO) { decode(uri) }
                if (activeId != owner) return@launch // за время загрузки переключили ленту: фото не её
                projectReady = true
                image = bmp
                imageUri = uri
                anchors = emptyList()
                selectedLed = null
                nextLed = firstLed()
                lastFrames = null
                history.clear()
                refreshHistory()
                editing = false
                photoView = true
                writeTree3d(null)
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

    private fun state() = MapState(anchors, tree3d)

    private fun refreshHistory() {
        canUndo = history.canUndo
        canRedo = history.canRedo
    }

    private fun record() {
        history.record(state())
        refreshHistory()
    }

    private fun writeTree3d(model: Tree3D?) {
        tree3d = model
        runCatching { if (model == null) tree3dFile().delete() else tree3dFile().writeText(model.encode()) }
    }

    private fun apply(s: MapState) {
        if (s.tree !== tree3d) writeTree3d(s.tree)
        if (s.anchors !== anchors) {
            anchors = s.anchors
            nextLed = firstMissing()
            persist()
        }
        selectedLed = null
        refreshHistory()
    }

    fun startEdit() {
        history.clear()
        refreshHistory()
        entry = state()
        photoView = tree3d == null || photoView
        editing = true
    }

    fun finishEdit() {
        editing = false
        roiMode = false
    }

    fun revertEdit() {
        entry?.let { apply(it) }
        history.clear()
        refreshHistory()
        finishEdit()
    }

    fun undo() { history.undo(state())?.let { apply(it) } }
    fun redo() { history.redo(state())?.let { apply(it) } }

    fun drag3d(du: Float, dv: Float) {
        val led = selectedLed ?: return
        val base = dragBase ?: tree3d?.also { record(); dragBase = it } ?: return
        tree3d = base.move(led, du, dv, viewYaw, viewPitch)
    }

    fun drag3dEnd() {
        dragBase = null
        writeTree3d(tree3d)
    }

    fun setFront(yaw: Float) {
        val model = tree3d ?: return
        record()
        writeTree3d(model.turned(yaw))
        message = "Перёд задан. Отправьте 3D на ленту"
    }

    fun placeBetween() {
        val led = selectedLed ?: return
        val next = tree3d?.between(led) ?: run { message = "Нужны верные соседи с обеих сторон"; return }
        record()
        writeTree3d(next)
    }

    fun select(led: Int?) {
        selectedLed = led
    }

    /** Тап по пустому месту: ставит светодиод [nextLed] сюда. */
    fun tapEmpty(nx: Float, ny: Float) {
        val n = ledCount
        val led = nextLed
        if (led !in 0 until n) {
            selectedLed = null
            return
        }
        record()
        anchors = (anchors.filter { it.led != led } + Anchor(led, nx, ny)).sortedBy { it.led }
        selectedLed = led
        nextLed = if (led >= n - 1) n else min(led + settings.step, n - 1)
        persist()
    }

    fun moveAnchor(led: Int, nx: Float, ny: Float) {
        if (!dragging) {
            record()
            dragging = true
        }
        anchors = anchors.map { if (it.led == led) Anchor(led, nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f), Anchor.MANUAL) else it }
    }

    /** Вызывается, когда палец отпущен после перетаскивания. */
    fun moveFinished() {
        dragging = false
        persist()
    }

    fun deleteSelected() {
        val led = selectedLed ?: return
        record()
        anchors = anchors.filter { it.led != led }
        selectedLed = null
        nextLed = led // освободившийся номер можно сразу поставить заново
        persist()
    }

    fun clearAll() {
        record()
        anchors = emptyList()
        selectedLed = null
        nextLed = firstLed()
        persist()
    }

    /** Убирает точки, помеченные сомнительными (выбросы, отражения); пропуск достроится по соседям. */
    fun removeDoubtful() {
        val bad = anchors.count { it.kind == Anchor.DOUBTFUL }
        if (bad == 0) return
        record()
        anchors = anchors.filter { it.kind != Anchor.DOUBTFUL }
        if (selectedLed != null && anchors.none { it.led == selectedLed }) selectedLed = null
        nextLed = firstMissing()
        persist()
        message = "Убрано сомнительных точек: $bad. Положения достроены по соседям"
    }

    /** Сколько точек выйдет за пределы ленты, если сдвинуть номера на [delta] (для предпросмотра). */
    fun shiftLost(delta: Int): Int = LedMapper.shiftLost(anchors, delta, ledCount)

    /**
     * Сдвигает номера всех точек на [delta], не трогая их положение на фото: так не нужно расставлять точки
     * заново, если лента изменилась (например, отключили нулевой светодиод). Вышедшие за ленту точки удаляются.
     */
    fun shiftNumbers(delta: Int) {
        if (delta == 0 || anchors.isEmpty() || sending) return
        record()
        val lost = LedMapper.shiftLost(anchors, delta, ledCount)
        val sel = selectedLed
        anchors = LedMapper.shiftNumbers(anchors, delta, ledCount)
        selectedLed = sel?.plus(delta)?.takeIf { l -> anchors.any { it.led == l } }
        nextLed = firstMissing()
        persist()
        message = "Номера точек сдвинуты на ${LedMapper.signed(delta)}" +
            if (lost > 0) ". Вышло за пределы ленты и удалено точек: $lost" else ""
    }

    /** Номер, с которого начинается расстановка: №1, если первый светодиод отключён. */
    private fun firstLed(): Int = if (skipFirst && ledCount > 1) 1 else 0

    private fun firstMissing(): Int {
        val n = ledCount
        val have = anchors.mapTo(HashSet()) { it.led }
        return (firstLed() until n).firstOrNull { it !in have } ?: n
    }

    fun changeNextLed(v: Int) {
        nextLed = v.coerceIn(0, max(ledCount - 1, 0))
    }

    fun setStep(step: Int) = updateSettings(settings.copy(step = step))

    fun updateSettings(s: Settings) {
        val fixed = s.copy(
            intervalMs = s.intervalMs.coerceIn(60, 1000),
            scanSlotMs = s.scanSlotMs.coerceIn(40, 250),
            scanBri = s.scanBri.coerceIn(1, 255),
        )
        val flipChanged = fixed.flipY != settings.flipY
        settings = fixed
        prefs.saveSettings(fixed)
        persist(changed = flipChanged) // направление Y меняет координаты, отправленная карта перестаёт совпадать
    }

    /**
     * Сохраняет карту активной ленты. [changed]: точки или их пересчёт изменились, ранее отправленная карта
     * больше не совпадает с лентой.
     */
    private fun persist(changed: Boolean = true) {
        val id = activeId ?: return
        val uri = imageUri ?: return
        if (!projectReady) return
        if (changed) mapSent = false
        prefs.saveProject(id, Project(uri.toString(), anchors, nextLed, mapSent))
        val a = active ?: return
        summaries = summaries + (id to MapSummary(anchors.count { it.led in 0 until a.ledCount }, a.ledCount, mapSent))
    }

    // ---------- скан камерой ----------

    /** Проверяет ленту (число светодиодов, версию протокола скана) и открывает камеру. */
    var scanSetupOpen by mutableStateOf(false)
    var helpOpen by mutableStateOf(false)

    fun confirmScanSetup(bri: Int) {
        scanSetupOpen = false
        updateSettings(settings.copy(scanBri = bri, scanSetupDone = true))
        startScanFlow()
    }

    fun closeHelp() {
        helpOpen = false
        if (!settings.helpSeen) updateSettings(settings.copy(helpSeen = true))
    }

    fun startScanFlow() {
        if (scanChecking || sending || processing) return
        if (active != null && !settings.scanSetupDone) {
            scanSetupOpen = true
            return
        }
        val s = active ?: run {
            message = "Сначала выберите ленту на вкладке «Лента»"
            return
        }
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
                            onLedCount(count, warn = false) // скан всё равно заменит карту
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
        if (treeOpen) {
            viewModelScope.launch { addTreeView(frames, rotationDeg) }
            return
        }
        lastFrames = frames
        lastRotation = rotationDeg
        roi = null
        roiMode = false
        viewModelScope.launch { runProcessing(frames, rotationDeg, null, replaceImage = true) }
    }

    private suspend fun runProcessing(frames: ScanFrames, rotationDeg: Int, area: Roi?, replaceImage: Boolean) {
        processing = true
        try {
            val n = ledCount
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
            val file = scanFile()
            withContext(Dispatchers.IO) { file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            image = bmp.asImageBitmap()
            imageUri = Uri.fromFile(file)
            imageIsScan = true
        }
        anchors = o.anchors.sortedBy { it.led }
        history.clear()
        refreshHistory()
        photoView = true
        writeTree3d(null)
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

    // ---------- ёлка: несколько ракурсов ----------

    private fun tree3dFile() = File(
        getApplication<Application>().filesDir,
        "tree3d_" + (activeId ?: "strip").filter { it.isLetterOrDigit() } + ".txt",
    )

    fun saveTree3d() {
        val result = treeResult ?: return
        val model = Tree3D.from(result, treeTurn.toDouble(), treeMirror)
        runCatching { tree3dFile().writeText(model.encode()) }
            .onSuccess { tree3d = model; message = "3D-модель сохранена" }
            .onFailure { message = "Не удалось сохранить 3D-модель: ${it.message}" }
    }

    var highlightOn by mutableStateOf(false)
        private set

    suspend fun sendHighlight(led: Int?) {
        val strip = active ?: return
        withContext(Dispatchers.IO) { runCatching { TwinkClient(strip.host, strip.port).highlight(led) } }
    }

    fun toggleHighlight() {
        if (highlightOn) {
            highlightOn = false
            viewModelScope.launch { sendHighlight(null) }
            return
        }
        val strip = active ?: return
        viewModelScope.launch {
            val caps = withContext(Dispatchers.IO) {
                runCatching { TwinkClient(strip.host, strip.port).queryIdentity()?.caps }.getOrNull()
            }
            if (caps != null && caps and GtProtocol.CAP_HIGHLIGHT != 0) highlightOn = true
            else message = "Подсветка недоступна: лента не отвечает или нужно обновить прошивку"
        }
    }

    private var uploadRevision by mutableStateOf(0)

    fun uploadedKind(id: String): String? {
        uploadRevision // чтение подписывает экран на изменения
        return prefs.uploaded(id)
    }

    private fun crcOf(model: Tree3D) = GtProtocol.xyCrc16(
        GtProtocol.xyBytes(model.points.map { DevPt(it.x, it.y) }) + ByteArray(model.points.size) { model.points[it].z.toByte() },
    )

    private val stripStateAt = HashMap<String, Long>()

    /** Спрашивает ленту, что на ней; старая прошивка не ответит, тогда остаётся память телефона. */
    suspend fun refreshStripState(strip: Strip) {
        if (busy) return
        val key = strip.id + "@" + strip.host
        val last = stripStateAt[key]
        if (last != null && SystemClock.elapsedRealtime() - last < STRIP_STATE_MS) return
        val query = { runCatching { TwinkClient(strip.host, strip.port).query3d() }.getOrNull() }
        // прошивка отбрасывает частые пакеты только своих клиентов, поэтому очередь нужна лишь активной ленте:
        // молчащая соседняя лента не должна её задерживать
        val state = if (strip.id == activeId) device.queued(query) else withContext(Dispatchers.IO) { query() }
        stripStateAt[key] = SystemClock.elapsedRealtime()
        val (on, crc) = state ?: return
        if (on) {
            prefs.setDeviceCrc(strip.id, crc)
            markUploaded(strip.id, "3d")
        } else if (prefs.uploaded(strip.id) == "3d") {
            markUploaded(strip.id, "flat")
        }
    }

    private class ModelInfo(val stamp: Any?, val points: Int, val crc: Int, val hash: Int)
    private val modelInfos = HashMap<String, ModelInfo>()

    /** Сведения о 3D-модели ленты; файл читается и разбирается, только когда он изменился. */
    private fun modelInfo(id: String): ModelInfo? {
        val file = File(getApplication<Application>().filesDir, "tree3d_" + id.filter { it.isLetterOrDigit() } + ".txt")
        val current = if (id == activeId) tree3d else null
        if (id == activeId && current == null) return null
        val stamp: Any = current ?: (file.lastModified() to file.length())
        modelInfos[id]?.let { if (it.stamp == stamp) return it }
        val model = current ?: runCatching { Tree3D.decode(file.readText()) }.getOrNull() ?: return null
        return ModelInfo(stamp, model.points.size, crcOf(model), model.encode().hashCode()).also { modelInfos[id] = it }
    }

    /** Строка о карте для ленты с 3D; null - на ленте не 3D, показывается плоская карта. */
    fun map3dLine(id: String): String? {
        if (uploadedKind(id) != "3d") return null
        val model = modelInfo(id)
        val device = prefs.deviceCrc(id)
        val sent = prefs.sent3d(id)
        return when {
            model == null -> "3D-модель в приложении не сохранена"
            if (device != null) device == model.crc else sent == null || sent == model.hash -> "Карта 3D: ${model.points} точек · отправлена на ленту"
            else -> "Карта 3D: ${model.points} точек · отличается от той, что на ленте"
        }
    }

    private fun markUploaded(id: String, kind: String) {
        prefs.setUploaded(id, kind)
        uploadRevision++
    }

    fun sendTree3d(model: Tree3D) {
        val strip = active ?: return
        if (processing) return
        viewModelScope.launch {
            processing = true
            message = try {
                withContext(Dispatchers.IO) { TwinkClient(strip.host, strip.port).upload3d(model) }
                prefs.setSent3d(strip.id, model.encode().hashCode())
                prefs.setDeviceCrc(strip.id, crcOf(model))
                markUploaded(strip.id, "3d")
                if (activeId == strip.id) persist() // плоская карта на ленте больше не актуальна
                "3D-карта записана на ленту"
            } catch (e: Exception) {
                e.message ?: "Не удалось отправить"
            } finally {
                processing = false
            }
        }
    }

    /** Номер ракурса, который переснимается; null - добавляется новый. */
    var retake: Int? = null

    private fun viewsFile() = File(
        getApplication<Application>().filesDir,
        "tree_views_" + (activeId ?: "strip").filter { it.isLetterOrDigit() } + ".txt",
    )

    private fun saveViews() {
        runCatching {
            if (treeViews.isEmpty()) viewsFile().delete() else viewsFile().writeText(TreeViews.encode(treeLedCount, treeViews))
        }
    }

    fun deleteAllViews() {
        clearTree()
        saveViews()
    }

    fun openTree() {
        if (treeLedCount != ledCount) clearTree()
        if (treeViews.isEmpty()) {
            runCatching { TreeViews.decode(viewsFile().readText()) }.getOrNull()
                ?.takeIf { it.first == ledCount }
                ?.let { treeViews = it.second; treeLedCount = it.first }
        }
        tree3d = runCatching { Tree3D.decode(tree3dFile().readText()) }.getOrNull()
            ?.takeIf { it.points.size == ledCount }
        treeOpen = true
    }

    fun clearTree() {
        treeViews = emptyList()
        treeResult = null
        treeTurn = 0f
    }

    fun removeTreeView(index: Int) {
        treeViews = treeViews.filterIndexed { i, _ -> i != index }
        treeResult = null
        saveViews()
    }

    private suspend fun addTreeView(frames: ScanFrames, rotationDeg: Int) {
        processing = true
        try {
            val n = ledCount
            if (treeLedCount != n) clearTree()
            treeLedCount = n
            val o = withContext(Dispatchers.Default) { ScanPipeline.process(frames, n, rotationDeg, null) }
            if (o.anchors.size < 8) {
                // цифры для разбора неудачи: сколько кадра осветила вспышка и насколько светло без ленты
                val lit = frames.on.indices.count { (frames.on[it].toInt() and 0xFF) - (frames.off[it].toInt() and 0xFF) >= 18 }
                val dark = frames.off.sumOf { it.toInt() and 0xFF } / frames.off.size
                message = "Найдено только ${o.anchors.size}: ракурс не добавлен. " +
                    "Вспышка осветила ${lit * 100 / frames.on.size}% кадра, фон $dark из 255"
                return
            }
            val view = TreeView(o.width, o.height, o.anchors)
            val at = retake?.takeIf { it in treeViews.indices }
            // пересъёмка встаёт на место старого ракурса: порядок обхода важен для сшивки
            treeViews = if (at == null) treeViews + view else treeViews.mapIndexed { i, old -> if (i == at) view else old }
            retake = null
            treeResult = null
            saveViews()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "Не удалось обработать скан: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            processing = false
        }
    }

    fun buildTree() {
        if (processing) return
        val views = treeViews
        val n = treeLedCount
        viewModelScope.launch {
            processing = true
            try {
                val result = withContext(Dispatchers.Default) { TreeMerge.merge(views, n) }
                if (treeViews !== views) return@launch
                treeResult = result
                if (result == null) message = "Ракурсы не сшиваются: у соседних должны быть общие светодиоды. Добавьте ракурс между ними"
            } finally {
                processing = false
            }
        }
    }

    /** Найденные точки всех ракурсов текстом: по ним можно повторить сшивку вне телефона. */
    fun treeDump(): String = buildString {
        appendLine("n=$treeLedCount")
        treeViews.forEach { v ->
            appendLine("view ${v.width} ${v.height}")
            v.anchors.forEach { appendLine("${it.led},${it.x},${it.y},${it.kind}") }
        }
    }

    /** Записывает результат как обычную карту ленты: дальше её можно поправить и отправить. */
    fun saveTree() {
        val result = treeResult ?: return
        val owner = activeId ?: return
        val map = TreeMerge.layout(result, treeMode, treeTurn.toDouble(), treeMirror)
        viewModelScope.launch {
            processing = true
            try {
                val bmp = Bitmap.createBitmap(map.width, map.height, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(0xFF101418.toInt())
                val file = scanFile()
                withContext(Dispatchers.IO) { file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                if (activeId != owner) return@launch
                projectJob?.cancel()
                image = bmp.asImageBitmap()
                imageUri = Uri.fromFile(file)
                imageIsScan = false
                lastFrames = null
                roi = null
                roiMode = false
                anchors = map.anchors
                selectedLed = null
                projectReady = true
                nextLed = firstMissing()
                persist()
                treeOpen = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Не удалось сохранить карту: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                processing = false
            }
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

    /**
     * Раскладка светодиодов активной ленты для предпросмотра эффектов: те же координаты, что уходят на ленту.
     * null, если карта ещё не расставлена целиком (или фото нет): тогда показывается условная сетка.
     */
    fun previewLayout(): PreviewLayout? {
        // на ленте 3D: предпросмотр по той же модели
        val model = tree3d
        if (model != null && model.points.size == ledCount && activeId?.let { uploadedKind(it) } == "3d") {
            val p = model.points
            return PreviewLayout(IntArray(p.size) { p[it].x }, IntArray(p.size) { p[it].y }, z = IntArray(p.size) { p[it].z })
        }
        val img = image ?: return null
        val a = active ?: return null
        val n = a.ledCount
        if (n < 2 || !LedMapper.coversStrip(anchors, n, a.skipFirst)) return null
        val px = anchors.map { Anchor(it.led, it.x * img.width, it.y * img.height) }
        val dev = LedMapper.toDevice(LedMapper.interpolate(px, n) ?: return null, settings.flipY)
        val xs = IntArray(n) { dev[it].x }
        val ys = IntArray(n) { dev[it].y }
        // mm.w и mm.h прошивки: размах координат (встроенные градиенты делят на высоту)
        return PreviewLayout(xs, ys, maxOf(1, xs.max() - xs.min()), maxOf(1, ys.max() - ys.min()))
    }

    // ---------- лента ----------

    fun send() {
        val img = image ?: return
        val a = active ?: return
        val s = settings
        val n = a.ledCount
        if (sending || !LedMapper.coversStrip(anchors, n, a.skipFirst)) return

        val px = anchors.map { Anchor(it.led, it.x * img.width, it.y * img.height) }
        val dev = LedMapper.toDevice(LedMapper.interpolate(px, n)!!, s.flipY)
        val client = TwinkClient(a.host, a.port)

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
                mapSent = true
                persist(changed = false)
                markUploaded(a.id, "flat")
                message = "Готово: координаты $n светодиодов записаны в ленту «${a.name}»"
            } catch (e: CancellationException) {
                message = if (client.usedFastPath) {
                    "Отправка прервана. Координаты в ленте не изменились"
                } else {
                    "Отправка прервана. Лента осталась в режиме калибровки — отправьте заново или перезапустите питание"
                }
                throw e
            } catch (e: Exception) {
                message = describe(e, a.host, a.port) +
                    if (client.usedFastPath) ". Координаты в ленте не изменились" else ". Если лента погасла — отправьте заново или перезапустите питание"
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
        const val STRIP_STATE_MS = 30_000L
        const val MAX_IMAGE_SIDE = 2560
        /** Версия протокола скана, с которой работает приложение (SCAN_VERSION в parsing.ino). */
        const val SCAN_PROTOCOL = 1
    }
}

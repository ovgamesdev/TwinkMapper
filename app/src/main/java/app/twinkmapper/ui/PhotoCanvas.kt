package app.twinkmapper.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.twinkmapper.core.Anchor
import app.twinkmapper.core.Pt
import app.twinkmapper.core.Roi
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class Gesture { PointPending, Pending, Dragging, Transform }

private val SelectedColor = Color(0xFFFFEB3B)
private val AnchorColor = Color(0xFF00E5FF)
private val LedDotColor = Color(0xFFFFB300)
private val DetectedColor = Color(0xFF69F0AE)
private val DoubtfulColor = Color(0xFFFF5252)
private val RoiColor = Color(0xFFFFFFFF)

/** Подписи у каждой точки только пока их немного; потом только у выбранной, сомнительных и каждой десятой. */
private const val ALL_LABELS_UP_TO = 40

/**
 * Фото с точками светодиодов.
 *  - тап по пустому месту — поставить светодиод ([onTapEmpty], координаты в долях фото);
 *  - палец на точке — выбрать её, потянуть — переместить;
 *  - щипок двумя пальцами или протяжка по пустому месту — масштаб и сдвиг.
 */
@Composable
fun PhotoCanvas(
    image: ImageBitmap?,
    anchors: List<Anchor>,
    path: List<Pt>?,
    selectedLed: Int?,
    onSelect: (Int?) -> Unit,
    onTapEmpty: (Float, Float) -> Unit,
    onMove: (Int, Float, Float) -> Unit,
    onMoveEnd: () -> Unit,
    modifier: Modifier = Modifier,
    roiMode: Boolean = false,
    roi: Roi? = null,
    onRoi: (Roi) -> Unit = {},
    refitKey: Any? = null,
) {
    val textMeasurer = rememberTextMeasurer(cacheSize = 512)
    val labelStyle = remember { TextStyle(color = Color.White, fontSize = 12.sp, background = Color(0xAA000000)) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }      // пикселей экрана на пиксель фото
    var origin by remember { mutableStateOf(Offset.Zero) } // левый верхний угол фото на экране
    var readyFor by remember { mutableStateOf<ImageBitmap?>(null) } // фото, под которое выставлены scale/origin

    val imgW = image?.width?.toFloat() ?: 1f
    val imgH = image?.height?.toFloat() ?: 1f
    val fit = if (viewSize.width > 0 && viewSize.height > 0) min(viewSize.width / imgW, viewSize.height / imgH) else 1f

    // вид сбрасывается при смене фото и при первом измерении, но не при каждом изменении размера
    LaunchedEffect(image, viewSize == IntSize.Zero) {
        if (viewSize != IntSize.Zero) {
            scale = fit
            origin = Offset((viewSize.width - imgW * fit) / 2f, (viewSize.height - imgH * fit) / 2f)
            readyFor = image
        }
    }

    // при смене refitKey (например, полноэкранный режим) вид подгоняется под новый размер, когда он уже известен
    var refitSeen by remember { mutableStateOf(refitKey) }
    LaunchedEffect(viewSize) {
        if (refitSeen != refitKey && viewSize != IntSize.Zero) {
            scale = fit
            origin = Offset((viewSize.width - imgW * fit) / 2f, (viewSize.height - imgH * fit) / 2f)
            refitSeen = refitKey
        }
    }

    val imageNow by rememberUpdatedState(image)
    val anchorsNow by rememberUpdatedState(anchors)
    val onSelectNow by rememberUpdatedState(onSelect)
    val onTapEmptyNow by rememberUpdatedState(onTapEmpty)
    val onMoveNow by rememberUpdatedState(onMove)
    val onMoveEndNow by rememberUpdatedState(onMoveEnd)
    val fitNow by rememberUpdatedState(fit)
    val roiModeNow by rememberUpdatedState(roiMode)
    val onRoiNow by rememberUpdatedState(onRoi)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { viewSize = it }
            .pointerInput(Unit) {
                val hitRadius = 24.dp.toPx()

                fun toScreen(nx: Float, ny: Float) =
                    Offset(origin.x + nx * imgW * scale, origin.y + ny * imgH * scale)

                fun toNorm(p: Offset) =
                    Offset((p.x - origin.x) / (imgW * scale), (p.y - origin.y) / (imgH * scale))

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (imageNow == null) return@awaitEachGesture

                    if (roiModeNow) {
                        // рамка: тянем палец по фото, углы — точка касания и текущая точка
                        val a = toNorm(down.position)
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.first()
                            val b = toNorm(c.position)
                            onRoiNow(
                                Roi(
                                    min(a.x, b.x).coerceIn(0f, 1f), min(a.y, b.y).coerceIn(0f, 1f),
                                    max(a.x, b.x).coerceIn(0f, 1f), max(a.y, b.y).coerceIn(0f, 1f),
                                ),
                            )
                            event.changes.forEach { it.consume() }
                            if (event.changes.none { it.pressed }) break
                        }
                        return@awaitEachGesture
                    }
                    val slop = viewConfiguration.touchSlop

                    val hit = anchorsNow
                        .map { it to (toScreen(it.x, it.y) - down.position).getDistance() }
                        .filter { it.second <= hitRadius }
                        .minByOrNull { it.second }?.first
                    val grab = if (hit != null) toScreen(hit.x, hit.y) - down.position else Offset.Zero
                    if (hit != null) onSelectNow(hit.led)

                    var mode = if (hit != null) Gesture.PointPending else Gesture.Pending
                    var travelled = 0f

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) {
                            when (mode) {
                                Gesture.Pending -> {
                                    val n = toNorm(down.position)
                                    if (n.x in 0f..1f && n.y in 0f..1f) onTapEmptyNow(n.x, n.y) else onSelectNow(null)
                                }
                                Gesture.Dragging -> onMoveEndNow()
                                else -> {}
                            }
                            break
                        }
                        if (pressed > 1) {
                            if (mode == Gesture.Dragging) onMoveEndNow()
                            mode = Gesture.Transform
                        }

                        if (mode == Gesture.PointPending || mode == Gesture.Pending) {
                            travelled += event.changes.first().positionChange().getDistance()
                            if (travelled > slop) {
                                mode = if (mode == Gesture.PointPending) Gesture.Dragging else Gesture.Transform
                            }
                        }

                        when (mode) {
                            Gesture.Dragging -> {
                                val c = event.changes.first()
                                val n = toNorm(c.position + grab)
                                onMoveNow(hit!!.led, n.x, n.y)
                                c.consume()
                            }
                            Gesture.Transform -> {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val centroid = event.calculateCentroid()
                                if (centroid != Offset.Unspecified) {
                                    val newScale = (scale * zoom).coerceIn(fitNow * 0.5f, fitNow * 20f)
                                    val k = newScale / scale
                                    origin = centroid - (centroid - origin) * k + pan
                                    scale = newScale
                                }
                                event.changes.forEach { it.consume() }
                            }
                            else -> {}
                        }
                    }
                }
            },
    ) {
        val img = image ?: return@Canvas
        if (readyFor !== img) return@Canvas // до первой раскладки scale/origin ещё не выставлены
        val w = imgW * scale
        val h = imgH * scale
        drawImage(
            image = img,
            dstOffset = IntOffset(origin.x.roundToInt(), origin.y.roundToInt()),
            dstSize = IntSize(w.roundToInt(), h.roundToInt()),
            filterQuality = FilterQuality.Medium,
        )

        fun toScreen(nx: Float, ny: Float) = Offset(origin.x + nx * w, origin.y + ny * h)

        // путь ленты и положения всех светодиодов (интерполяция между опорными точками)
        if (path != null && path.size > 1) {
            val p = Path()
            path.forEachIndexed { i, q ->
                val o = toScreen(q.x, q.y)
                if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y)
            }
            drawPath(p, Color(0x99FFFFFF), style = Stroke(width = 2.dp.toPx()))
        }
        path?.forEach { q -> drawCircle(LedDotColor, radius = 2.5.dp.toPx(), center = toScreen(q.x, q.y)) }

        // опорные точки: вручную — голубые, найденные сканом — зелёные, сомнительные — красные
        val many = anchors.size > ALL_LABELS_UP_TO
        anchors.forEach { a ->
            val c = toScreen(a.x, a.y)
            val r = (if (many && a.kind != Anchor.MANUAL) 5.dp else 9.dp).toPx()
            val margin = r * 4
            if (c.x < -margin || c.y < -margin || c.x > size.width + margin || c.y > size.height + margin) return@forEach
            val selected = a.led == selectedLed
            val color = when {
                selected -> SelectedColor
                a.kind == Anchor.DOUBTFUL -> DoubtfulColor
                a.kind == Anchor.DETECTED -> DetectedColor
                else -> AnchorColor
            }
            drawCircle(Color.Black, radius = r + 2.dp.toPx(), center = c)
            drawCircle(color, radius = if (selected) r + 2.dp.toPx() else r, center = c, style = Stroke(width = 2.5.dp.toPx()))
            val showLabel = !many || selected || a.kind == Anchor.DOUBTFUL || a.led % 10 == 0
            if (showLabel) {
                // drawText(textMeasurer, text, topLeft) берёт ширину как «ширина холста - topLeft.x»
                // и падает, если подпись правее края; готовый TextLayoutResult этого не требует
                val label = textMeasurer.measure(a.led.toString(), labelStyle)
                drawText(label, topLeft = c + Offset(r + 4.dp.toPx(), -r - 4.dp.toPx()))
            }
        }

        // рамка «искать только здесь»
        if (roi != null) {
            val tl = toScreen(roi.left, roi.top)
            val br = toScreen(roi.right, roi.bottom)
            val sz = Size(br.x - tl.x, br.y - tl.y)
            drawRect(RoiColor.copy(alpha = 0.12f), topLeft = tl, size = sz)
            drawRect(RoiColor, topLeft = tl, size = sz, style = Stroke(width = 2.dp.toPx()))
        }
    }
}

@file:OptIn(ExperimentalCamera2Interop::class)

package app.twinkmapper.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.twinkmapper.BuildConfig
import app.twinkmapper.core.GtProtocol
import app.twinkmapper.core.ScanDecoder
import app.twinkmapper.core.ScanFrames
import app.twinkmapper.core.ScanRecorder
import app.twinkmapper.core.ScanResolver
import app.twinkmapper.core.TwinkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt

class ScanNotFoundException : IOException(
    "Скан не найден в записи. Проверьте: вся лента в кадре, свет приглушён, телефон не двигается резко, лента включена",
)

/**
 * Камера для быстрого скана: превью, поток кадров яркости (Y) и сам сеанс съёмки.
 *
 * Сеанс: фиксируем экспозицию и баланс белого, пишем кадры в [ScanRecorder], отправляем ленте команду скана,
 * ждём конца последовательности и просим рекордер найти момент старта по самому коду.
 * Вызывать [bind] и [release] из главного потока.
 */
class ScanCapture(private val context: Context) {

    class Captured(val frames: ScanFrames, val rotationDeg: Int, val timingError: Double)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private var recorder: ScanRecorder? = null // под lock

    @Volatile private var frameW = 0
    @Volatile private var frameH = 0
    @Volatile private var rotation = 0
    private var buf = ByteArray(0)

    private var camera: Camera? = null
    private var provider: ProcessCameraProvider? = null

    /** Подключает камеру к [owner] и показывает превью в [view]. */
    fun bind(owner: LifecycleOwner, view: PreviewView, onReady: () -> Unit, onError: (String) -> Unit) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val rot = view.display?.rotation ?: Surface.ROTATION_0
                val fps = pickFpsRange(p)

                val previewB = Preview.Builder().setTargetRotation(rot)
                val analysisB = ImageAnalysis.Builder()
                    .setTargetRotation(rot)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                            )
                            .build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                if (fps != null) {
                    // 30 к/с: в темноте автоэкспозиция иначе уходит на 10–15 к/с, и в слот скана попадает 1–2 кадра
                    Camera2Interop.Extender(previewB).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
                    Camera2Interop.Extender(analysisB).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
                }

                val preview = previewB.build()
                preview.setSurfaceProvider(view.surfaceProvider)
                val analysis = analysisB.build()
                analysis.setAnalyzer(executor) { image -> analyze(image) }

                p.unbindAll()
                camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                onReady()
            } catch (e: Exception) {
                onError("Не удалось открыть камеру: ${e.message ?: e.javaClass.simpleName}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun release() {
        synchronized(lock) { recorder = null }
        try {
            provider?.unbindAll()
        } catch (e: Exception) {
            // уже закрыта
        }
        camera = null
        executor.shutdown()
    }

    private fun pickFpsRange(p: ProcessCameraProvider): Range<Int>? {
        return try {
            val info = CameraSelector.DEFAULT_BACK_CAMERA.filter(p.availableCameraInfos).firstOrNull() ?: return null
            val ranges = Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ranges?.filter { it.upper == 30 }?.maxByOrNull { it.lower }
        } catch (e: Exception) {
            null
        }
    }

    private fun analyze(image: ImageProxy) {
        try {
            val w = image.width
            val h = image.height
            frameW = w
            frameH = h
            rotation = image.imageInfo.rotationDegrees
            val rec = synchronized(lock) { recorder } ?: return
            if (rec.width != w || rec.height != h) return

            if (buf.size != w * h) buf = ByteArray(w * h)
            val plane = image.planes[0]
            val src = plane.buffer
            val stride = plane.rowStride
            if (stride == w) {
                src.rewind()
                src.get(buf, 0, w * h)
            } else {
                for (y in 0 until h) {
                    src.position(y * stride)
                    src.get(buf, y * w, w)
                }
            }
            synchronized(lock) { recorder?.offer(image.imageInfo.timestamp, buf) }
        } finally {
            image.close()
        }
    }

    /**
     * Снимает скан. Лента проигрывает последовательность сама, по команде, отправленной один раз.
     * [onStage] вызывается с текстом текущего этапа.
     */
    suspend fun capture(n: Int, slotMs: Int, bri: Int, client: TwinkClient, onStage: (String) -> Unit): Captured {
        val cam = camera ?: throw IOException("Камера не готова")
        onStage("Настраиваю экспозицию…")
        try {
            // кадры пока не пишем: ждём первый, чтобы знать размер
            val t0 = SystemClock.elapsedRealtime()
            while (frameW == 0 && SystemClock.elapsedRealtime() - t0 < 3000) delay(50)
            if (frameW == 0) throw IOException("Камера не присылает кадры")

            setCompensation(cam, -2f)
            delay(900)               // автоэкспозиция успевает прийти к нужной яркости
            setLock(cam, true)
            delay(300)

            val bits = GtProtocol.scanBits(n)
            val slots = GtProtocol.scanSlots(bits)
            val rec = ScanRecorder(frameW, frameH, slots, slotMs, maxFrames = 180)
            synchronized(lock) { recorder = rec }
            delay(400)               // запас кадров до старта

            onStage("Скан: лента мигает, не двигайте телефон")
            withContext(Dispatchers.IO) { client.startScan(slotMs, bits, bri) }
            delay(slots * slotMs + 1000L)   // вся последовательность + запас на задержку Wi-Fi
            synchronized(lock) { recorder = null }

            onStage("Расшифровываю…")
            // для разбора: в debug-сборке кадры последнего скана (сохраняются и тогда, когда скан не найден)
            if (BuildConfig.DEBUG) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val file = File(context.getExternalFilesDir(null), "last-scan.bin.gz")
                        GZIPOutputStream(file.outputStream()).use { rec.dump(it) }
                    }.onFailure { Log.w("TwinkScan", "кадры не сохранены", it) }
                }
            }
            val solved = withContext(Dispatchers.Default) { rec.solve(n) } ?: throw ScanNotFoundException()
            // для проверки: adb logcat -s TwinkScan
            Log.i("TwinkScan", "номеров ${solved.score} из $n, дрожь ${solved.shakePx.roundToInt()} px, компенсация ${solved.stabilized}")
            val kept = withContext(Dispatchers.Default) { ScanResolver.resolve(ScanDecoder.decode(solved.frames, n), n).found }
            Log.i("TwinkScan", "после отсева $kept из $n")
            return Captured(solved.frames, rotation, solved.timingError)
        } finally {
            synchronized(lock) { recorder = null }
            try {
                setLock(cam, false)
                setCompensation(cam, 0f)
            } catch (e: Exception) {
                // камера уже закрыта
            }
        }
    }

    private fun setLock(cam: Camera, on: Boolean) {
        val c2 = Camera2CameraControl.from(cam.cameraControl)
        if (on) {
            c2.setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                    .build(),
            )
        } else {
            c2.clearCaptureRequestOptions()
        }
    }

    /** Компенсация экспозиции в EV: чуть темнее, чтобы вспышки белых светодиодов не расплывались. */
    private fun setCompensation(cam: Camera, ev: Float) {
        val st = cam.cameraInfo.exposureState
        if (!st.isExposureCompensationSupported) return
        val step = st.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val range = st.exposureCompensationRange
        cam.cameraControl.setExposureCompensationIndex((ev / step).roundToInt().coerceIn(range.lower, range.upper))
    }
}

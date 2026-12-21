package app.twinkmapper.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.twinkmapper.MainViewModel
import app.twinkmapper.camera.ScanCapture
import app.twinkmapper.core.TwinkClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Экран камеры: превью, подсказка и кнопка «Сканировать». По окончании результат уходит в [MainViewModel.finishScan]. */
@Composable
fun ScanScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val owner = context as? LifecycleOwner
    val scope = rememberCoroutineScope()
    val capture = remember { ScanCapture(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { capture.release() } }

    // экран не должен гаснуть, пока идёт скан
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }

    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    val pv = previewView
    LaunchedEffect(granted, pv) {
        if (granted && pv != null && owner != null) {
            capture.bind(owner, pv, onReady = { ready = true }, onError = { error = it })
        }
    }

    BackHandler(enabled = !busy) { vm.closeScanScreen() }

    Surface(Modifier.fillMaxSize(), color = Color.Black) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
                if (granted) {
                    AndroidView(
                        factory = { ctx -> PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }.also { previewView = it } },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        "Нужен доступ к камере: разрешите его в настройках приложения",
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    )
                }
                if (busy) {
                    Column(
                        Modifier.align(Alignment.Center).background(Color(0xAA000000)).padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(stage, color = Color.White, textAlign = TextAlign.Center)
                    }
                }
            }

            Surface(tonalElevation = 3.dp) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (vm.treeOpen) {
                        Text("Ракурс №${vm.treeViews.size + 1}: ёлка целиком в кадре.", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "Поставьте телефон на подставку: вся лента в кадре, свет в комнате приглушён. " +
                            "Во время скана (около 3 секунд) лента мигает, не двигайте телефон.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    Button(
                        enabled = ready && !busy,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            error = null
                            scope.launch {
                                busy = true
                                try {
                                    val s = vm.settings
                                    val strip = vm.active ?: error("Лента не выбрана")
                                    val cap = capture.capture(strip.ledCount, s.scanSlotMs, s.scanBri, TwinkClient(strip.host, strip.port)) { stage = it }
                                    vm.finishScan(cap.frames, cap.rotationDeg)
                                    vm.closeScanScreen()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = e.message ?: e.javaClass.simpleName
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) { Text(if (error != null) "Повторить" else "Сканировать") }
                    OutlinedButton(onClick = vm::closeScanScreen, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Назад") }
                }
            }
        }
    }
}

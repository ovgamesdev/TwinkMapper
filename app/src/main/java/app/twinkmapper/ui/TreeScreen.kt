package app.twinkmapper.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.twinkmapper.MainViewModel
import app.twinkmapper.core.Anchor
import app.twinkmapper.core.Tree3D
import app.twinkmapper.core.TreeMerge
import app.twinkmapper.core.TreeProjection
import kotlin.math.cos
import kotlin.math.roundToInt

/** Мастер «Ёлка»: сканы с нескольких сторон, сшивка и выбор плоской карты. */
@Composable
fun TreeScreen(vm: MainViewModel) {
    BackHandler { vm.treeOpen = false }
    val result = vm.treeResult
    val context = LocalContext.current
    val busy = vm.processing || vm.scanChecking
    var confirmReplace by remember { mutableStateOf(false) }
    if (confirmReplace) {
        ConfirmDialog(
            text = "Заменить сохранённую 3D-модель? Ручные правки в ней пропадут.",
            onYes = { confirmReplace = false; vm.saveTree3d() },
            onDismiss = { confirmReplace = false },
        )
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Ёлка: скан с нескольких сторон", style = MaterialTheme.typography.titleLarge)
            Text(
                "Снимите 6–8 ракурсов: после каждого переставьте телефон дальше по кругу в одну сторону, " +
                    "примерно на той же высоте и расстоянии (лучше 2–3 м). Ёлку не двигайте.",
                style = MaterialTheme.typography.bodyMedium,
            )
            vm.treeViews.forEachIndexed { i, view ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ракурс ${i + 1}: найдено ${view.anchors.size} из ${vm.ledCount}", Modifier.weight(1f))
                    TextButton(onClick = { vm.retake = i; vm.startScanFlow() }, enabled = !busy) { Text("Переснять") }
                    TextButton(onClick = { vm.removeTreeView(i) }, enabled = !busy) { Text("Удалить") }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(onClick = { vm.retake = null; vm.startScanFlow() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Снять ракурс ${vm.treeViews.size + 1}")
            }
            var confirmDelete by remember { mutableStateOf(false) }
            if (confirmDelete) {
                ConfirmDialog(
                    text = "Удалить все ракурсы? Сохранённая 3D-модель останется.",
                    onYes = { confirmDelete = false; vm.deleteAllViews() },
                    onDismiss = { confirmDelete = false },
                )
            }
            if (vm.treeViews.isNotEmpty()) {
                TextButton(onClick = { confirmDelete = true }, enabled = !busy) { Text("Удалить все ракурсы") }
                OutlinedButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, vm.treeDump())
                        context.startActivity(Intent.createChooser(send, "Данные ракурсов"))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Поделиться данными ракурсов") }
            }
            if (result == null) {
                Button(onClick = vm::buildTree, enabled = vm.treeViews.size >= 3 && !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (vm.treeViews.size < 3) "Нужно минимум 3 ракурса" else "Собрать карту")
                }
            } else {
                val r = result.report
                Text(
                    "Найдено ${r.seen} из ${r.ledCount}, в двух ракурсах и больше: ${r.seenTwice}. " +
                        "Достроено: ${r.filled}, сомнительных: ${r.doubtful}.",
                )
                Text(
                    "Камеры: " + r.viewAnglesDeg.joinToString { "${it.roundToInt()}°" } +
                        ". Если углы не похожи на ваш обход, переснимите ракурсы.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = vm.treeMode == TreeProjection.PROJECT,
                        onClick = { vm.treeMode = TreeProjection.PROJECT },
                        label = { Text("Вид сбоку") },
                    )
                    FilterChip(
                        selected = vm.treeMode == TreeProjection.UNWRAP,
                        onClick = { vm.treeMode = TreeProjection.UNWRAP },
                        label = { Text("Развёртка") },
                    )
                    FilterChip(selected = vm.treeMirror, onClick = { vm.treeMirror = !vm.treeMirror }, label = { Text("Отразить") })
                }
                Text(
                    (if (vm.treeMode == TreeProjection.PROJECT) "Передняя сторона: " else "Шов развёртки: ") + "${vm.treeTurn.roundToInt()}°",
                )
                Slider(value = vm.treeTurn, onValueChange = { vm.treeTurn = it }, valueRange = 0f..360f)

                val map = remember(result, vm.treeMode, vm.treeTurn, vm.treeMirror) {
                    TreeMerge.layout(result, vm.treeMode, vm.treeTurn.toDouble(), vm.treeMirror)
                }
                Canvas(
                    Modifier.align(Alignment.CenterHorizontally).height(320.dp)
                        .aspectRatio(map.width.toFloat() / map.height, matchHeightConstraintsFirst = true)
                        .background(Color(0xFF101418)),
                ) {
                    map.anchors.forEach {
                        // цвет идёт по номеру светодиода: спираль ленты должна читаться снизу вверх или сверху вниз
                        val color = if (it.kind == Anchor.DOUBTFUL) Color.White else Color.hsv(it.led * 300f / map.anchors.size, 1f, 1f)
                        // на виде сбоку задняя сторона бледная и мельче, чтобы не путать её с передней
                        val back = vm.treeMode == TreeProjection.PROJECT &&
                            cos(result.theta[it.led] - Math.toRadians(vm.treeTurn.toDouble())) < 0
                        drawCircle(
                            color.copy(alpha = if (back) 0.2f else 1f),
                            radius = (if (back) 1.5.dp else 2.5.dp).toPx(),
                            center = Offset(it.x * size.width, it.y * size.height),
                        )
                    }
                }
                Text("3D: поворачивайте пальцем", style = MaterialTheme.typography.titleMedium)
                val model = remember(result, vm.treeTurn, vm.treeMirror) {
                    Tree3D.from(result, vm.treeTurn.toDouble(), vm.treeMirror)
                }
                Tree3DView(model)
                Text("Пустые кружки - достроенные (${model.points.count { it.filled }}), белые - сомнительные. Красные отрезки длиннее шага ленты: ${model.longLinks().size}.")
                OutlinedButton(onClick = { if (vm.tree3d == null) vm.saveTree3d() else confirmReplace = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Сохранить 3D-модель")
                }
                Button(onClick = { vm.sendTree3d(model) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Отправить 3D на ленту")
                }
                Button(onClick = vm::saveTree, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Сохранить как карту (заменит текущую)")
                }
            }
            val saved = vm.tree3d
            if (result == null && saved != null) {
                Text("Сохранённая 3D-модель", style = MaterialTheme.typography.titleMedium)
                Tree3DView(saved)
                Button(onClick = { vm.sendTree3d(saved) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Отправить 3D на ленту")
                }
            }
            TextButton(onClick = { vm.treeOpen = false }) { Text("Назад (ракурсы сохранятся)") }
        }
    }
}

package app.twinkmapper.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.twinkmapper.MainViewModel

private val HELP = listOf(
    "1. Wi-Fi для новой ленты" to "Нужно, если лента ещё не знает вашу сеть или не смогла к ней подключиться: тогда она создаёт свою точку.\nВ настройках телефона подключитесь к сети GyverTwink, пароль 12345678. Сообщение «нет интернета» - это нормально, оставайтесь в сети.\nВкладка «Лента» → «Настроить Wi-Fi ленты» → выберите свою сеть 2,4 ГГц → введите пароль → «Подключить».\nВерните телефон в домашнюю сеть и нажмите «Найти ленты».\nСнова появилась точка GyverTwink - проверьте пароль и повторите.",
    "2. Подключите ленту" to "Телефон и лента должны быть в одной сети Wi-Fi.\nВкладка «Лента» → «Найти ленты». Не нашлась - введите IP в «Добавить по IP».\nПроверьте число светодиодов («Применить») и включите «Питание».",
    "3. Карта на плоскости (окно, стена)" to "Вкладка «Карта» → «+» → «Скан камерой».\nВыключите свет, поставьте телефон неподвижно, чтобы вся лента была в кадре, и следуйте подсказкам камеры.\nЛишние и пропавшие точки поправьте: «Редактировать» → «Готово».\nНажмите «Отправить на ленту».",
    "4. Ёлка (3D)" to "«+» → «Ёлка». Снимите 6–8 ракурсов: после каждого переходите дальше по кругу в одну и ту же сторону. Ёлку не двигайте.\nНеудачный ракурс - «Переснять».\n«Собрать карту» → «Сохранить 3D-модель» → «Отправить 3D на ленту».",
    "5. Проверка и правка 3D" to "Крутите модель пальцем, двумя пальцами приближайте.\nПустые кружки достроены, белые сомнительны, красные отрезки - явная ошибка.\n«Редактировать»: коснитесь точки и тяните её или нажмите «Между соседями».\n«Подсветка» зажигает выбранный светодиод на ёлке.\nПоверните вид как из комнаты и нажмите «Это перёд».\nПосле правок нажмите «Готово» и снова отправьте 3D.",
    "6. Эффекты" to "Вкладка «Эффекты»: выберите эффект, настройте масштаб и скорость.\n«Создать эффект» → тип «Линия»: кольца, разрез, снег, вокруг оси.",
    "Если что-то не так" to "Найдено мало точек: прибавьте яркость скана (шестерёнка на карте), затемните комнату.\nСоседние светодиоды сливаются: убавьте яркость скана.\nЛента не отвечает: проверьте Wi-Fi и IP, нажмите «Обновить».\nНет кнопки «Настроить Wi-Fi ленты»: проверьте, что телефон в сети GyverTwink, и отключите VPN.",
)

@Composable
fun HelpDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Инструкция · версия $version") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HELP.forEach { (title, body) ->
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(body, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Понятно") } },
    )
}

/** Первый скан: пользователь подбирает яркость под свою ленту и комнату. */
@Composable
fun ScanSetupDialog(vm: MainViewModel) {
    var bri by remember { mutableIntStateOf(vm.settings.scanBri) }
    AlertDialog(
        onDismissRequest = { vm.scanSetupOpen = false },
        title = { Text("Яркость при скане") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Светодиоды должны быть хорошо видны камере, но не засвечивать соседние. В тёмной комнате часто хватает 2–10.")
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (listOf(1, 2, 5, 10, 20, 40, 80, 150) + vm.settings.scanBri).distinct().sorted().forEach {
                        FilterChip(selected = bri == it, onClick = { bri = it }, label = { Text("$it") })
                    }
                }
                Text("Изменить потом: вкладка «Карта», шестерёнка.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { vm.confirmScanSetup(bri) }) { Text("Начать скан") } },
        dismissButton = { TextButton(onClick = { vm.scanSetupOpen = false }) { Text("Отмена") } },
    )
}

package app.twinkmapper.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.clickable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import app.twinkmapper.MainViewModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

private const val TAB_CONFIG = 0
private const val TAB_EFFECTS = 1
private const val TAB_MAP = 2

/**
 * Три вкладки, как в оригинальном приложении: настройки ленты, эффекты и калибровка (карта светодиодов).
 * Экран карты (с камерой скана) остаётся прежним и показывается на третьей вкладке.
 * При запуске открывается вкладка «Лента».
 */
@Composable
fun RootScreen(vm: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(TAB_CONFIG) }
    val snackbar = remember { SnackbarHostState() }

    // Один хост сообщений на все вкладки. Сообщение забирается из vm сразу, как только его начали показывать,
    // а эффект не зависит от вкладки: при переключении вкладок сообщение не мигает, не перезапускает
    // таймер и не всплывает повторно. Новое сообщение заменяет текущее.
    LaunchedEffect(Unit) {
        snapshotFlow { vm.message }.filterNotNull().collectLatest { msg ->
            vm.messageShown()
            snackbar.showSnackbar(msg, withDismissAction = true, duration = SnackbarDuration.Long)
        }
    }

    val select: (Int) -> Unit = { new ->
        if (tab == TAB_EFFECTS && new != TAB_EFFECTS) vm.device.leaveEffects()
        tab = new
    }

    // инструкция открывается сама при первом запуске
    if (vm.helpOpen || !vm.settings.helpSeen) HelpDialog(vm::closeHelp)
    if (vm.scanSetupOpen) ScanSetupDialog(vm)
    UpdateDialogs()

    Scaffold(
        bottomBar = {
            if (!vm.scanScreenOpen && !(tab == TAB_MAP && vm.treeOpen) && !(tab == TAB_MAP && vm.editorFullscreen && vm.active != null)) {
                NavigationBar {
                    tabItem(tab == TAB_CONFIG, { select(TAB_CONFIG) }, Icons.Default.Build, "Лента")
                    tabItem(tab == TAB_EFFECTS, { select(TAB_EFFECTS) }, Icons.Default.Star, "Эффекты")
                    tabItem(tab == TAB_MAP, { select(TAB_MAP) }, Icons.Default.LocationOn, "Карта")
                }
            }
        },
        // скрыть можно крестиком или касанием самого сообщения
        snackbarHost = { SnackbarHost(snackbar, Modifier.clickable { snackbar.currentSnackbarData?.dismiss() }) },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding)) {
            when (tab) {
                TAB_CONFIG -> ConfigScreen(vm)
                TAB_EFFECTS -> EffectsScreen(vm)
                else -> MainScreen(vm)
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.tabItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
) {
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = label) },
        label = { Text(label) },
    )
}

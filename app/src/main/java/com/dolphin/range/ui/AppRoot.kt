package com.dolphin.range.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dolphin.range.core.AppCore
import com.dolphin.range.ui.theme.DolphinPalette

private data class TabItem(val label: String, val icon: ImageVector)

/** material-icons-core 里没有充电图标，这里画一个简单的闪电，避免引入几 MB 的扩展图标库。 */
private val ChargeIcon: ImageVector = ImageVector.Builder(
    name = "Charge",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f
).apply {
    path(fill = SolidColor(Color.White)) {
        moveTo(13f, 2f)
        lineTo(4f, 14f)
        lineTo(11f, 14f)
        lineTo(10f, 22f)
        lineTo(20f, 9f)
        lineTo(13f, 9f)
        close()
    }
}.build()

private val tabs = listOf(
    TabItem("续航", Icons.Filled.Home),
    TabItem("充电", ChargeIcon),
    TabItem("行程", Icons.Filled.List),
    TabItem("设置", Icons.Filled.Settings)
)

@Composable
fun AppRoot(core: AppCore) {
    val state by core.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(core) {
        core.events.collect { message -> snackbar.showSnackbar(message) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(DolphinPalette.Bg, DolphinPalette.Bg2, DolphinPalette.Bg)
                )
            )
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 600.dp
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(
                        containerColor = DolphinPalette.Surface1,
                        header = {
                            Text(
                                text = "海豚",
                                color = DolphinPalette.Teal,
                                fontSize = 14.5.sp,
                                modifier = Modifier.padding(top = 18.dp, bottom = 10.dp)
                            )
                        }
                    ) {
                        tabs.forEachIndexed { index, item ->
                            NavigationRailItem(
                                selected = tab == index,
                                onClick = { tab = index },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label, fontSize = 12.5.sp) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = DolphinPalette.Teal,
                                    selectedTextColor = DolphinPalette.Teal,
                                    indicatorColor = DolphinPalette.Teal.copy(alpha = 0.12f),
                                    unselectedIconColor = DolphinPalette.Muted,
                                    unselectedTextColor = DolphinPalette.Muted
                                )
                            )
                        }
                    }
                    Scaffold(
                        modifier = Modifier.weight(1f),
                        containerColor = Color.Transparent,
                        snackbarHost = { SnackbarHost(snackbar) }
                    ) { padding ->
                        Box(
                            Modifier
                                .fillMaxSize()
                                .padding(padding)
                        ) {
                            TabContent(tab, state, core) { tab = tabs.lastIndex }
                        }
                    }
                }
            } else {
                Scaffold(
                    containerColor = Color.Transparent,
                    snackbarHost = { SnackbarHost(snackbar) },
                    bottomBar = {
                        NavigationBar(
                            containerColor = DolphinPalette.Surface1,
                            tonalElevation = 0.dp
                        ) {
                            tabs.forEachIndexed { index, item ->
                                NavigationBarItem(
                                    selected = tab == index,
                                    onClick = { tab = index },
                                    icon = { Icon(item.icon, contentDescription = item.label) },
                                    label = { Text(item.label, fontSize = 12.5.sp) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = DolphinPalette.Teal,
                                        selectedTextColor = DolphinPalette.Teal,
                                        indicatorColor = DolphinPalette.Teal.copy(alpha = 0.12f),
                                        unselectedIconColor = DolphinPalette.Muted,
                                        unselectedTextColor = DolphinPalette.Muted
                                    )
                                )
                            }
                        }
                    }
                ) { padding ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(padding)
                    ) {
                        TabContent(tab, state, core) { tab = tabs.lastIndex }
                    }
                }
            }
        }
    }
}

@Composable
private fun TabContent(
    tab: Int,
    state: com.dolphin.range.core.UiState,
    core: AppCore,
    onOpenSettings: () -> Unit
) {
    when (tab) {
        0 -> HomeScreen(state, core, onOpenSettings)
        1 -> ChargingScreen(state, core)
        2 -> TripsScreen(state, core)
        else -> SettingsScreen(state, core)
    }
}

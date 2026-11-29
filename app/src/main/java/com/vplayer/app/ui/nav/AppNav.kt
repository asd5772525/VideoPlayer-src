package com.vplayer.app.ui.nav

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vplayer.app.ui.category.CategoryScreen
import com.vplayer.app.ui.downloads.DownloadsScreen
import com.vplayer.app.ui.home.HomeScreen
import com.vplayer.app.ui.me.FavoritesScreen
import com.vplayer.app.ui.me.HistoryScreen
import com.vplayer.app.ui.me.MeScreen
import com.vplayer.app.ui.player.PlayerActivity
import com.vplayer.app.ui.search.SearchScreen
import com.vplayer.app.ui.settings.SettingsScreen
import com.vplayer.app.ui.theme.Accent

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("home", "首页", Icons.Default.Home),
    Tab("category", "分类", Icons.Default.Category),
    Tab("downloads", "下载", Icons.Default.Download),
    Tab("me", "我的", Icons.Default.Person),
)


@Composable
fun AppNav() {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showBar = TABS.any { it.route == route }
    val ctx = LocalContext.current
    val c = com.vplayer.app.ui.components.container()
    // v1.4：没有详情页了，点封面直接进播放页开始播放
    val play: (com.vplayer.app.data.model.Source, com.vplayer.app.data.model.Vod) -> Unit = { s, v -> c.launcher.open(ctx, s, v) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBar) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                TABS.forEach { t ->
                    NavigationBarItem(
                        selected = route == t.route,
                        onClick = {
                            nav.navigate(t.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(t.icon, t.label) },
                        label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Accent, selectedTextColor = Accent, indicatorColor = Color.Transparent,
                        ),
                    )
                }
            }
        },
    ) { pad ->
        NavHost(nav, startDestination = "home", modifier = Modifier.padding(bottom = pad.calculateBottomPadding())) {
            composable("home") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    HomeScreen(
                        onOpen = play,
                        onSearch = { nav.navigate("search") },
                        onPlayHistory = { h -> PlayerActivity.start(ctx, h.sourceId, h.vodId, h.lineIndex, h.epIndex, title = h.name, pic = h.pic) },
                        onAllHistory = { nav.navigate("history") },
                        onOpenSettings = { nav.navigate("settings") },
                        onAddSource = { nav.navigate("settings?section=1&add=true") },
                        onTestSources = { nav.navigate("settings?section=1&test=true") },
                        onSpeedTest = { nav.navigate("speedtest") },
                    )
                }
            }
            composable("category") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) { CategoryScreen(onOpen = play) }
            }
            composable("downloads") { Box(Modifier.fillMaxSize().statusBarsPadding()) { DownloadsScreen() } }
            composable("me") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    MeScreen(
                        onHistory = { nav.navigate("history") },
                        onFavorites = { nav.navigate("favorites") },
                        onSettings = { nav.navigate("settings") },
                    )
                }
            }
            composable("search") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    SearchScreen(onBack = { nav.popBackStack() }, onOpen = play)
                }
            }
            composable("history") { HistoryScreen(onBack = { nav.popBackStack() }) }
            composable("speedtest") { com.vplayer.app.ui.speed.SpeedTestScreen(onBack = { nav.popBackStack() }) }
            composable("favorites") {
                FavoritesScreen(onBack = { nav.popBackStack() }, onOpen = { f -> c.launcher.open(ctx, f.sourceId, f.vodId, f.name, f.pic) })
            }
            composable(
                "settings?section={section}&add={add}&test={test}",
                arguments = listOf(
                    navArgument("section") { type = NavType.IntType; defaultValue = 0 },
                    navArgument("add") { type = NavType.BoolType; defaultValue = false },
                    navArgument("test") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { e ->
                SettingsScreen(
                    onBack = { nav.popBackStack() },
                    initialSection = e.arguments?.getInt("section") ?: 0,
                    openAdd = e.arguments?.getBoolean("add") ?: false,
                    runTest = e.arguments?.getBoolean("test") ?: false,
                    onSpeedTest = { nav.navigate("speedtest") },
                )
            }
        }
    }
}

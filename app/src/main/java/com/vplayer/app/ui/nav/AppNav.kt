package com.vplayer.app.ui.nav

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.vplayer.app.ui.category.CategoryScreen
import com.vplayer.app.ui.components.hairlineTop
import com.vplayer.app.ui.downloads.DownloadsScreen
import com.vplayer.app.ui.home.HomeScreen
import com.vplayer.app.ui.me.AboutScreen
import com.vplayer.app.ui.me.FavoritesScreen
import com.vplayer.app.ui.me.HistoryScreen
import com.vplayer.app.ui.me.MeScreen
import com.vplayer.app.ui.player.PlayerActivity
import com.vplayer.app.ui.search.SearchScreen
import com.vplayer.app.ui.settings.SettingsScreen

private data class Tab(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

/** v1.5 底部导航：首页 / 书斋（v1.7）/ 搜索 / 下载 / 我的（线框 / 实心两种状态） */
private val TABS = listOf(
    Tab("home", "首页", Icons.Outlined.Home, Icons.Filled.Home),
    Tab("shelf", "书斋", Icons.Outlined.AutoStories, Icons.Filled.AutoStories),
    Tab("search", "搜索", Icons.Outlined.Search, Icons.Filled.Search),
    Tab("downloads", "下载", Icons.Outlined.Download, Icons.Filled.Download),
    Tab("me", "我的", Icons.Outlined.Person, Icons.Filled.Person),
)

/** 底部导航栏（截图测试也用它） */
@Composable
fun AppBottomBar(route: String?, onTab: (String) -> Unit) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = androidx.compose.ui.unit.Dp(0f),
        modifier = Modifier.hairlineTop(MaterialTheme.colorScheme.outline),
    ) {
        TABS.forEach { t ->
            val on = route == t.route
            NavigationBarItem(
                selected = on,
                onClick = { onTab(t.route) },
                icon = { Icon(if (on) t.selectedIcon else t.icon, t.label) },
                // v1.6 五个页签：标签单行、不换行（360dp 宽也放得下两个字）
                label = { Text(t.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) },
                alwaysShowLabel = true,
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onSurface,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    indicatorColor = Color.Transparent,
                ),
            )
        }
    }
}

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
    val goTab: (String) -> Unit = { r ->
        nav.navigate(r) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBar) AppBottomBar(route, goTab)
        },
    ) { pad ->
        NavHost(
            nav, startDestination = "home", modifier = Modifier.padding(bottom = pad.calculateBottomPadding()),
            // v1.5 轻量转场：淡入 + 轻微缩放
            enterTransition = { fadeIn(tween(220)) + scaleIn(tween(220), initialScale = 0.985f) },
            exitTransition = { fadeOut(tween(150)) },
            popEnterTransition = { fadeIn(tween(200)) },
            popExitTransition = { fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.985f) },
        ) {
            composable("home") {
                HomeScreen(
                    onOpen = play,
                    onSearch = { goTab("search") },
                    onPlayHistory = { h -> PlayerActivity.start(ctx, h.sourceId, h.vodId, h.lineIndex, h.epIndex, title = h.name, pic = h.pic) },
                    onAllHistory = { nav.navigate("history") },
                    onOpenSettings = { nav.navigate("settings?section=1") },
                    onAddSource = { nav.navigate("settings?section=1&add=true") },
                    onTestSources = { nav.navigate("settings?section=1&test=true") },
                    onSpeedTest = { nav.navigate("speedtest") },
                    onOpenCategory = { i -> nav.navigate("category?cat=$i") },
                )
            }
            composable(
                "category?cat={cat}",
                arguments = listOf(navArgument("cat") { type = NavType.IntType; defaultValue = -1 }),
            ) { e ->
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    CategoryScreen(onOpen = play, initialCat = e.arguments?.getInt("cat") ?: -1, onBack = { nav.popBackStack() })
                }
            }
            composable("search") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) { SearchScreen(onBack = null, onOpen = play) }
            }
            // ---- v1.7 书斋：书架 / 发现 / 任务 ----
            composable("shelf") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    com.vplayer.app.ui.shuzhai.ShuzhaiScreen(
                        onOpen = { id -> com.vplayer.app.ui.shuzhai.SzReaderActivity.start(ctx, id) },
                        onSettings = { nav.navigate("shuzhai/settings") },
                    )
                }
            }
            composable("shuzhai/settings") { com.vplayer.app.ui.shuzhai.SzSettingsScreen(onBack = { nav.popBackStack() }) }
            composable("downloads") { Box(Modifier.fillMaxSize().statusBarsPadding()) { DownloadsScreen() } }
            composable("me") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    MeScreen(
                        onHistory = { nav.navigate("history") },
                        onFavorites = { nav.navigate("favorites") },
                        onSettings = { nav.navigate("settings") },
                        onSpeedTest = { nav.navigate("speedtest") },
                        onAbout = { nav.navigate("about") },
                        onShuzhaiSettings = { nav.navigate("shuzhai/settings") },
                        onErrorLog = { nav.navigate("errorlog") },
                    )
                }
            }
            composable("errorlog") { com.vplayer.app.ui.me.ErrorLogScreen(onBack = { nav.popBackStack() }) }
            composable("history") { HistoryScreen(onBack = { nav.popBackStack() }) }
            composable("speedtest") { com.vplayer.app.ui.speed.SpeedTestScreen(onBack = { nav.popBackStack() }) }
            composable("about") { AboutScreen(onBack = { nav.popBackStack() }) }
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

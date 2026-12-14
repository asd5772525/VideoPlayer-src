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
import com.vplayer.app.ui.book.BookNav
import com.vplayer.app.ui.book.toMerged

private data class Tab(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

/** v1.5 底部导航：首页 / 书架（v1.6）/ 搜索 / 下载 / 我的（线框 / 实心两种状态） */
private val TABS = listOf(
    Tab("home", "首页", Icons.Outlined.Home, Icons.Filled.Home),
    Tab("shelf", "书架", Icons.Outlined.AutoStories, Icons.Filled.AutoStories),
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
                // v1.6 视频 / 小说 / 漫画 / 书架
                var seg by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(BookNav.searchSeg) }
                val segBar: @Composable () -> Unit = { SearchSegments(seg) { seg = it; BookNav.searchSeg = it } }
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    if (seg == 0) SearchScreen(onBack = null, onOpen = play, headerExtra = segBar)
                    else androidx.compose.runtime.key(seg) {
                        com.vplayer.app.ui.book.BookSearchPane(
                            kind = seg - 1,
                            header = { com.vplayer.app.ui.components.ScreenHeader("搜索"); segBar() },
                            onDetail = { m -> BookNav.detail = m; nav.navigate("book/detail") },
                            onSources = { nav.navigate("book/sources") },
                        )
                    }
                }
            }
            // ---- v1.6 书架 / 书源 ----
            composable("shelf") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    com.vplayer.app.ui.book.ShelfScreen(
                        onOpen = { b -> com.vplayer.app.ui.book.ReaderActivity.start(ctx, b.id) },
                        onExplore = { nav.navigate("book/explore") },
                        onSources = { nav.navigate("book/sources") },
                        onSearch = { BookNav.searchSeg = 1; goTab("search") },
                        onDetail = { b -> BookNav.detail = b.toMerged(); nav.navigate("book/detail") },
                        onRss = { nav.navigate("rss") },
                    )
                }
            }
            // ---- v1.6.1 订阅源（RSS） ----
            composable("rss") { com.vplayer.app.ui.book.RssSourcesScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate("rss/articles") }, onDebug = { nav.navigate("rss/debug") }) }
            composable("rss/articles") { com.vplayer.app.ui.book.RssArticlesScreen(onBack = { nav.popBackStack() }, onArticle = { nav.navigate("rss/article") }) }
            composable("rss/article") { com.vplayer.app.ui.book.RssArticleScreen(onBack = { nav.popBackStack() }) }
            composable("rss/debug") { com.vplayer.app.ui.book.RssDebugScreen(onBack = { nav.popBackStack() }) }
            composable("book/detail") { com.vplayer.app.ui.book.BookDetailScreen(onBack = { nav.popBackStack() }) }
            composable("book/explore") {
                com.vplayer.app.ui.book.ExploreScreen(onBack = { nav.popBackStack() }, onDetail = { m -> BookNav.detail = m; nav.navigate("book/detail") },
                    onSources = { nav.navigate("book/sources") })
            }
            composable("book/sources") {
                com.vplayer.app.ui.book.SourcesScreen(
                    onBack = { nav.popBackStack() },
                    onEdit = { nav.navigate("book/edit") },
                    onDebug = { nav.navigate("book/debug") },
                    onCheck = { urls -> BookNav.checkUrls = urls; nav.navigate("book/check") },
                    onExplore = { u -> BookNav.exploreSource = u; nav.navigate("book/explore") },
                )
            }
            composable("book/edit") { com.vplayer.app.ui.book.SourceEditScreen(onBack = { nav.popBackStack() }, onDebug = { nav.navigate("book/debug") }) }
            composable("book/debug") { com.vplayer.app.ui.book.SourceDebugScreen(onBack = { nav.popBackStack() }) }
            composable("book/check") {
                com.vplayer.app.ui.book.SourceCheckScreen(onBack = { nav.popBackStack() }, scopeUrls = androidx.compose.runtime.remember { BookNav.checkUrls },
                    onDebug = { nav.navigate("book/debug") })
            }
            composable("book/settings") { com.vplayer.app.ui.book.BookSettingsScreen(onBack = { nav.popBackStack() }) }
            composable("downloads") { Box(Modifier.fillMaxSize().statusBarsPadding()) { DownloadsScreen() } }
            composable("me") {
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    MeScreen(
                        onHistory = { nav.navigate("history") },
                        onFavorites = { nav.navigate("favorites") },
                        onSettings = { nav.navigate("settings") },
                        onSpeedTest = { nav.navigate("speedtest") },
                        onAbout = { nav.navigate("about") },
                        onBookSources = { nav.navigate("book/sources") },
                        onBookSettings = { nav.navigate("book/settings") },
                        onErrorLog = { nav.navigate("errorlog") },
                        onRss = { nav.navigate("rss") },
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

/** v1.6 搜索页顶部的 视频 / 小说 / 漫画 / 书架 分段 */
@Composable
fun SearchSegments(seg: Int, onSeg: (Int) -> Unit) {
    com.vplayer.app.ui.components.Segmented(listOf(0, 1, 2, 3), seg, { listOf("视频", "小说", "漫画", "书架")[it] }, onSeg,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp))
}

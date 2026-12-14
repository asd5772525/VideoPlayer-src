package com.vplayer.app.ui.me

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import com.vplayer.app.BuildConfig
import com.vplayer.app.update.UpdateUi
import com.vplayer.app.data.db.FavoriteEntity
import com.vplayer.app.ui.components.Badge
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.Poster
import com.vplayer.app.ui.components.PosterMenuHost
import com.vplayer.app.ui.components.PosterTarget
import com.vplayer.app.ui.components.rememberPosterMenu
import com.vplayer.app.ui.components.SwitchRow
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.components.formatTime
import com.vplayer.app.ui.player.PlayerActivity
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.util.CrashLog
import com.vplayer.app.util.ErrorLog
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.RssFeed
import com.vplayer.app.util.ContinueLabel
import com.vplayer.app.ui.theme.Bad
import androidx.compose.foundation.background
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.vplayer.app.ui.components.AppIcon
import com.vplayer.app.ui.components.InlineSegmented
import com.vplayer.app.ui.components.ScreenHeader
import com.vplayer.app.ui.components.TextAction
import com.vplayer.app.ui.components.appName
import com.vplayer.app.ui.theme.CardShape
import com.vplayer.app.ui.theme.Space
import kotlinx.coroutines.launch

@Composable
fun MeScreen(
    onHistory: () -> Unit, onFavorites: () -> Unit, onSettings: () -> Unit,
    onSpeedTest: () -> Unit = onSettings, onAbout: () -> Unit = {},
    onBookSources: () -> Unit = {}, onBookSettings: () -> Unit = {},
    onErrorLog: () -> Unit = {},
    onRss: () -> Unit = {},
) {
    val c = container()
    val s by c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var pinDialog by remember { mutableStateOf(false) }
    var urlDialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.page)) {
        ScreenHeader("我的")
        // v1.5 顶部：应用图标 + 名称 + 版本
        Row(
            Modifier.fillMaxWidth().padding(top = Space.xs).clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)
                .clickable(onClick = onAbout).padding(Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppIcon(52.dp)
            Column(Modifier.padding(start = Space.m).weight(1f)) {
                Text(appName(), style = MaterialTheme.typography.titleLarge)
                Text("版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Group("资料库") {
            OptionRow("观看历史", icon = Icons.Outlined.History, onClick = onHistory)
            OptionRow("我的收藏", icon = Icons.Outlined.FavoriteBorder, onClick = onFavorites)
        }
        // v1.6 阅读
        Group("阅读") {
            OptionRow("书源", subtitle = "导入、订阅、调试、检测", icon = Icons.Outlined.MenuBook, onClick = onBookSources)
            OptionRow("订阅", subtitle = "阅读格式的订阅源（文章）", icon = Icons.Outlined.RssFeed, onClick = onRss)
            OptionRow("阅读设置", subtitle = "去广告、字体、翻页", icon = Icons.Outlined.TextFields, onClick = onBookSettings)
        }
        Group("外观与安全") {
            OptionRow("主题", icon = Icons.Outlined.Palette) {
                InlineSegmented(listOf(1, 2, 0), s.theme, { listOf("系统", "深色", "浅色")[it] }) { i -> scope.launch { c.settings.setTheme(i) } }
            }
            SwitchRow("应用锁", s.appLock, icon = Icons.Outlined.Lock) { on ->
                if (on) pinDialog = true else scope.launch { c.settings.setAppLock(false, "") }
            }
        }
        Group("播放与网络") {
            OptionRow("播放与源设置", icon = Icons.Outlined.Tune, onClick = onSettings)
            OptionRow("测速", icon = Icons.Outlined.Speed, onClick = onSpeedTest)
        }
        Group("应用") {
            OptionRow("检查更新", subtitle = UpdateUi.lastCheckLine(s.lastUpdateCheck, s.lastGoodUpdateUrl), icon = Icons.Outlined.SystemUpdate,
                value = "v${BuildConfig.VERSION_NAME}", onClick = {
                scope.launch {
                    Toast.makeText(ctx, "正在检查更新", Toast.LENGTH_SHORT).show()
                    c.updates.check(manual = true)
                }
            })
            OptionRow("更新地址", icon = Icons.Outlined.Link, value = if (s.updateUrlOverride.isBlank()) "默认" else "自定义", onClick = { urlDialog = true })
            OptionRow("错误日志", subtitle = "查看、复制、上传到后台", icon = Icons.Outlined.BugReport,
                value = remember { ErrorLog.groups().size.takeIf { it > 0 }?.let { "$it 种" } }, onClick = onErrorLog)
            OptionRow("导出日志", icon = Icons.Outlined.Description, value = remember { "${CrashLog.crashFiles(ctx).size} 次崩溃" }, onClick = {
                runCatching { ctx.startActivity(CrashLog.export(ctx)) }
                    .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
            })
            OptionRow("清除缓存", icon = Icons.Outlined.CleaningServices, onClick = {
                scope.launch {
                    c.cms.clearCache()
                    ctx.cacheDir.resolve("img").deleteRecursively()
                    Toast.makeText(ctx, "已清除", Toast.LENGTH_SHORT).show()
                }
            })
            OptionRow("关于", icon = Icons.Outlined.Info, onClick = onAbout)
        }
        Text(
            "配置 r${c.config.effectiveRevision} · ${c.sources.builtInSources.size} 个源",
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth().padding(vertical = Space.l), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }

    if (pinDialog) {
        var pin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pinDialog = false },
            title = { Text("设置密码") },
            text = {
                OutlinedTextField(pin, { if (it.length <= 4 && it.all(Char::isDigit)) pin = it }, label = { Text("4 位数字") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), singleLine = true)
            },
            confirmButton = {
                TextButton(enabled = pin.length == 4, onClick = { scope.launch { c.settings.setAppLock(true, pin) }; pinDialog = false }) { Text("确定", color = Accent) }
            },
            dismissButton = { TextButton(onClick = { pinDialog = false }) { Text("取消") } },
        )
    }
    if (urlDialog) {
        var url by remember { mutableStateOf(s.updateUrlOverride) }
        AlertDialog(
            onDismissRequest = { urlDialog = false },
            title = { Text("更新地址") },
            text = {
                Column {
                    Text("留空使用默认地址", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(url, { url = it }, placeholder = { Text("https://…/update.json") }, singleLine = true, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { scope.launch { c.settings.setUpdateUrl(url) }; urlDialog = false }) { Text("保存", color = Accent) } },
            dismissButton = { TextButton(onClick = { urlDialog = false }) { Text("取消") } },
        )
    }
}

/** v1.5 关于：应用图标 + 名称（编译时由后台「应用外观」决定）+ 版本 / 配置 */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val c = container()
    val cfg by c.remoteConfig.config.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        BackTitle("关于", onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Space.page)) {
            Column(Modifier.fillMaxWidth().padding(top = Space.xl, bottom = Space.l), horizontalAlignment = Alignment.CenterHorizontally) {
                AppIcon(96.dp)
                Text(appName(), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = Space.m))
                Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
            Group {
                OptionRow("当前配置", value = "r${cfg.effectiveRevision} · ${c.sources.builtInSources.size} 个源")
                OptionRow("内置配置", value = "r${c.bakedConfig.effectiveRevision} · ${c.bakedConfig.sources.size} 个源")
            }
            Group(footer = "本应用不提供任何影视内容，内容均来自你添加的源。") {
                OptionRow("应用名称与图标", subtitle = "在后台「应用外观」中修改，编译发布后生效")
            }
            Spacer(Modifier.height(Space.xl))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.combinedClickable(onClick = onClick)

/** 二级页面顶栏：返回 + 标题 + 右侧操作 */
@Composable
fun BackTitle(title: String, onBack: () -> Unit, statusBar: Boolean = true, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (statusBar) Modifier.statusBarsPadding() else Modifier).height(56.dp).padding(end = Space.xs),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        action?.invoke()
    }
}

/** v1.3 编辑栏：全选 / 删除所选（长按单个删除仍然保留） */
@Composable
fun EditBar(selected: Int, total: Int, onSelectAll: () -> Unit, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onSelectAll) { Text(if (selected == total && total > 0) "取消全选" else "全选", color = Accent) }
        Text("已选 $selected 项", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        TextButton(onClick = onDelete, enabled = selected > 0) { Text("删除所选", color = if (selected > 0) Bad else MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val c = container()
    val list by c.db.playbackDao().observeHistoryList().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var confirmDelete by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val posterMenu = rememberPosterMenu()
    PosterMenuHost(posterMenu)
    Column(Modifier.fillMaxSize()) {
        BackTitle("观看历史", onBack) {
            if (list.isNotEmpty()) TextAction(if (editing) "完成" else "编辑") { editing = !editing; selected.clear() }
            if (!editing && list.isNotEmpty()) TextAction("清空") { confirmClear = true }
        }
        if (editing) EditBar(selected.size, list.size, onSelectAll = {
            if (selected.size == list.size) selected.clear() else { selected.clear(); selected.addAll(list.map { it.vodKey }) }
        }, onDelete = { confirmDelete = true })
        if (list.isEmpty()) EmptyBox("暂无观看记录", icon = Icons.Outlined.History)
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            items(list, key = { it.vodKey }) { h ->
                val on = h.vodKey in selected
                Row(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = {
                            if (editing) { if (on) selected.remove(h.vodKey) else selected.add(h.vodKey) }
                            else PlayerActivity.start(ctx, h.sourceId, h.vodId, h.lineIndex, h.epIndex, title = h.name, pic = h.pic)
                        },
                        onLongClick = { if (!editing) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); posterMenu.show(PosterTarget(h.sourceId, h.vodId, h.name, h.pic, inHistory = true)) } },
                    ).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (editing) Checkbox(on, { if (on) selected.remove(h.vodKey) else selected.add(h.vodKey) },
                        colors = CheckboxDefaults.colors(checkedColor = Accent))
                    Box(Modifier.width(128.dp).height(72.dp).clip(RoundedCornerShape(8.dp))) {
                        Poster(h.pic, h.name, Modifier.fillMaxSize())
                        if (h.duration > 0) LinearProgressIndicator(
                            progress = { (h.position.toFloat() / h.duration).coerceIn(0f, 1f) }, color = Accent, trackColor = Color(0x40FFFFFF),
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(h.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            ContinueLabel.of(h.epIndex, h.epCount, h.position, h.duration) + " · ${formatTime(h.position)} / ${formatTime(h.duration)}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("清空观看历史？") },
        confirmButton = { TextButton(onClick = { scope.launch { c.db.playbackDao().clearHistory() }; confirmClear = false }) { Text("清空", color = Accent) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("取消") } },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("删除 ${selected.size} 条观看记录？") },
        confirmButton = { TextButton(onClick = {
            val keys = selected.toList()
            scope.launch { c.db.playbackDao().deleteHistories(keys) }
            selected.clear(); editing = false; confirmDelete = false
        }) { Text("删除", color = Bad) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FavoritesScreen(onBack: () -> Unit, onOpen: (FavoriteEntity) -> Unit) {
    val c = container()
    val list by c.db.favoriteDao().observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var remove by remember { mutableStateOf<FavoriteEntity?>(null) }
    var newestFirst by remember { mutableStateOf(true) }
    var checking by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var confirmDelete by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val posterMenu = rememberPosterMenu()
    PosterMenuHost(posterMenu)

    // 打开收藏页时检查更新：批量请求详情，集数变多则显示“更新”角标
    LaunchedEffect(Unit) {
        checking = true
        runCatching {
            val favs = c.db.favoriteDao().all()
            favs.groupBy { it.sourceId }.forEach { (sid, items) ->
                val src = c.sources.byId(sid) ?: return@forEach
                val vods = runCatching { c.cms.details(src, items.map { it.vodId }) }.getOrDefault(emptyList()).associateBy { it.id }
                items.forEach { f ->
                    val v = vods[f.vodId] ?: return@forEach
                    val n = v.lines.maxOfOrNull { it.episodes.size } ?: 0
                    if (n > f.epCount) c.db.favoriteDao().upsert(f.copy(latestEpCount = n, hasUpdate = true, remarks = v.remarks))
                }
            }
        }
        checking = false
    }
    val sorted = if (newestFirst) list.sortedByDescending { it.createdAt } else list.sortedBy { it.createdAt }
    Column(Modifier.fillMaxSize()) {
        BackTitle("我的收藏", onBack) {
            if (!editing && list.size > 1) TextAction(if (newestFirst) "最新" else "最早", color = MaterialTheme.colorScheme.onSurfaceVariant) { newestFirst = !newestFirst }
            if (list.isNotEmpty()) TextAction(if (editing) "完成" else "编辑") { editing = !editing; selected.clear() }
        }
        if (checking) LinearProgressIndicator(color = Accent.copy(alpha = 0.7f), trackColor = Color.Transparent, modifier = Modifier.fillMaxWidth().height(1.dp))
        if (editing) EditBar(selected.size, list.size, onSelectAll = {
            if (selected.size == list.size) selected.clear() else { selected.clear(); selected.addAll(list.map { it.vodKey }) }
        }, onDelete = { confirmDelete = true })
        if (list.isEmpty()) EmptyBox("暂无收藏", icon = Icons.Outlined.FavoriteBorder)
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            items(sorted, key = { it.vodKey }) { f ->
                val on = f.vodKey in selected
                Column(Modifier.combinedClickable(onClick = {
                    if (editing) { if (on) selected.remove(f.vodKey) else selected.add(f.vodKey); return@combinedClickable }
                    if (f.hasUpdate) scope.launch { c.db.favoriteDao().upsert(f.copy(hasUpdate = false, epCount = f.latestEpCount)) }
                    onOpen(f)
                }, onLongClick = { if (!editing) { haptic.performHapticFeedback(HapticFeedbackType.LongPress); posterMenu.show(PosterTarget(f.sourceId, f.vodId, f.name, f.pic)) } })) {
                    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp))) {
                        Poster(f.pic, f.name, Modifier.fillMaxSize())
                        if (editing) Checkbox(on, { if (on) selected.remove(f.vodKey) else selected.add(f.vodKey) },
                            colors = CheckboxDefaults.colors(checkedColor = Accent, uncheckedColor = Color.White),
                            modifier = Modifier.align(Alignment.TopEnd))
                        if (f.hasUpdate) Badge("更新至${f.latestEpCount}", Modifier.align(Alignment.TopStart).padding(5.dp))
                        else if (f.remarks.isNotBlank()) Badge(f.remarks, Modifier.align(Alignment.BottomEnd).padding(5.dp))
                    }
                    Text(f.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("取消收藏 ${selected.size} 部？") },
        confirmButton = { TextButton(onClick = {
            val keys = selected.toList()
            scope.launch { c.db.favoriteDao().deleteMany(keys) }
            selected.clear(); editing = false; confirmDelete = false
        }) { Text("移除", color = Bad) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
    remove?.let { f ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("取消收藏") },
            text = { Text("从收藏中移除「${f.name}」？") },
            confirmButton = { TextButton(onClick = { scope.launch { c.db.favoriteDao().delete(f.vodKey) }; remove = null }) { Text("移除", color = Accent) } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } },
        )
    }
}

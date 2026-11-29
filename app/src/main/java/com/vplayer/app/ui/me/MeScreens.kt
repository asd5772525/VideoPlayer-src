package com.vplayer.app.ui.me

import androidx.compose.foundation.ExperimentalFoundationApi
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
import com.vplayer.app.util.ContinueLabel
import com.vplayer.app.ui.theme.Bad
import androidx.compose.foundation.background
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch

@Composable
fun MeScreen(onHistory: () -> Unit, onFavorites: () -> Unit, onSettings: () -> Unit) {
    val c = container()
    val s by c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var themeDialog by remember { mutableStateOf(false) }
    var pinDialog by remember { mutableStateOf(false) }
    var urlDialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text("我的", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 10.dp))
        Group {
            OptionRow("观看历史", onClick = onHistory, value = "")
            OptionRow("我的收藏", onClick = onFavorites, value = "")
            OptionRow("深色 / 浅色主题", value = listOf("跟随系统", "深色", "浅色")[s.theme], onClick = { themeDialog = true })
            SwitchRow("应用锁", s.appLock, subtitle = "启动时需输入 4 位数字密码，可选") { on ->
                if (on) pinDialog = true else scope.launch { c.settings.setAppLock(false, "") }
            }
            OptionRow("检查更新", subtitle = UpdateUi.lastCheckLine(s.lastUpdateCheck, s.lastGoodUpdateUrl), value = "v${BuildConfig.VERSION_NAME}", onClick = {
                scope.launch {
                    Toast.makeText(ctx, "正在检查更新…", Toast.LENGTH_SHORT).show()
                    c.updates.check(manual = true)
                }
            })
            OptionRow("更新地址", subtitle = c.updates.urls().firstOrNull() ?: "未配置", value = "远程 JSON", onClick = { urlDialog = true })
        }
        Group("更多") {
            OptionRow("播放与接口设置", subtitle = "数据源 · 解析接口 · 播放器 · 下载", onClick = onSettings, value = "")
            OptionRow("导出日志", subtitle = "崩溃记录与播放 / 解析错误日志，反馈问题时发给开发者（只保存在本机）", value = remember { "${CrashLog.crashFiles(ctx).size} 次崩溃" }, onClick = {
                runCatching { ctx.startActivity(CrashLog.export(ctx)) }
                    .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
            })
            OptionRow("清除缓存", subtitle = "清除接口与图片缓存（不影响下载与历史）", onClick = {
                scope.launch {
                    c.cms.clearCache()
                    ctx.cacheDir.resolve("img").deleteRecursively()
                    Toast.makeText(ctx, "已清除", Toast.LENGTH_SHORT).show()
                }
            })
        }
        Text(
            "配置版本 r${c.config.effectiveRevision} · 源 ${c.sources.builtInSources.size} 个",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp),
        )
    }

    if (themeDialog) AlertDialog(
        onDismissRequest = { themeDialog = false },
        title = { Text("主题") },
        text = {
            Column {
                listOf("跟随系统", "深色", "浅色").forEachIndexed { i, t ->
                    Text(t, color = if (i == s.theme) Accent else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().combinedClickableCompat { scope.launch { c.settings.setTheme(i) }; themeDialog = false }.padding(vertical = 12.dp))
                }
            }
        },
        confirmButton = {},
    )
    if (pinDialog) {
        var pin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pinDialog = false },
            title = { Text("设置应用锁密码") },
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
            title = { Text("更新地址（update.json）") },
            text = {
                Column {
                    Text("留空使用内置地址（GitHub raw / jsDelivr 镜像）。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(url, { url = it }, placeholder = { Text("https://…/update.json") }, singleLine = true, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { scope.launch { c.settings.setUpdateUrl(url) }; urlDialog = false }) { Text("保存", color = Accent) } },
            dismissButton = { TextButton(onClick = { urlDialog = false }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = this.combinedClickable(onClick = onClick)

@Composable
fun BackTitle(title: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().statusBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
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
    val posterMenu = rememberPosterMenu()
    PosterMenuHost(posterMenu)
    Column(Modifier.fillMaxSize()) {
        BackTitle("观看历史", onBack) {
            if (list.isNotEmpty()) TextButton(onClick = { editing = !editing; selected.clear() }) { Text(if (editing) "完成" else "编辑", color = Accent) }
            if (!editing) TextButton(onClick = { confirmClear = true }) { Text("清空", color = Accent) }
        }
        if (editing) EditBar(selected.size, list.size, onSelectAll = {
            if (selected.size == list.size) selected.clear() else { selected.clear(); selected.addAll(list.map { it.vodKey }) }
        }, onDelete = { confirmDelete = true })
        if (list.isEmpty()) EmptyBox("还没有观看记录")
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            items(list, key = { it.vodKey }) { h ->
                val on = h.vodKey in selected
                Row(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = {
                            if (editing) { if (on) selected.remove(h.vodKey) else selected.add(h.vodKey) }
                            else PlayerActivity.start(ctx, h.sourceId, h.vodId, h.lineIndex, h.epIndex, title = h.name, pic = h.pic)
                        },
                        onLongClick = { if (!editing) posterMenu.show(PosterTarget(h.sourceId, h.vodId, h.name, h.pic, inHistory = true)) },
                    ).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (editing) Checkbox(on, { if (on) selected.remove(h.vodKey) else selected.add(h.vodKey) },
                        colors = CheckboxDefaults.colors(checkedColor = Accent))
                    Box(Modifier.width(110.dp).height(64.dp).clip(RoundedCornerShape(8.dp))) {
                        Poster(h.pic, h.name, Modifier.fillMaxSize())
                        if (h.duration > 0) LinearProgressIndicator(
                            progress = { (h.position.toFloat() / h.duration).coerceIn(0f, 1f) }, color = Accent, trackColor = Color(0x552A2D36),
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(h.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            ContinueLabel.of(h.epIndex, h.epCount, h.position, h.duration) + " · ${formatTime(h.position)} / ${formatTime(h.duration)}",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                        )
                        if (!editing) Text("长按：收藏 / 下载 / 换源 / 从历史移除 · 右上角「编辑」可多选", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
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
        BackTitle("我的收藏" + if (checking) " · 检查更新中" else "", onBack) {
            if (!editing) TextButton(onClick = { newestFirst = !newestFirst }) { Text(if (newestFirst) "最新收藏 ⇅" else "最早收藏 ⇅", color = Accent, fontSize = 12.sp) }
            if (list.isNotEmpty()) TextButton(onClick = { editing = !editing; selected.clear() }) { Text(if (editing) "完成" else "编辑", color = Accent, fontSize = 12.sp) }
        }
        if (editing) EditBar(selected.size, list.size, onSelectAll = {
            if (selected.size == list.size) selected.clear() else { selected.clear(); selected.addAll(list.map { it.vodKey }) }
        }, onDelete = { confirmDelete = true })
        if (list.isEmpty()) EmptyBox("还没有收藏：播放页点 ♡ 收藏，或者长按封面选「收藏」")
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            items(sorted, key = { it.vodKey }) { f ->
                val on = f.vodKey in selected
                Column(Modifier.combinedClickable(onClick = {
                    if (editing) { if (on) selected.remove(f.vodKey) else selected.add(f.vodKey); return@combinedClickable }
                    if (f.hasUpdate) scope.launch { c.db.favoriteDao().upsert(f.copy(hasUpdate = false, epCount = f.latestEpCount)) }
                    onOpen(f)
                }, onLongClick = { if (!editing) posterMenu.show(PosterTarget(f.sourceId, f.vodId, f.name, f.pic)) })) {
                    Box(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(8.dp))) {
                        Poster(f.pic, f.name, Modifier.fillMaxSize())
                        if (editing) Checkbox(on, { if (on) selected.remove(f.vodKey) else selected.add(f.vodKey) },
                            colors = CheckboxDefaults.colors(checkedColor = Accent, uncheckedColor = Color.White),
                            modifier = Modifier.align(Alignment.TopEnd))
                        if (f.hasUpdate) Badge("更新至${f.latestEpCount}", Modifier.align(Alignment.TopStart).padding(5.dp))
                        else if (f.remarks.isNotBlank()) Badge(f.remarks, Modifier.align(Alignment.BottomEnd).padding(5.dp))
                    }
                    Text(f.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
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

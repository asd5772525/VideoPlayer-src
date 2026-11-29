package com.vplayer.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.app.data.cms.ParseItem
import com.vplayer.app.data.cms.SourceItem
import com.vplayer.app.data.cms.SourceRepository
import com.vplayer.app.ui.category.Chip
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.LatencyBadge
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.SwitchRow
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.me.BackTitle
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.Bad
import com.vplayer.app.ui.theme.Ok
import com.vplayer.app.player.engine.Kernel
import com.vplayer.app.player.engine.PlaybackProfiles
import kotlinx.coroutines.launch

private sealed interface Dlg {
    data object AddSource : Dlg
    data class EditSource(val item: SourceItem) : Dlg
    data object Import : Dlg
    data object AddParse : Dlg
    data class EditParse(val item: ParseItem) : Dlg
    data class IntSlider(val title: String, val value: Int, val range: IntRange, val unit: String, val onSave: (Int) -> Unit) : Dlg
    data class TextInput(val title: String, val value: String, val hint: String, val onSave: (String) -> Unit) : Dlg
}

private val SECTIONS = listOf("播放", "源与解析", "下载", "网络", "通用", "关于")

@Composable
private fun StatusDot(ok: Boolean?) {
    Box(Modifier.size(8.dp).background(when (ok) { true -> Ok; false -> Bad; null -> Color.Gray }, CircleShape))
}

@Composable
fun SettingsScreen(onBack: () -> Unit, initialSection: Int = 0, openAdd: Boolean = false, runTest: Boolean = false, onSpeedTest: () -> Unit = {}) {
    val c = container()
    val s by c.settings.state.collectAsStateWithLifecycle()
    val sources by c.sources.sources.collectAsStateWithLifecycle()
    val parses by c.sources.parses.collectAsStateWithLifecycle()
    val current by c.sources.current.collectAsStateWithLifecycle()
    val removed by c.sources.removed.collectAsStateWithLifecycle(initialValue = emptyList())
    val testing by c.health.running.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var dlg by remember { mutableStateOf<Dlg?>(null) }
    var section by rememberSaveable { mutableIntStateOf(initialSection.coerceIn(0, SECTIONS.size - 1)) }
    // 首次引导跳过来：直接打开「添加数据源」/ 开始测速
    LaunchedEffect(Unit) {
        if (openAdd) dlg = Dlg.AddSource
        if (runTest) c.health.checkAll(force = true)
    }

    Column(Modifier.fillMaxSize()) {
        BackTitle("播放与接口设置", onBack) {
            if (testing) CircularProgressIndicator(Modifier.size(18.dp).padding(end = 4.dp), color = Accent, strokeWidth = 2.dp)
            TextButton(onClick = { scope.launch { c.health.checkAll(force = true) } }, enabled = !testing) {
                Text(if (testing) "测速中" else "一键测速", color = Accent)
            }
        }
        // v1.3 设置分组：播放 / 源与解析 / 下载 / 网络（含大陆选项）/ 通用 / 关于
        ScrollableTabRow(
            selectedTabIndex = section, edgePadding = 12.dp, containerColor = Color.Transparent, divider = {},
            indicator = { pos -> if (section < pos.size) TabRowDefaults.SecondaryIndicator(Modifier.tabIndicatorOffset(pos[section]), color = Accent) },
        ) {
            SECTIONS.forEachIndexed { i, t ->
                Tab(selected = i == section, onClick = { section = i }, text = { Text(t, fontSize = 13.sp, color = if (i == section) Accent else MaterialTheme.colorScheme.onSurfaceVariant) })
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
          if (section == 1) {
            ConfigSyncGroup()
            Group("播放源测速") {
                OptionRow("🚀 播放源测速", "在本机网络上测每个源的接口延迟、首包时间和下载速度，按速度排序；首页「⚡ 自动」用测出的最快源", onClick = onSpeedTest)
            }
            Group("数据源（苹果CMS 兼容 JSON/XML 接口，按响应速度排序）") {
                if (sources.isEmpty()) OptionRow("暂无数据源", "可添加本地源，或由管理员在后台配置（保存后手机自动同步，不用更新 App）")
                sources.forEach { item ->
                    val src = item.source
                    OptionRow(
                        title = src.name + (if (src.id == current?.id) "（当前）" else "") + (if (src.builtIn) " · 内置" else " · 本地"),
                        subtitle = src.api + if (item.failCount > 0) "  · 连续失败 ${item.failCount} 次" else "",
                        onClick = { dlg = Dlg.EditSource(item) },
                        leading = { StatusDot(if (item.tested) item.ok else null) },
                    ) { LatencyBadge(item.latencyMs, item.tested) }
                }
                OptionRow("＋ 添加数据源", "填写接口地址，自动识别 JSON / XML", onClick = { dlg = Dlg.AddSource })
                OptionRow("订阅导入", "从订阅 JSON 地址批量导入源与解析", onClick = { dlg = Dlg.Import })
            }
            if (removed.isNotEmpty()) Group("已自动移除的源（连续 3 次测速失败）") {
                removed.forEach { h ->
                    OptionRow(h.name + if (h.kind == "parse") " · 解析" else "", h.url) {
                        TextButton(onClick = { scope.launch { c.sources.restore(h) } }) { Text("恢复", color = Accent) }
                    }
                }
            }
            Group("解析接口") {
                parses.forEach { item ->
                    val p = item.parse
                    val owner = p.ownerId.takeIf { it.isNotEmpty() }?.let { id -> sources.firstOrNull { it.source.id == id }?.source?.name ?: "已移除的源" }
                    OptionRow(
                        p.name + (if (p.builtIn) " · 内置" else " · 本地") + " · " + (if (p.type == "webview") "网页嗅探" else "JSON") +
                            (owner?.let { " · 仅「$it」" } ?: ""),
                        p.url, onClick = { dlg = Dlg.EditParse(item) },
                        leading = { StatusDot(if (item.lastCheck > 0) item.ok else null) },
                    ) { LatencyBadge(item.latencyMs, item.lastCheck > 0) }
                }
                OptionRow("＋ 添加解析接口", "格式：解析地址前缀，播放地址会拼接在后面", onClick = { dlg = Dlg.AddParse })
                SwitchRow("直链优先（m3u8/mp4 不走解析）", s.directFirst) { v -> scope.launch { c.settings.setDirectFirst(v) } }
                SwitchRow("自动测速选择最快线路", s.autoSpeedTest) { v -> scope.launch { c.settings.setAutoSpeedTest(v) } }
                SwitchRow("解析竞速", s.parseRace, "前两个解析接口同时请求，谁先返回能用的地址就用谁（更快，多一次请求）") { v ->
                    scope.launch { c.settings.setParseRace(v) }
                }
            }
          }
          if (section == 0) {
            Group("播放器") {
                val kernelNow = Kernel.of(s.kernel)
                OptionRow("播放内核", "自动 = 先用 ExoPlayer，遇到它播不了的格式自动换 IJK") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(Kernel.AUTO, Kernel.EXO, Kernel.IJK, Kernel.SYSTEM).forEach { k ->
                            Text(if (k == Kernel.SYSTEM) "系统" else if (k == Kernel.EXO) "Exo" else k.label, fontSize = 12.sp,
                                color = if (k == kernelNow) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { scope.launch { c.settings.setKernel(k.id) } }.padding(2.dp))
                        }
                    }
                }
                var statsVer by remember { mutableStateOf(0) }
                val stats = remember(statsVer) { c.kernelStats.summary() }
                if (stats.isNotEmpty()) OptionRow(
                    "起播速度对比（本机实测，点击清空）",
                    stats.joinToString("\n") { "${it.kernel.label}：平均 ${fmtMs(it.avgMs)}，最快 ${fmtMs(it.bestMs)}，最近 ${fmtMs(it.lastMs)}（${it.count} 次）" },
                    onClick = { c.kernelStats.reset(); statsVer++; Toast.makeText(ctx, "已清空", Toast.LENGTH_SHORT).show() },
                )
                SwitchRow("硬件解码", s.hwDecode, "关闭后优先软解，兼容性更好但更耗电") { v -> scope.launch { c.settings.setHwDecode(v) } }
                SwitchRow("去除插播广告", s.adFilter, "自动识别 M3U8 里插在正片中间的短广告片段（保守策略，最多去掉 20%），播放与下载都生效；系统播放器内核不支持") { v ->
                    scope.launch { c.settings.setAdFilter(v) }
                }
                SwitchRow("播放失败自动换线", s.autoFailover, "出错或卡顿超过 8 秒时，自动换下一个解析 / 线路，保留进度") { v ->
                    scope.launch { c.settings.setAutoFailover(v) }
                }
            }
            Group("加载策略（影响起播速度和卡顿）") {
                OptionRow("预设") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlaybackProfiles.PRESETS.forEach { p ->
                            Text(p.label.substringBefore("（"), fontSize = 12.sp,
                                color = if (p.id == s.preset) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { scope.launch { c.settings.setPreset(p.id) } }.padding(2.dp))
                        }
                    }
                }
                val prof = PlaybackProfiles.of(s)
                OptionRow(PlaybackProfiles.PRESETS.firstOrNull { it.id == s.preset }?.hint ?: "", prof.summary())
                if (s.preset == "custom") {
                    fun custom(block: suspend () -> Unit) { scope.launch { c.settings.setPreset("custom"); block() } }
                    OptionRow("起播缓冲", value = "${s.startMs} 毫秒", onClick = {
                        dlg = Dlg.IntSlider("起播前至少缓冲", s.startMs, 100..5000, "毫秒") { v -> custom { c.settings.setStartMs(v) } }
                    })
                    OptionRow("卡顿后恢复缓冲", value = "${s.rebufferMs} 毫秒", onClick = {
                        dlg = Dlg.IntSlider("卡顿后至少缓冲", s.rebufferMs, 100..10000, "毫秒") { v -> custom { c.settings.setRebufferMs(v) } }
                    })
                    OptionRow("最少缓冲", value = "${s.minBufferSeconds} 秒", onClick = {
                        dlg = Dlg.IntSlider("最少缓冲", s.minBufferSeconds, 1..60, "秒") { v -> custom { c.settings.setMinBufferSeconds(v) } }
                    })
                    OptionRow("最多缓冲", value = "${s.bufferSeconds} 秒", onClick = {
                        dlg = Dlg.IntSlider("最多缓冲", s.bufferSeconds, 10..300, "秒") { v -> custom { c.settings.setBufferSeconds(v) } }
                    })
                    OptionRow("边播边存缓存", value = "${s.cacheSizeMb} MB", onClick = {
                        dlg = Dlg.IntSlider("边播边存缓存（重启生效）", s.cacheSizeMb, 128..4096, "MB") { v -> custom { c.settings.setCacheSizeMb(v) } }
                    })
                    OptionRow("连接超时", value = "${s.connectTimeoutSec} 秒", onClick = {
                        dlg = Dlg.IntSlider("连接超时", s.connectTimeoutSec, 2..30, "秒") { v -> custom { c.settings.setConnectTimeoutSec(v) } }
                    })
                    OptionRow("读取超时", value = "${s.readTimeoutSec} 秒", onClick = {
                        dlg = Dlg.IntSlider("读取超时", s.readTimeoutSec, 3..60, "秒") { v -> custom { c.settings.setReadTimeoutSec(v) } }
                    })
                    SwitchRow("预加载下一集", s.preloadNext) { v -> custom { c.settings.setPreloadNext(v) } }
                    SwitchRow("DNS 预解析 / 连接预热", s.dnsPrefetch, "启动和打开详情页时提前和源、解析接口建立连接") { v -> custom { c.settings.setDnsPrefetch(v) } }
                }
            }
            Group("播放") {
                SwitchRow("记忆播放进度", s.rememberProgress) { v -> scope.launch { c.settings.setRememberProgress(v) } }
                SwitchRow("自动下一集", s.autoNext) { v -> scope.launch { c.settings.setAutoNext(v) } }
                OptionRow("默认倍速") {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1.0f, 1.25f, 1.5f, 2.0f).forEach { sp ->
                            Text("${sp}x", fontSize = 12.sp, color = if (sp == s.defaultSpeed) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { scope.launch { c.settings.setDefaultSpeed(sp) } }.padding(2.dp))
                        }
                    }
                }
                OptionRow("默认跳过片头", value = "${s.skipIntro} 秒", onClick = {
                    dlg = Dlg.IntSlider("默认跳过片头", s.skipIntro, 0..300, "秒") { v -> scope.launch { c.settings.setSkipIntro(v) } }
                })
                OptionRow("默认跳过片尾", value = "${s.skipOutro} 秒", onClick = {
                    dlg = Dlg.IntSlider("默认跳过片尾", s.skipOutro, 0..300, "秒") { v -> scope.launch { c.settings.setSkipOutro(v) } }
                })
                Text("  每部剧可以在播放页单独设置片头片尾（按 源 + 影片 记住），没单独设置的用这里的默认值", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
                SwitchRow("片尾倒计时自动下一集", s.nextCountdown, "最后 5 秒显示「5 秒后播放下一集」，可以取消") { v -> scope.launch { c.settings.setNextCountdown(v) } }
                SwitchRow("显示网速 / 缓冲", s.netOverlay) { v -> scope.launch { c.settings.setNetOverlay(v) } }
                SwitchRow("后台播放（只放声音）", s.bgAudio, "切到后台继续播放并显示媒体通知（不进画中画）。ExoPlayer 后台只解码声音；IJK / 系统内核后台仍会解码画面，更耗电，部分系统播放器可能暂停") { v ->
                    scope.launch { c.settings.setBgAudio(v) }
                }
            }
          }
          if (section == 2) {
            Group("下载") {
                SwitchRow("下载线程：自动", s.downloadAuto, "从 8 个开始，按实际速度、出错率和服务器限流（429 / 503）在 4–16 之间自动调整") { v ->
                    scope.launch { c.settings.setDownloadAuto(v) }
                }
                if (!s.downloadAuto) OptionRow("下载线程数（每个任务）", value = "${s.downloadThreads}", onClick = {
                    dlg = Dlg.IntSlider("下载线程数", s.downloadThreads, 1..16, "") { v -> scope.launch { c.settings.setDownloadThreads(v) } }
                })
                OptionRow("最大同时下载任务", value = "${s.maxDownloadTasks}", onClick = {
                    dlg = Dlg.IntSlider("最大同时下载任务", s.maxDownloadTasks, 1..5, "") { v -> scope.launch { c.settings.setMaxDownloadTasks(v) } }
                })
                SwitchRow("仅 Wi-Fi 下载", s.wifiOnly) { v -> scope.launch { c.settings.setWifiOnly(v) } }
                SwitchRow("下载完成后合并成一个 MP4（实验）", s.mergeMp4,
                    "M3U8 下载完后用系统编码器无损转封装成单个 MP4，方便拷到电脑；不支持的格式（加密 / 部分音频编码）会保留原来的分片，照样能离线播放") { v ->
                    scope.launch { c.settings.setMergeMp4(v) }
                }
            }
          }
          if (section == 3) NetworkSection(s, onEdit = { title, value, hint, save -> dlg = Dlg.TextInput(title, value, hint, save) })
          if (section == 4) GeneralSection(s)
          if (section == 5) AboutSection()
            Spacer(Modifier.height(32.dp))
        }
    }

    when (val d = dlg) {
        null -> {}
        Dlg.AddSource -> SourceEditDialog("添加数据源", "", "", onDismiss = { dlg = null }, testUrl = { c.health.testSource(it) }) { name, api ->
            scope.launch {
                val ok = c.sources.addLocalSource(name, api)
                Toast.makeText(ctx, if (ok) "已添加" else "地址为空或已存在", Toast.LENGTH_SHORT).show()
                if (ok) c.health.checkAll(force = true)
            }
            dlg = null
        }
        is Dlg.EditSource -> {
            val src = d.item.source
            if (src.builtIn) AlertDialog(
                onDismissRequest = { dlg = null },
                title = { Text(src.name) },
                text = { Text("内置源（只读）\n${src.api}\n\n内置源由管理员在后台配置，随新版本更新。") },
                confirmButton = { TextButton(onClick = { scope.launch { c.sources.select(src.id) }; dlg = null }) { Text("设为当前", color = Accent) } },
                dismissButton = { TextButton(onClick = { dlg = null }) { Text("关闭") } },
            ) else SourceEditDialog("编辑数据源", src.name, src.api, onDismiss = { dlg = null }, testUrl = { c.health.testSource(it) },
                extra = {
                    Row {
                        TextButton(onClick = { scope.launch { c.sources.select(src.id) }; dlg = null }) { Text("设为当前", color = Accent) }
                        TextButton(onClick = { scope.launch { c.sources.deleteLocalSource(src.id) }; dlg = null }) { Text("删除", color = Bad) }
                    }
                }) { name, api ->
                scope.launch { c.sources.updateLocalSource(src.id, name, api, SourceRepository.detectType(api)) }
                dlg = null
            }
        }
        Dlg.Import -> {
            var url by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { dlg = null },
                title = { Text("订阅导入") },
                text = {
                    Column {
                        Text("支持格式：[{\"name\",\"api\"}] 或 {\"sources\":[…],\"parses\":[…]}（兼容 TVBox sites）",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(url, { url = it }, placeholder = { Text("https://…/sources.json") }, singleLine = true, modifier = Modifier.padding(top = 8.dp))
                    }
                },
                confirmButton = {
                    TextButton(enabled = !busy && url.startsWith("http"), onClick = {
                        busy = true
                        scope.launch {
                            val msg = runCatching { c.sources.importSubscription(url.trim()) }
                                .fold({ (a, b) -> "导入 $a 个源、$b 个解析" }, { "导入失败：${it.message}" })
                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                            busy = false; dlg = null
                            c.health.checkAll(force = true)
                        }
                    }) { Text(if (busy) "导入中…" else "导入", color = Accent) }
                },
                dismissButton = { TextButton(onClick = { dlg = null }) { Text("取消") } },
            )
        }
        Dlg.AddParse -> ParseEditDialog("添加解析接口", "", "", "json", onDismiss = { dlg = null }) { n, u, t ->
            scope.launch { c.sources.addLocalParse(n, u, t) }
            dlg = null
        }
        is Dlg.EditParse -> {
            val p = d.item.parse
            if (p.builtIn) AlertDialog(
                onDismissRequest = { dlg = null }, title = { Text(p.name) },
                text = { Text("内置解析接口（只读）\n${p.url}") },
                confirmButton = { TextButton(onClick = { dlg = null }) { Text("关闭") } },
            ) else ParseEditDialog("编辑解析接口", p.name, p.url, p.type, onDismiss = { dlg = null },
                onDelete = { scope.launch { c.sources.deleteLocalParse(p.id) }; dlg = null }) { n, u, t ->
                scope.launch { c.sources.updateLocalParse(p.id, n, u, t) }
                dlg = null
            }
        }
        is Dlg.TextInput -> {
            var v by remember(d) { mutableStateOf(d.value) }
            AlertDialog(
                onDismissRequest = { dlg = null },
                title = { Text(d.title) },
                text = {
                    Column {
                        Text(d.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(v, { v = it }, singleLine = true, placeholder = { Text("留空 = 不使用") }, modifier = Modifier.padding(top = 8.dp))
                    }
                },
                confirmButton = { TextButton(onClick = { d.onSave(v.trim()); dlg = null }) { Text("保存", color = Accent) } },
                dismissButton = { TextButton(onClick = { dlg = null }) { Text("取消") } },
            )
        }
        is Dlg.IntSlider -> {
            var v by remember(d) { mutableFloatStateOf(d.value.toFloat()) }
            AlertDialog(
                onDismissRequest = { dlg = null },
                title = { Text(d.title) },
                text = {
                    Column {
                        Text("${v.toInt()} ${d.unit}", color = Accent)
                        Slider(v, { v = it }, valueRange = d.range.first.toFloat()..d.range.last.toFloat(),
                            colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent))
                    }
                },
                confirmButton = { TextButton(onClick = { d.onSave(v.toInt()); dlg = null }) { Text("保存", color = Accent) } },
                dismissButton = { TextButton(onClick = { dlg = null }) { Text("取消") } },
            )
        }
    }
}

@Composable
private fun SourceEditDialog(
    title: String, name0: String, api0: String,
    onDismiss: () -> Unit,
    testUrl: suspend (String) -> Long,
    extra: (@Composable () -> Unit)? = null,
    onSave: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf(name0) }
    var api by remember { mutableStateOf(api0) }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("名称（可留空）") }, singleLine = true)
                OutlinedTextField(api, { api = it }, label = { Text("接口地址") },
                    placeholder = { Text("https://your-api.example/api.php/provide/vod") }, modifier = Modifier.padding(top = 8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = api.startsWith("http"), onClick = {
                        result = "测试中…"
                        scope.launch {
                            val ms = testUrl(api.trim())
                            result = if (ms >= 0) "✅ 成功 · ${ms}ms · ${if (SourceRepository.detectType(api) == "xml") "XML" else "JSON"}"
                            else "❌ 失败：无法获取分类或列表，请检查地址"
                        }
                    }) { Text("测试", color = Accent) }
                    result?.let { Text(it, fontSize = 12.sp) }
                }
                extra?.invoke()
            }
        },
        confirmButton = { TextButton(enabled = api.startsWith("http"), onClick = { onSave(name.trim(), api.trim()) }) { Text("保存", color = Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun ParseEditDialog(
    title: String, name0: String, url0: String, type0: String,
    onDismiss: () -> Unit, onDelete: (() -> Unit)? = null,
    onSave: (String, String, String) -> Unit,
) {
    var name by remember { mutableStateOf(name0) }
    var url by remember { mutableStateOf(url0) }
    var type by remember { mutableStateOf(type0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("名称（可留空）") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("解析地址前缀") },
                    placeholder = { Text("https://your-parse.example/?url=") }, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("JSON 接口", type == "json") { type = "json" }
                    Chip("网页嗅探", type == "webview") { type = "webview" }
                }
                if (onDelete != null) TextButton(onClick = onDelete) { Text("删除此解析", color = Bad) }
            }
        },
        confirmButton = { TextButton(enabled = url.startsWith("http"), onClick = { onSave(name.trim(), url.trim(), type) }) { Text("保存", color = Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}


private fun fmtMs(ms: Long) = if (ms < 1000) "${ms}ms" else "%.1fs".format(java.util.Locale.US, ms / 1000f)

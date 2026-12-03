package com.vplayer.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vplayer.app.BuildConfig
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vplayer.app.data.config.ConfigSyncUi
import com.vplayer.app.data.config.SyncResult
import com.vplayer.app.data.net.DohMode
import com.vplayer.app.data.prefs.AppSettings
import com.vplayer.app.update.Mirrors
import com.vplayer.app.update.UpdateUi
import com.vplayer.app.ui.components.Group
import com.vplayer.app.ui.components.OptionRow
import com.vplayer.app.ui.components.container
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.util.CrashLog
import kotlinx.coroutines.launch

/** v1.4.1「立即同步配置」：管理员在后台保存后，App 运行时拉取最新 config.json，不用重新编译安装 */
@Composable
fun ConfigSyncGroup() {
    val c = container()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val info by c.remoteConfig.info.collectAsStateWithLifecycle()
    Group("配置同步", footer = "后台保存后约 1 分钟内自动同步") {
        OptionRow(
            "立即同步",
            ConfigSyncUi.line(info, System.currentTimeMillis()),
            value = if (info.running) "同步中" else "r${info.revision}",
            onClick = {
                if (!info.running) scope.launch {
                    val r = c.remoteConfig.sync(force = true)
                    // 更新了的话 MainActivity 会弹「配置已更新」，这里只提示其它结果
                    if (r !is SyncResult.Updated) Toast.makeText(ctx, ConfigSyncUi.resultText(r), Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

/** v1.3 网络（含大陆选项）：DNS 加速、自有加速域名、GitHub 加速前缀、更新地址 */
@Composable
fun NetworkSection(s: AppSettings, onEdit: (title: String, value: String, hint: String, save: (String) -> Unit) -> Unit) {
    val c = container()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    Group("DNS", footer = "「自动」：先用系统 DNS，解析失败时依次用阿里 / 腾讯 / Cloudflare 的 DoH 重试；选具体服务商则只用它重试") {
        // v1.5.1：五个选项放不进一行的右侧，单独占一行（放得下两端对齐，放不下横向滚动）
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("DNS 加速", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            com.vplayer.app.ui.components.Segmented(DohMode.entries.map { it.id }, DohMode.of(s.dohMode).id,
                { id -> DohMode.entries.first { it.id == id }.label }, { id -> scope.launch { c.settings.setDohMode(id) } },
                modifier = Modifier.padding(top = 8.dp), scroll = true, fillWidth = true)
        }
    }
    ConfigSyncGroup()
    Group("在线更新") {
        val baked = Mirrors.normDomain(c.config.mirror)
        OptionRow(
            "加速域名",
            if (baked.isNotEmpty()) "内置 $baked" else null,
            value = Mirrors.normDomain(s.mirrorDomain).ifEmpty { if (baked.isNotEmpty()) "用内置" else "未设置" },
            onClick = {
                onEdit("加速域名", s.mirrorDomain, "https:// 开头，不带路径") { v ->
                    if (v.isNotEmpty() && Mirrors.normDomain(v).isEmpty()) Toast.makeText(ctx, "需要 https:// 开头", Toast.LENGTH_SHORT).show()
                    else scope.launch { c.settings.setMirrorDomain(Mirrors.normDomain(v)) }
                }
            },
        )
        OptionRow(
            "GitHub 加速前缀",
            "最后尝试，安装包仍校验 md5",
            value = Mirrors.normPrefix(s.ghProxyPrefix).ifEmpty { "未设置" },
            onClick = {
                onEdit("GitHub 加速前缀", s.ghProxyPrefix, "如 https://ghproxy.example/") { v ->
                    if (v.isNotEmpty() && Mirrors.normPrefix(v).isEmpty()) Toast.makeText(ctx, "需要 https:// 开头", Toast.LENGTH_SHORT).show()
                    else scope.launch { c.settings.setGhProxyPrefix(v) }
                }
            },
        )
        var showList by remember { mutableStateOf(false) }
        OptionRow("检查顺序", if (showList) c.updates.urls().mapIndexed { i, u -> "${i + 1}. $u" }.joinToString("\n") else null,
            onClick = { showList = !showList })
        OptionRow("检查更新", UpdateUi.lastCheckLine(s.lastUpdateCheck, s.lastGoodUpdateUrl), value = "v${BuildConfig.VERSION_NAME}", onClick = {
            scope.launch {
                Toast.makeText(ctx, "正在检查更新", Toast.LENGTH_SHORT).show()
                c.updates.check(manual = true)
            }
        })
        OptionRow("更新地址", s.updateUrlOverride.ifEmpty { null }, value = if (s.updateUrlOverride.isEmpty()) "默认" else null, onClick = {
            onEdit("更新地址", s.updateUrlOverride, "填写后优先使用") { v -> scope.launch { c.settings.setUpdateUrl(v) } }
        })
    }
}

@Composable
fun GeneralSection(s: AppSettings) {
    val c = container()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    Group("通用") {
        OptionRow("主题") {
            com.vplayer.app.ui.components.InlineSegmented(listOf(1, 2, 0), s.theme, { listOf("系统", "深色", "浅色")[it] }) { i ->
                scope.launch { c.settings.setTheme(i) }
            }
        }
        OptionRow("应用锁", "在「我的」中设置", value = if (s.appLock) "已开启" else "关闭")
        OptionRow("清除缓存", "不影响下载与历史", onClick = {
            scope.launch {
                c.cms.clearCache()
                ctx.cacheDir.resolve("img").deleteRecursively()
                Toast.makeText(ctx, "已清除", Toast.LENGTH_SHORT).show()
            }
        })
        OptionRow("导出日志", "仅保存在本机", onClick = {
            runCatching { ctx.startActivity(CrashLog.export(ctx)) }
                .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
        })
    }
}

@Composable
fun AboutSection() {
    val c = container()
    val cfg by c.remoteConfig.config.collectAsStateWithLifecycle()
    androidx.compose.foundation.layout.Column(
        Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp),
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
    ) {
        com.vplayer.app.ui.components.AppIcon(72.dp)
        Text(com.vplayer.app.ui.components.appName(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp))
        Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Group(footer = "本应用不提供任何影视内容，内容均来自你添加的源。") {
        OptionRow("当前配置", value = "r${cfg.effectiveRevision} · ${c.sources.builtInSources.size} 个源")
        OptionRow("内置配置", value = "r${c.bakedConfig.effectiveRevision} · ${c.bakedConfig.sources.size} 个源")
    }
}

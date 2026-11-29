package com.vplayer.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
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
    Group("配置同步") {
        OptionRow(
            "立即同步配置",
            "管理员在后台「仅保存」后，手机约 1 分钟内自动同步（启动时 / 首页下拉刷新），不用更新 App\n" + ConfigSyncUi.line(info, System.currentTimeMillis()),
            value = if (info.running) "同步中…" else "r${info.revision}",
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
    Group("DNS 加速（DoH）") {
        OptionRow("DNS 加速", "默认关闭。开启后系统 DNS 解析失败时，改用 DNS-over-HTTPS 再解析一次（只影响域名解析，源本身仍需能直连）") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DohMode.entries.forEach { m ->
                    Text(m.label, fontSize = 12.sp, color = if (m.id == s.dohMode) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { scope.launch { c.settings.setDohMode(m.id) } }.padding(2.dp))
                }
            }
        }
    }
    ConfigSyncGroup()
    Group("在线更新（大陆网络）") {
        val baked = Mirrors.normDomain(c.config.mirror)
        OptionRow(
            "自有加速域名",
            "你自己的 Cloudflare Worker 域名（如 https://gh.example.com），更新最先走它" +
                if (baked.isNotEmpty()) "；内置：$baked" else "",
            value = Mirrors.normDomain(s.mirrorDomain).ifEmpty { if (baked.isNotEmpty()) "用内置" else "未设置" },
            onClick = {
                onEdit("自有加速域名", s.mirrorDomain, "填 https:// 开头的域名，不要带路径。部署方法见 README「用自己的域名加速」。留空 = 只用内置值 / 免域名镜像") { v ->
                    if (v.isNotEmpty() && Mirrors.normDomain(v).isEmpty()) Toast.makeText(ctx, "格式不对，需要 https:// 开头", Toast.LENGTH_SHORT).show()
                    else scope.launch { c.settings.setMirrorDomain(Mirrors.normDomain(v)) }
                }
            },
        )
        OptionRow(
            "GitHub 加速前缀",
            "可选，第三方代理（如 https://ghproxy.example/），只在其它路线都失败时最后尝试；第三方服务由你自行选择、自担风险，安装包仍强制校验 md5",
            value = Mirrors.normPrefix(s.ghProxyPrefix).ifEmpty { "未设置" },
            onClick = {
                onEdit("GitHub 加速前缀", s.ghProxyPrefix, "形如 https://ghproxy.example/ ，App 会把 GitHub 地址拼在后面。留空 = 不使用") { v ->
                    if (v.isNotEmpty() && Mirrors.normPrefix(v).isEmpty()) Toast.makeText(ctx, "格式不对，需要 https:// 开头", Toast.LENGTH_SHORT).show()
                    else scope.launch { c.settings.setGhProxyPrefix(v) }
                }
            },
        )
        var showList by remember { mutableStateOf(false) }
        OptionRow("更新检查顺序", if (showList) c.updates.urls().mapIndexed { i, u -> "${i + 1}. $u" }.joinToString("\n") else "点击查看 update.json 的尝试顺序（上次成功的排第一）",
            onClick = { showList = !showList })
        OptionRow("立即检查更新", "依次尝试上面的地址，每个连接超时 4 秒\n" + UpdateUi.lastCheckLine(s.lastUpdateCheck, s.lastGoodUpdateUrl), value = "v${BuildConfig.VERSION_NAME}", onClick = {
            scope.launch {
                Toast.makeText(ctx, "正在检查更新…", Toast.LENGTH_SHORT).show()
                c.updates.check(manual = true)
            }
        })
        OptionRow("手动指定更新地址", s.updateUrlOverride.ifEmpty { "未设置（使用上面的顺序）" }, onClick = {
            onEdit("更新地址（update.json）", s.updateUrlOverride, "一般不需要填；填了会排在最前") { v -> scope.launch { c.settings.setUpdateUrl(v) } }
        })
    }
    Text("说明：启动时不会等待 GitHub；更新检查在后台进行，连不上会自动跳过。源和解析接口的请求不经过 GitHub、也不依赖任何 Google 服务。",
        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
}

@Composable
fun GeneralSection(s: AppSettings) {
    val c = container()
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    Group("通用") {
        OptionRow("主题") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("跟随系统", "深色", "浅色").forEachIndexed { i, t ->
                    Text(t, fontSize = 12.sp, color = if (i == s.theme) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { scope.launch { c.settings.setTheme(i) } }.padding(2.dp))
                }
            }
        }
        OptionRow("应用锁", "在「我的」页设置 4 位密码", value = if (s.appLock) "已开启" else "未开启")
        OptionRow("清除缓存", "清除接口与图片缓存（不影响下载与历史）", onClick = {
            scope.launch {
                c.cms.clearCache()
                ctx.cacheDir.resolve("img").deleteRecursively()
                Toast.makeText(ctx, "已清除", Toast.LENGTH_SHORT).show()
            }
        })
        OptionRow("导出日志", "崩溃记录与播放 / 解析 / 网络错误日志（错误「详情」也在里面），只保存在本机", onClick = {
            runCatching { ctx.startActivity(CrashLog.export(ctx)) }
                .onFailure { Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show() }
        })
    }
}

@Composable
fun AboutSection() {
    val c = container()
    Group("关于") {
        OptionRow("版本", value = "v${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
        val cfg by c.remoteConfig.config.collectAsStateWithLifecycle()
        OptionRow("当前配置", value = "r${cfg.effectiveRevision} · 源 ${c.sources.builtInSources.size} 个")
        OptionRow("内置配置（离线兜底）", value = "r${c.bakedConfig.effectiveRevision} · 源 ${c.bakedConfig.sources.size} 个")
        OptionRow("说明", "本 App 不提供任何影视内容，所有内容来自你添加的苹果CMS 源；请遵守当地法律法规")
    }
}

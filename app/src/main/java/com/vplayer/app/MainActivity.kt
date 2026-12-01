package com.vplayer.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.vplayer.app.ui.nav.AppNav
import com.vplayer.app.ui.theme.Accent
import com.vplayer.app.ui.theme.AppTheme
import com.vplayer.app.update.UpdateDialogHost
import com.vplayer.app.update.UpdateNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    /** 第一次 onStart 由首帧后 2 秒的检查负责；之后每次回到前台再按 24 小时规则检查 */
    private var firstStart = true

    override fun onCreate(savedInstanceState: Bundle?) {
        // 启动画面一直保持到设置（应用锁状态）读出来为止，避免开启应用锁时先闪一下首页
        val c = (application as App).container
        installSplashScreen().setKeepOnScreenCondition { !c.settings.loaded.value }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            val s by c.settings.state.collectAsStateWithLifecycle()
            val loaded by c.settings.loaded.collectAsStateWithLifecycle()
            AppTheme(s.theme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    var unlocked by rememberSaveable { mutableStateOf(false) }
                    if (!loaded) {
                        // 设置还没读出来：什么都不画（启动画面盖着），绝不先渲染首页
                        Box(Modifier.fillMaxSize())
                    } else if (s.appLock && s.appLockPin.length == 4 && !unlocked) {
                        LockScreen(s.appLockPin) { unlocked = true }
                    } else {
                        AppNav()
                        UpdateDialogHost(c.updates) { msg -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
                    }
                }
            }
            // 首帧之后的非关键任务：延迟执行，绝不阻塞启动
            LaunchedEffect(Unit) {
                delay(3000)
                lifecycleScope.launch(Dispatchers.IO) { runCatching { c.health.checkAll(force = false) } }
                delay(2000)
                lifecycleScope.launch(Dispatchers.IO) { runCatching { c.updates.check(manual = false) } }
                // v1.4.1 轻量后台测速：距上次满 6 小时才测（4 个并发、每个源只下 256KB），首帧 8 秒后才开始，不影响启动
                delay(3000)
                c.appScope.launch(Dispatchers.IO) { runCatching { c.speedTest.maybeBackground() } }
            }
        }
        handleIntent(intent)
        // v1.4.1 远程配置的 revision 变了：提示一下（界面已经自动用上新配置）
        lifecycleScope.launch {
            repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                c.remoteConfig.changes.collect { rev -> Toast.makeText(this@MainActivity, "配置已更新（r$rev）", Toast.LENGTH_SHORT).show() }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            window.decorView.postDelayed({ notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }, 4000)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** 点「下载完成，点击安装」通知 */
    private fun handleIntent(i: Intent?) {
        if (i?.action == UpdateNotifier.ACTION_INSTALL) {
            i.action = Intent.ACTION_MAIN
            (application as App).container.updates.installReady()
        }
    }

    override fun onStart() {
        super.onStart()
        if (firstStart) { firstStart = false; return }
        // 回到前台：距上次成功检查超过 24 小时就再查一次（UpdatePolicy.shouldAutoCheck）
        val c = (application as App).container
        lifecycleScope.launch(Dispatchers.IO) { runCatching { c.updates.check(manual = false) } }
        // v1.4.1 回到前台也同步一次配置（同样 10 分钟节流）
        c.appScope.launch(Dispatchers.IO) { runCatching { c.remoteConfig.sync(force = false) } }
    }

    override fun onResume() {
        super.onResume()
        // 从「允许安装未知应用」设置页回来：已允许就自动继续安装
        (application as App).container.updates.onResume()
    }
}

@androidx.compose.runtime.Composable
private fun LockScreen(pin: String, onUnlock: () -> Unit) {
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(input) {
        if (input.length == 4) {
            if (input == pin) onUnlock() else { error = true; delay(400); input = "" }
        }
    }
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        com.vplayer.app.ui.components.AppIcon(64.dp)
        Text(if (error) "密码错误" else "输入密码", style = MaterialTheme.typography.titleLarge,
            color = if (error) com.vplayer.app.ui.theme.Bad else MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(top = 24.dp))
        Row(Modifier.padding(vertical = 28.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(4) { i ->
                Box(Modifier.size(12.dp).background(if (i < input.length) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape))
            }
        }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "del")
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                row.forEach { k ->
                    Box(
                        Modifier.size(72.dp).clip(CircleShape)
                            .background(if (k.isNotEmpty() && k != "del") MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                            .clickable(enabled = k.isNotEmpty()) {
                                error = false
                                when (k) {
                                    "del" -> input = input.dropLast(1)
                                    else -> if (input.length < 4) input += k
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (k == "del") androidx.compose.material3.Icon(
                            androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Backspace, "删除", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        else Text(k, fontSize = 26.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
        }
    }
}

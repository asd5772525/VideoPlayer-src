package com.vplayer.app.ui.book

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.vplayer.app.App
import kotlinx.coroutines.launch

/**
 * v1.6 「用其它应用打开 / 分享」TXT、EPUB、漫画压缩包 → 导入书架，导入完成直接打开阅读。
 * 没有界面（透明主题），导入时弹一个提示。
 */
class BookImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = urisOf(intent)
        if (uris.isEmpty()) { finish(); return }
        Toast.makeText(this, "正在导入到书架", Toast.LENGTH_SHORT).show()
        val repo = (application as App).container.books.repo
        lifecycleScope.launch {
            var last: String? = null
            var fail: String? = null
            for (u in uris) runCatching { repo.importUri(u) }.onSuccess { last = it.id }.onFailure { fail = it.message }
            Toast.makeText(this@BookImportActivity, if (fail == null) "已导入书架" else "导入失败：$fail", Toast.LENGTH_LONG).show()
            last?.let { ReaderActivity.start(this@BookImportActivity, it) }
            finish()
        }
    }

    private fun urisOf(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_VIEW -> listOfNotNull(i.data)
        Intent.ACTION_SEND -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else @Suppress("DEPRECATION") i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()
        else -> emptyList()
    }
}

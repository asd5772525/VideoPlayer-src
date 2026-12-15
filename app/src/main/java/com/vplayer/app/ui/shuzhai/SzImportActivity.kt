package com.vplayer.app.ui.shuzhai

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.vplayer.app.App
import kotlinx.coroutines.launch

/** 用其它应用打开 / 分享 TXT、EPUB → 导入书斋 */
class SzImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = ArrayList<Uri>()
        intent?.data?.let { uris += it }
        @Suppress("DEPRECATION")
        when (intent?.action) {
            Intent.ACTION_SEND -> (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
        }
        if (uris.isEmpty()) { finish(); return }
        val sz = (application as App).container.shuzhai
        lifecycleScope.launch {
            var ok = 0; var last: String? = null; var err: String? = null
            for (u in uris.distinct()) runCatching {
                val name = queryName(this@SzImportActivity, u)
                contentResolver.openInputStream(u)?.let { last = sz.import(name, it).id; ok++ }
            }.onFailure { err = it.message }
            Toast.makeText(this@SzImportActivity, if (ok > 0) "已导入书斋 $ok 本" else "导入失败：${err ?: "打不开文件"}", Toast.LENGTH_SHORT).show()
            if (ok == 1 && last != null) SzReaderActivity.start(this@SzImportActivity, last!!)
            finish()
        }
    }
}

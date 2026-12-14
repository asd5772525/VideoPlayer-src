package com.vplayer.app.book.local

import java.io.File
import java.util.zip.ZipFile

data class ComicChapter(val title: String, val prefix: String, val images: List<String>)

/**
 * v1.6 漫画 .zip / .cbz：按文件夹分章（下载器输出的「书名/章节/001.jpg」格式），没有文件夹就是一章；
 * 文件名按自然顺序排（2 < 10）。忽略 __MACOSX 和以点开头的文件。
 */
object ComicZip {
    private val IMG = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic")

    fun isImage(name: String) = name.substringAfterLast('.', "").lowercase() in IMG

    fun entries(zip: ZipFile): List<String> = zip.entries().asSequence()
        .filter { !it.isDirectory }
        .map { it.name.replace('\\', '/') }
        .filter { n -> isImage(n) && !n.startsWith("__MACOSX/") && n.split('/').none { it.startsWith(".") } }
        .toList()

    fun chapters(file: File): List<ComicChapter> = ZipFile(file).use { chapters(entries(it)) }

    fun chapters(names: List<String>): List<ComicChapter> {
        if (names.isEmpty()) return emptyList()
        // 去掉所有文件共同的前缀目录（「书名/」）
        val dirs = names.map { it.substringBeforeLast('/', "") }
        var common = dirs.first()
        for (d in dirs) while (common.isNotEmpty() && d != common && !d.startsWith("$common/")) common = common.substringBeforeLast('/', "")
        val strip = if (common.isEmpty()) 0 else common.length + 1
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (n in names) {
            val rest = n.substring(strip)
            val key = rest.substringBeforeLast('/', "")
            groups.getOrPut(key) { ArrayList() } += n
        }
        val cmp = NaturalOrder
        return groups.entries.sortedWith { a, b -> cmp.compare(a.key, b.key) }.map { (k, v) ->
            val title = if (k.isEmpty()) (if (common.isEmpty()) "全部" else common.substringAfterLast('/')) else k.replace('/', ' ')
            ComicChapter(title, if (common.isEmpty()) k else "$common/$k".trimEnd('/'), v.sortedWith(cmp))
        }
    }
}

/** 自然排序：数字段按数值比较（第2话 < 第10话），其它按字符（不区分大小写） */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]; val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ie = i; while (ie < a.length && a[ie].isDigit()) ie++
                var je = j; while (je < b.length && b[je].isDigit()) je++
                val na = a.substring(i, ie).trimStart('0'); val nb = b.substring(j, je).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                val z = (ie - i) - (je - j)
                if (z != 0) return z
                i = ie; j = je
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++; j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

package com.vplayer.app.data.cms

import com.vplayer.app.data.model.Source

/**
 * v1.4 默认用最快的源（纯逻辑）：
 * - 用户在首页选过源（固定） → 用它
 * - 否则：本次启动已选定的自动源（同一次运行里不来回跳） → 测速最快且可用的源 → 配置里的默认源 → 第一个
 * - 已选定的自动源后来测速失败了，重新选
 */
object SourcePick {
    fun choose(items: List<SourceItem>, pinnedId: String, stickyId: String?): Source? {
        if (items.isEmpty()) return null
        items.firstOrNull { it.source.id == pinnedId && pinnedId.isNotEmpty() }?.let { return it.source }
        stickyId?.let { id -> items.firstOrNull { it.source.id == id && (!it.tested || it.ok) }?.let { return it.source } }
        return fastest(items)
            ?: items.firstOrNull { it.source.isDefault && (!it.tested || it.ok) }?.source
            ?: items.firstOrNull { !it.tested || it.ok }?.source
            ?: items.first().source
    }

    fun fastest(items: List<SourceItem>): Source? = items.filter { it.ok }.minByOrNull { it.latencyMs }?.source

    fun isPinned(pinnedId: String, items: List<SourceItem>) = pinnedId.isNotEmpty() && items.any { it.source.id == pinnedId }
}

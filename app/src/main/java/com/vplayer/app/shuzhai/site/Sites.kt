package com.vplayer.app.shuzhai.site

import java.net.URI

/** 所有内置站点 */
object Sites {
    val novel: List<Site> = listOf(Quanben, Shuyy, Fxnzw, Piaotian, Shucheng51, Luoxia, Kanunu)
    val comic: List<Site> = listOf(QQ, DM5, KKK, Baozi, Dongman, SF, Kanman)
    val gallery: List<GallerySite> = listOf(Meirentu, Lacecat, Junmeitu, Emonl)
    val all: List<Site> = novel + comic + gallery
    private val byId = all.associateBy { it.id }

    fun get(id: String): Site = byId[id] ?: throw IllegalArgumentException("未知站点：$id")
    fun find(id: String): Site? = byId[id]

    /** 粘贴的作品网址 → 站点 */
    fun forUrl(u: String): Site? {
        val host = runCatching { URI(u.trim()).host }.getOrNull().orEmpty().removePrefix("www.").removePrefix("m.")
        for (s in all) {
            val h = URI(s.base).host.removePrefix("www.")
            if (host.isNotEmpty() && (host == h || host.endsWith(".$h") || h.endsWith(".$host")) && s.idFromUrl(u) != null) return s
        }
        return all.firstOrNull { it.idFromUrl(u) != null }
    }
}

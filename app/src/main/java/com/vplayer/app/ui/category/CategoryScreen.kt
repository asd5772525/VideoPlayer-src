package com.vplayer.app.ui.category

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.paging.filter
import androidx.paging.map
import com.vplayer.app.util.CategoryFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import com.vplayer.app.ui.components.EmptyBox
import com.vplayer.app.ui.components.appViewModel
import com.vplayer.app.ui.home.HomeViewModel
import com.vplayer.app.ui.home.pagingItems
import com.vplayer.app.ui.theme.Accent

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text, fontSize = 12.sp,
        color = if (selected) Accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
        modifier = Modifier
            .then(if (selected) Modifier.border(1.dp, Accent, RoundedCornerShape(14.dp)) else Modifier)
            .background(if (selected) Accent.copy(alpha = 0.13f) else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
    )
}

/** 已加载内容里出现过的 年份 / 地区（筛选 chip 用，只在源返回这些字段时出现） */
private class Facets {
    val vods = MutableStateFlow<Map<String, Vod>>(emptyMap())
    fun record(v: Vod) { if (v.year.isNotBlank() || v.area.isNotBlank()) vods.update { if (v.id in it) it else it + (v.id to v) } }
}

@Composable
fun CategoryScreen(onOpen: (Source, Vod) -> Unit) {
    val vm = appViewModel(key = "category") { HomeViewModel(it) }
    val source by vm.current.collectAsStateWithLifecycle()
    val cats by vm.categories.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    var sel by rememberSaveable { mutableIntStateOf(-1) }
    var year by rememberSaveable { mutableStateOf<String?>(null) }
    var area by rememberSaveable { mutableStateOf<String?>(null) }
    val posterMenu = com.vplayer.app.ui.components.rememberPosterMenu()
    com.vplayer.app.ui.components.PosterMenuHost(posterMenu)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text("分类", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 10.dp))
        val s = source ?: run { EmptyBox("还没有可用的数据源"); return@Column }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            item { Chip("全部", sel == -1) { sel = -1; year = null; area = null } }
            itemsIndexed(cats) { i, c -> Chip(c.name, sel == i) { sel = i; year = null; area = null } }
        }
        val typeId = cats.getOrNull(sel)?.id
        val facets = remember(s.id, typeId) { Facets() }
        val seen by facets.vods.collectAsStateWithLifecycle()
        val base = vm.pager(s, typeId)
        val flow = remember(base, year, area) {
            base.map { pd -> pd.map { v -> facets.record(v); v }.filter { CategoryFilter.matches(it, year, area) } }
        }
        val items = flow.collectAsLazyPagingItems()
        val snap by androidx.compose.runtime.produceState<com.vplayer.app.data.cms.PageSnapshot?>(null, s.id, typeId) { value = vm.snapshot(s.id, typeId) }
        // 苹果CMS 没有标准的年份 / 地区筛选参数：只在已加载的页面里本地筛选，源没返回这些字段就不显示
        val years = remember(seen) { CategoryFilter.years(seen.values) }
        val areas = remember(seen) { CategoryFilter.areas(seen.values) }
        if (years.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            item { Chip("全部年份", year == null) { year = null } }
            items(years) { y -> Chip(y, year == y) { year = if (year == y) null else y } }
        }
        if (areas.size > 1) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            item { Chip("全部地区", area == null) { area = null } }
            items(areas) { a -> Chip(a, area == a) { area = if (area == a) null else a } }
        }
        if (year != null || area != null) Text(
            "只在已加载的 ${seen.size} 部里筛选（源接口不支持按年份 / 地区查询）；结果少时清除筛选、往下滑多加载几页再试",
            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 6.dp),
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            pagingItems(items, onOpen = { onOpen(s, it) }, onVisible = { vm.prefetch(s, it) },
                onSwitch = if (sources.size > 1) ({ vm.switchToNextSource() }) else null,
                onLongPress = { v -> vm.prefetch(s, v); posterMenu.show(com.vplayer.app.ui.components.PosterTarget(s.id, v.id, v.name, v.pic, v.year, v)) },
                snapshot = if (year == null && area == null) snap?.list else null)
        }
    }
}

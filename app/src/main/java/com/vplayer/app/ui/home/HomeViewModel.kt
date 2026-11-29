package com.vplayer.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.vplayer.app.AppContainer
import com.vplayer.app.data.cms.SourceItem
import com.vplayer.app.data.cms.vodPager
import com.vplayer.app.data.config.Notice
import com.vplayer.app.data.db.HistoryEntity
import com.vplayer.app.data.model.Category
import com.vplayer.app.data.model.Source
import com.vplayer.app.data.model.Vod
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vplayer.app.data.cms.PageSnapshot
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.vplayer.app.util.AppLog
import com.vplayer.app.util.ErrorMapper
import com.vplayer.app.util.FriendlyError

data class HomeFeed(val loading: Boolean = true, val banner: List<Vod> = emptyList(), val error: FriendlyError? = null)

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(val c: AppContainer) : ViewModel() {
    val sources: StateFlow<List<SourceItem>> = c.sources.sources
    val current: StateFlow<Source?> = c.sources.current
    val healthRunning = c.health.running
    private val refresh = MutableStateFlow(0)

    private val sourceAndRefresh = combine(current.map { it }.distinctUntilChanged(), refresh) { s, r -> s to r }

    val categories: StateFlow<List<Category>> = current.flatMapLatest { s ->
        if (s == null) flowOf(emptyList()) else c.cms.categories(s).catch { emit(emptyList()) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** v1.4 后台刷新中（已经先显示了缓存 / 快照）：顶部显示一条细进度条 */
    private val _revalidating = MutableStateFlow(false)
    val revalidating: StateFlow<Boolean> = _revalidating

    /** v1.4 上一次的首页快照：还不知道当前源 / 网络还没回来时先画它 */
    private val _lastSnapshot = MutableStateFlow<PageSnapshot?>(null)
    val lastSnapshot: StateFlow<PageSnapshot?> = _lastSnapshot

    init {
        viewModelScope.launch(Dispatchers.IO) { if (_lastSnapshot.value == null) _lastSnapshot.value = c.snapshots.readLast() }
    }

    /** 某个源 / 分类的快照（IO 线程读文件） */
    suspend fun snapshot(sourceId: String, typeId: String?): PageSnapshot? =
        withContext(Dispatchers.IO) { c.snapshots.read(sourceId, typeId ?: "") }

    val feed: StateFlow<HomeFeed> = sourceAndRefresh.flatMapLatest { (s, _) ->
        if (s == null) flowOf(HomeFeed(loading = false))
        else c.cms.pageFlow(s, 1)
            .map { HomeFeed(loading = false, banner = it.list.filter { v -> v.pic.isNotBlank() }.take(6)) }
            .onStart { _revalidating.value = true; emit(HomeFeed(loading = true)) }
            .onCompletion { _revalidating.value = false }
            .catch {
                AppLog.w("home", "首页加载失败「${s.name}」：${ErrorMapper.describe(it)}")
                emit(HomeFeed(loading = false, error = ErrorMapper.map(it)))
            }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeFeed())

    val continueWatching: StateFlow<List<HistoryEntity>> = c.db.playbackDao().observeHistoryList(20)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // v1.4.1：公告跟着远程配置实时变化
    val notice: StateFlow<Notice?> = combine(c.settings.state, c.remoteConfig.config) { s, cfg ->
        val n = cfg.notice
        if (n.enabled && n.text.isNotBlank() && s.dismissedNotice != n.id + n.text.hashCode()) n else null
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val pagers = mutableMapOf<String, Flow<PagingData<Vod>>>()

    /** 每个 (源, 分类) 一个缓存的 Pager；typeId=null 表示“最新” */
    fun pager(source: Source, typeId: String?): Flow<PagingData<Vod>> =
        pagers.getOrPut("${source.id}|$typeId|${refresh.value}") {
            vodPager(c.cms, source, typeId, null, c.appScope) { list ->
                val cats = categories.value
                c.appScope.launch(Dispatchers.IO) {
                    val snap = c.snapshots.write(source.id, source.name, typeId ?: "", list, cats)
                    if (typeId == null && snap != null) _lastSnapshot.value = snap
                }
            }.cachedIn(viewModelScope)
        }

    fun selectSource(id: String) = viewModelScope.launch { c.sources.select(id) }

    /** 用户没有固定源：首页显示「自动 · 最快」 */
    val autoPicked: StateFlow<Boolean> = c.sources.autoPicked
    val settingsLoaded = c.settings.loaded

    /** 「换个源」：切到测速排序里当前源的下一个（排在后面的都是更慢 / 失败的，循环一圈） */
    fun switchToNextSource() {
        val list = sources.value
        if (list.size < 2) return
        val i = list.indexOfFirst { it.source.id == current.value?.id }
        selectSource(list[(i + 1).mod(list.size)].source.id)
    }

    fun refresh() {
        refresh.value++
        viewModelScope.launch { c.health.checkAll(force = true) }
        // v1.4.1 下拉刷新同时同步一次配置（不受 10 分钟节流限制；有新配置时弹「配置已更新」）
        c.appScope.launch { runCatching { c.remoteConfig.sync(force = true) } }
    }

    fun prefetch(source: Source, vod: Vod) = c.cms.prefetch(source, vod.id)

    fun dismissNotice(n: Notice) = viewModelScope.launch { c.settings.setDismissedNotice(n.id + n.text.hashCode()) }
}

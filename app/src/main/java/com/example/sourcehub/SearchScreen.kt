package com.example.sourcehub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 搜索/详情之间的共享会话，切换页面（重建组合）时结果不丢。 */
internal object SearchSession {
    var query by mutableStateOf("")
    var onlySourceId by mutableStateOf<Long?>(null)
    var onlyCollection by mutableStateOf<String?>(null)
    // 源内容检索（书架 / 详情关联 / 单源）：结果只含源内容，不显示 BT/网盘等类型筛选行
    var contentOnly by mutableStateOf(false)
    var report by mutableStateOf<SearchReport?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var detail by mutableStateOf<ResourceItem?>(null)
    var requestSeq by mutableIntStateOf(0)
    var finishedSeq by mutableIntStateOf(-1)
    var searchedCount by mutableIntStateOf(0)
    var totalCount by mutableIntStateOf(0)

    fun launch(
        query: String,
        onlySourceId: Long? = null,
        onlyCollection: String? = null,
        contentOnly: Boolean = false
    ) {
        this.query = query.trim()
        this.onlySourceId = onlySourceId
        this.onlyCollection = onlyCollection
        this.contentOnly = contentOnly
        this.error = null
        this.searchedCount = 0
        this.totalCount = 0
        if (this.query.isBlank()) {
            this.report = null
            this.loading = false
            this.requestSeq++
        } else {
            this.requestSeq++
        }
    }
}

private fun linkTypeColor(type: LinkType): Color = when (type) {
    LinkType.MAGNET -> Color(0xFF2F6BD8)
    LinkType.TORRENT -> Color(0xFF6A4BD8)
    LinkType.HTTP -> Color(0xFF2E9E8F)
    LinkType.CLOUD -> Color(0xFFD9822B)
    LinkType.PAGE -> Color(0xFF6B7686)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(
    onBack: () -> Unit,
    onMenu: () -> Unit,
    onOpenDetail: (ResourceItem) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val sources = remember { loadSources(prefs) }
    val scopeName = remember(SearchSession.onlySourceId, SearchSession.onlyCollection, sources) {
        SearchSession.onlyCollection
            ?: sources.firstOrNull { it.id == SearchSession.onlySourceId }?.name
    }
    var queryInput by remember { mutableStateOf(SearchSession.query) }
    var selectedType by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(SearchSession.requestSeq) {
        val q = SearchSession.query
        val seq = SearchSession.requestSeq
        if (q.isBlank()) {
            SearchSession.report = null
            SearchSession.loading = false
            return@LaunchedEffect
        }
        // 这次请求已有结果（例如从详情页返回）：直接复用，不再重复搜索
        if (seq == SearchSession.finishedSeq && SearchSession.report != null) {
            SearchSession.loading = false
            return@LaunchedEffect
        }
        SearchSession.loading = true
        SearchSession.error = null
        SearchSession.searchedCount = 0
        SearchSession.totalCount = 0
        try {
            val report = SearchEngine.search(
                query = q,
                sources = sources,
                timeoutMs = netTimeoutMs(prefs),
                concurrency = netConcurrency(prefs),
                onlySourceId = SearchSession.onlySourceId,
                onlyCollection = SearchSession.onlyCollection,
                onProgress = { done, total ->
                    if (seq == SearchSession.requestSeq) {
                        SearchSession.searchedCount = done
                        SearchSession.totalCount = total
                    }
                }
            )
            if (seq == SearchSession.requestSeq) {
                SearchSession.report = report
                SearchSession.finishedSeq = seq
            }
        } catch (t: Throwable) {
            // 新一轮搜索开始会让旧协程被取消：取消不是错误，不能把「搜索出错」写到界面上
            if (t is kotlinx.coroutines.CancellationException) throw t
            if (seq == SearchSession.requestSeq) SearchSession.error = describeNetworkError(t)
        }
        if (seq == SearchSession.requestSeq) SearchSession.loading = false
    }

    val report = SearchSession.report
    val typeFilters = LinkType.entries.map { it.label }
    // 单源 / 合集范围检索，或书架等源内容检索时只保留搜索框，不显示类型筛选行
    val scoped = SearchSession.onlyCollection != null ||
        SearchSession.onlySourceId != null ||
        SearchSession.contentOnly
    val visible = remember(report, selectedType) {
        val list = report?.items.orEmpty()
        if (selectedType == null) list else list.filter { item ->
            item.links.any { it.type.label == selectedType }
        }
    }
    // 按书源站点分组（保持首次出现顺序）
    val grouped = remember(visible) {
        visible.groupBy { it.sourceName }.map { (name, list) -> name to list }
    }
    // 每个站点默认只展示前 4 条，其余折叠；新一次搜索报告回来后重置展开状态
    var expandedGroups by remember(report) { mutableStateOf(setOf<String>()) }
    val statusByName = remember(report) {
        report?.statuses.orEmpty().associateBy { it.sourceName }
    }

    HubScreen(
        title = if (scopeName != null) "搜索 · $scopeName" else "聚合搜索",
        onMenu = onMenu,
        onBack = onBack,
        showChips = !scoped,
        showSearchIcon = false,
        searchOpen = true,
        onToggleSearch = {},
        onCollapseSearch = {},
        searchPlaceholder = "输入关键词，搜索${if (scopeName != null) "该来源" else "全部已启用来源"}",
        queryInput = queryInput,
        onQueryInputChange = { queryInput = it },
        onSubmitSearch = {
            SearchSession.launch(
                queryInput,
                SearchSession.onlySourceId,
                SearchSession.onlyCollection,
                SearchSession.contentOnly
            )
        },
        onClearQuery = {
            queryInput = ""
            SearchSession.launch(
                "",
                SearchSession.onlySourceId,
                SearchSession.onlyCollection,
                SearchSession.contentOnly
            )
        },
        chips = {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedType == null,
                    onClick = { selectedType = null },
                    label = { Text("全部类型") },
                    shape = RectangleShape
                )
                typeFilters.forEach { label ->
                    FilterChip(
                        selected = selectedType == label,
                        onClick = { selectedType = if (selectedType == label) null else label },
                        label = { Text(label) },
                        shape = RectangleShape
                    )
                }
            }
        }
    ) { headerVisibleDp, headerScroll ->
        Box(Modifier.fillMaxSize().nestedScroll(headerScroll.connection)) {
            when {
                SearchSession.loading -> {
                    val done = SearchSession.searchedCount
                    val total = SearchSession.totalCount
                    Column(
                        Modifier.fillMaxSize().padding(top = headerVisibleDp + 48.dp, start = 24.dp, end = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = ShelfBarBlue)
                        Spacer(Modifier.height(14.dp))
                        Text("正在并发搜索${if (scopeName != null) "「$scopeName」" else "已启用的来源"}…", color = TextMuted)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "已搜索 $done / 全部 $total",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (total > 0) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { (done.toFloat() / total).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth(),
                                color = ShelfBarBlue
                            )
                        }
                    }
                }
                SearchSession.error != null -> {
                    Column(
                        Modifier.fillMaxSize().padding(top = headerVisibleDp + 48.dp, start = 24.dp, end = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("搜索出错", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(SearchSession.error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                SearchSession.query.isBlank() -> {
                    Column(
                        Modifier.fillMaxSize().padding(top = headerVisibleDp + 48.dp, start = 24.dp, end = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("输入关键词后点击搜索", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "会在已启用的来源里并发检索，结果按做种数排序并自动去重。",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted
                        )
                    }
                }
                report == null || report.items.isEmpty() -> {
                    Column(
                        Modifier.fillMaxSize().padding(top = headerVisibleDp + 48.dp, start = 24.dp, end = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("没有找到结果", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        val failed = report?.statuses?.filter { it.error != null }.orEmpty()
                        Text(
                            if (failed.isEmpty()) "换个关键词，或在「源」页添加更多可用来源。"
                            else "来源状态：" + failed.joinToString("；") { "${it.sourceName}（${it.error}）" },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        state = rememberLazyListState(),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            top = headerVisibleDp + 12.dp,
                            start = 12.dp,
                            end = 12.dp,
                            bottom = 24.dp
                        ),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item(key = "summary") {
                            SearchSummary(report = report, visibleCount = visible.size)
                        }
                        if (visible.isEmpty()) {
                            item(key = "empty-filter") {
                                Text(
                                    "当前类型下没有结果，换个类型试试。",
                                    color = TextMuted,
                                    modifier = Modifier.padding(vertical = 24.dp)
                                )
                            }
                        }
                        grouped.forEach { (name, list) ->
                            val expanded = name in expandedGroups
                            val shown = if (expanded || list.size <= 4) list else list.take(4)
                            item(key = "group-$name") {
                                SourceGroupHeader(name = name, count = list.size, status = statusByName[name])
                            }
                            items(shown, key = { it.uid }) { item ->
                                ResourceCard(item = item) {
                                    SearchSession.detail = item
                                    onOpenDetail(item)
                                }
                            }
                            if (list.size > 4) {
                                item(key = "group-more-$name") {
                                    TextButton(
                                        onClick = {
                                            expandedGroups = if (name in expandedGroups) {
                                                expandedGroups - name
                                            } else {
                                                expandedGroups + name
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            if (name in expandedGroups) "收起" else "展开其余 ${list.size - 4} 条",
                                            color = ShelfBarBlue,
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchSummary(report: SearchReport, visibleCount: Int) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                "共 ${report.items.size} 条结果（当前显示 $visibleCount） · 用时 ${report.elapsedMs} ms",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted
            )
            Spacer(Modifier.height(4.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                report.statuses.forEach { st ->
                    val ok = st.error == null
                    Surface(color = if (ok) ChipBlueBg else Color(0xFFFDECEA), shape = RectangleShape) {
                        Text(
                            if (ok) "${st.sourceName} ${st.count} 条" else "${st.sourceName}：${st.error}",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (ok) ShelfBarBlue else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceGroupHeader(name: String, count: Int, status: SourceSearchStatus?) {
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = ShelfBarBlue,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(6.dp))
        Text("$count 条", style = MaterialTheme.typography.labelSmall, color = TextMuted)
        if (status?.error != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                status.error,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResourceCard(item: ResourceItem, onClick: () -> Unit) {    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                if (item.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = item.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.width(56.dp).height(76.dp).background(ChipBlueBg)
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        item.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        buildString {
                            append(item.sourceName)
                            if (item.author.isNotBlank()) append(" · ${item.author}")
                            if (item.sizeText.isNotBlank()) append(" · ${item.sizeText}")
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                    if (item.seeders > 0 || item.peers > 0) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "做种 ${item.seeders} · 下载 ${item.peers}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF2E7D32)
                        )
                    }
                }
            }
            if (item.description.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    item.description,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted
                )
            }
            if (item.links.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item.links.forEach { link ->
                        Surface(color = linkTypeColor(link.type).copy(alpha = 0.12f), shape = RectangleShape) {
                            Text(
                                link.label.ifBlank { link.type.label },
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = linkTypeColor(link.type)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ResourceDetailScreen(
    onBack: () -> Unit,
    onMenu: () -> Unit,
    onSearchRelated: (String) -> Unit,
    onOpenReader: () -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val item = SearchSession.detail
    if (item == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val bookSource = remember(item.sourceId) {
        loadSources(prefs).firstOrNull { it.id == item.sourceId && it.isLegado }
    }
    var shelfBooks by remember { mutableStateOf(loadShelf(prefs)) }
    val inShelf = shelfBooks.any { it.sourceId == item.sourceId && it.title == item.title }
    val scope = rememberCoroutineScope()
    var bookOpening by remember(item.sourceId, item.tocUrl, item.pageUrl) { mutableStateOf(false) }
    var bookOpenMessage by remember(item.sourceId, item.tocUrl, item.pageUrl) { mutableStateOf<String?>(null) }

    // 书源里的书一律在本应用内打开：先加载目录，再直接进入正文阅读页，不调用浏览器。
    fun openBookInApp() {
        val s = bookSource ?: return
        if (bookOpening) return
        bookOpening = true
        bookOpenMessage = "正在加载目录…"
        scope.launch {
            try {
                val chapters = withContext(Dispatchers.IO) {
                    LegadoService.loadToc(s, item.tocUrl.ifBlank { item.pageUrl }, netTimeoutMs(prefs))
                }
                val first = chapters.firstOrNull()
                if (first == null) {
                    bookOpenMessage = "没有获取到章节，无法在应用内打开"
                } else {
                    ReaderSession.launch(s.id, item.title, first.name, first.url)
                    bookOpenMessage = null
                    bookOpening = false
                    onOpenReader()
                    return@launch
                }
            } catch (t: Throwable) {
                bookOpenMessage = "打开失败：${describeNetworkError(t)}"
            }
            bookOpening = false
        }
    }

    HubScreen(
        title = "资源详情",
        onMenu = onMenu,
        onBack = onBack,
        showChips = false,
        showSearchIcon = false,
        searchOpen = false,
        onToggleSearch = {},
        onCollapseSearch = {},
        queryInput = "",
        onQueryInputChange = {},
        onSubmitSearch = {},
        onClearQuery = {}
    ) { headerVisibleDp, _ ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = headerVisibleDp + 12.dp, bottom = 24.dp)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 标题卡片
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color.White,
                border = BorderStroke(1.dp, CardBorder),
                shape = RectangleShape
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                    if (item.coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = item.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.width(96.dp).height(132.dp).background(ChipBlueBg)
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("来源：${item.sourceName}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        if (item.category.isNotBlank()) {
                            Text("分类：${item.category}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        }
                        if (item.sizeText.isNotBlank()) {
                            Text("大小：${item.sizeText}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        }
                        if (item.seeders > 0 || item.peers > 0) {
                            Text(
                                "做种 ${item.seeders} · 下载 ${item.peers}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF2E7D32)
                            )
                        }
                        if (item.publishedAt.isNotBlank()) {
                            Text("发布：${item.publishedAt.take(19)}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        }
                        if (item.license.isNotBlank()) {
                            Text("许可：${item.license}", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                        }
                    }
                }
            }

            // 作者 / 标签（点击触发关联搜索）
            if (item.author.isNotBlank() || item.tags.isNotEmpty()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White,
                    border = BorderStroke(1.dp, CardBorder),
                    shape = RectangleShape
                ) {
                    Column(Modifier.padding(12.dp)) {
                        if (item.author.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("作者", style = MaterialTheme.typography.labelMedium, color = TextMuted)
                                Spacer(Modifier.width(8.dp))
                                AssistChip(
                                    onClick = { onSearchRelated(item.author) },
                                    label = { Text(item.author) },
                                    shape = RectangleShape
                                )
                            }
                        }
                        if (item.tags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                item.tags.forEach { tag ->
                                    AssistChip(
                                        onClick = { onSearchRelated(tag) },
                                        label = { Text("# $tag") },
                                        shape = RectangleShape
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text("点击作者或标签可自动搜索相关内容", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                    }
                }
            }

            if (item.description.isNotBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White,
                    border = BorderStroke(1.dp, CardBorder),
                    shape = RectangleShape
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("简介", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ShelfBarBlue)
                        Spacer(Modifier.height(4.dp))
                        Text(item.description, style = MaterialTheme.typography.bodyMedium, lineHeight = 22.sp)
                    }
                }
            }

            // 阅读书源：加入书架 + 目录 / 选集 / 播放 / 正文
            if (bookSource != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White,
                    border = BorderStroke(1.dp, CardBorder),
                    shape = RectangleShape
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (inShelf) "已加入书架" else "收藏到书架",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = ShelfBarBlue
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "加入后可在「书架」页快速找到这本书",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                        }
                        if (inShelf) {
                            TextButton(onClick = {
                                val next = shelfBooks.filterNot { it.sourceId == item.sourceId && it.title == item.title }
                                shelfBooks = next
                                saveShelf(prefs, next)
                            }) { Text("移出书架") }
                        } else {
                            Button(
                                onClick = {
                                    val next = shelfBooks + ShelfBook(
                                        id = System.currentTimeMillis(),
                                        title = item.title,
                                        author = item.author,
                                        coverUrl = item.coverUrl,
                                        description = item.description.substringBefore("\n最新："),
                                        sourceId = item.sourceId,
                                        sourceName = item.sourceName,
                                        bookUrl = item.pageUrl,
                                        tocUrl = item.tocUrl,
                                        bookType = bookSource.bookType,
                                        addedAt = System.currentTimeMillis()
                                    )
                                    shelfBooks = next
                                    saveShelf(prefs, next)
                                },
                                shape = RectangleShape,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) { Text("加入书架") }
                        }
                    }
                }
                LegadoBookSection(source = bookSource, item = item, onOpenReader = onOpenReader)
            }

            // 链接列表
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color.White,
                border = BorderStroke(1.dp, CardBorder),
                shape = RectangleShape
            ) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "下载 / 打开（${item.links.size}）",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = ShelfBarBlue
                        )
                        if (item.links.isNotEmpty()) {
                            TextButton(onClick = {
                                copyToClipboard(context, item.links.joinToString("\n") { it.url }, "全部链接已复制")
                            }) { Text("复制全部") }
                        }
                    }
                    if (item.links.isEmpty()) {
                        Text("该资源没有可用的获取链接。", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    }
                    item.links.forEachIndexed { index, link ->
                        if (index > 0) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(CardBorder))
                        }
                        LinkRow(
                            link = link,
                            title = item.title,
                            onCopy = { copyToClipboard(context, link.url, "链接已复制") },
                            openInAppLabel = if (bookSource != null && link.type == LinkType.PAGE) "开始阅读" else null,
                            onOpenInApp = if (bookSource != null && link.type == LinkType.PAGE) {
                                ({ openBookInApp() })
                            } else null
                        )
                    }
                }
            }

            if (item.pageUrl.isNotBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White,
                    border = BorderStroke(1.dp, CardBorder),
                    shape = RectangleShape
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text("原始页面", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = ShelfBarBlue)
                        Spacer(Modifier.height(4.dp))
                        Text(item.pageUrl, style = MaterialTheme.typography.bodySmall, color = TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            TextButton(onClick = { copyToClipboard(context, item.pageUrl) }) { Text("复制") }
                            if (bookSource == null) {
                                TextButton(onClick = { openExternalLink(context, item.pageUrl) }) { Text("在浏览器打开") }
                            } else {
                                // 书源书籍不调用浏览器，改为在应用内直接打开阅读
                                TextButton(onClick = { openBookInApp() }, enabled = !bookOpening) {
                                    Text(if (bookOpening) "正在打开…" else "在应用内阅读")
                                }
                            }
                        }
                        bookOpenMessage?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.labelSmall, color = TextMuted)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkRow(
    link: ResourceLink,
    title: String,
    onCopy: () -> Unit,
    openInAppLabel: String? = null,
    onOpenInApp: (() -> Unit)? = null
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(color = linkTypeColor(link.type), shape = RectangleShape) {
                Text(
                    link.type.label,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White
                )
            }
            if (link.label.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                Text(link.label, style = MaterialTheme.typography.labelMedium, color = TextMuted)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            link.url,
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalArrangement = Arrangement.Center
        ) {
            when (link.type) {
                LinkType.MAGNET, LinkType.TORRENT -> {
                    TextButton(onClick = onCopy) { Text("复制") }
                    Button(
                        onClick = { DownloadActions.addBt(context, link.url, title) },
                        shape = RectangleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) { Text("添加到 BT") }
                }
                LinkType.HTTP -> {
                    TextButton(onClick = onCopy) { Text("复制") }
                    if (isMediaFileName(link.url.substringBefore('?'))) {
                        TextButton(onClick = {
                            val id = DownloadActions.addHttp(context, link.url, title)
                            StreamServer.start(context)
                            openStreamPlayer(context, StreamServer.httpStreamUrl(id), link.url.substringBefore('?'))
                        }) { Text("边下边播") }
                    }
                    Button(
                        onClick = { DownloadActions.addHttp(context, link.url, title) },
                        shape = RectangleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) { Text("下载") }
                }
                LinkType.CLOUD -> {
                    TextButton(onClick = onCopy) { Text("复制") }
                    TextButton(onClick = { openExternalLink(context, link.url) }) { Text("打开") }
                    Button(
                        onClick = { DownloadActions.saveCloud(context, link.url, title) },
                        shape = RectangleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) { Text("保存到网盘") }
                }
                LinkType.PAGE -> {
                    TextButton(onClick = onCopy) { Text("复制") }
                    if (onOpenInApp != null) {
                        Button(
                            onClick = onOpenInApp,
                            shape = RectangleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) { Text(openInAppLabel ?: "打开") }
                    } else {
                        Button(
                            onClick = { openExternalLink(context, link.url) },
                            shape = RectangleShape,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) { Text("打开") }
                    }
                }
            }
        }
    }
}
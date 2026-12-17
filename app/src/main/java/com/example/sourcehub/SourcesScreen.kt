package com.example.sourcehub

import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal data class SourceItem(
    val id: Long,
    val name: String,
    val type: String,
    val address: String,
    val enabled: Boolean,
    val group: String = "",
    val collection: String = "",
    val bookType: Int = 0,
    val bookSourceJson: String = ""
) {
    val isLegado: Boolean get() = type.contains("书源") || bookSourceJson.isNotBlank()
}

private const val KEY_SOURCES = "sources_json"

internal fun loadSources(prefs: SharedPreferences): List<SourceItem> {
    val raw = prefs.getString(KEY_SOURCES, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SourceItem(
                id = o.optLong("id"),
                name = o.optString("name"),
                type = o.optString("type", "其他"),
                address = o.optString("address"),
                enabled = o.optBoolean("enabled", true),
                group = o.optString("group", ""),
                collection = o.optString("collection", ""),
                bookType = o.optInt("bookType", 0),
                bookSourceJson = o.optString("bookSourceJson", "")
            )
        }
    }.getOrDefault(emptyList())
}

internal fun saveSources(prefs: SharedPreferences, items: List<SourceItem>) {
    val arr = JSONArray()
    items.forEach { item ->
        val o = JSONObject()
            .put("id", item.id)
            .put("name", item.name)
            .put("type", item.type)
            .put("address", item.address)
            .put("enabled", item.enabled)
        if (item.group.isNotBlank()) o.put("group", item.group)
        if (item.collection.isNotBlank()) o.put("collection", item.collection)
        if (item.bookType != 0) o.put("bookType", item.bookType)
        if (item.bookSourceJson.isNotBlank()) o.put("bookSourceJson", item.bookSourceJson)
        arr.put(o)
    }
    prefs.edit().putString(KEY_SOURCES, arr.toString()).apply()
}

/** 已订阅的源仓库（合集）：保留合集本身，即使其下站点被删光也仍在源管理里可见、可重新订阅。 */
internal data class SourceSubscription(
    val name: String,
    val url: String = ""
)

private const val KEY_SUBSCRIPTIONS = "subscriptions_json"

internal fun loadSubscriptions(prefs: SharedPreferences): List<SourceSubscription> {
    val raw = prefs.getString(KEY_SUBSCRIPTIONS, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name").trim()
            if (name.isBlank()) null else SourceSubscription(name, o.optString("url", ""))
        }
    }.getOrDefault(emptyList())
}

internal fun saveSubscriptions(prefs: SharedPreferences, subs: List<SourceSubscription>) {
    val arr = JSONArray()
    subs.forEach { s ->
        arr.put(JSONObject().put("name", s.name).put("url", s.url))
    }
    prefs.edit().putString(KEY_SUBSCRIPTIONS, arr.toString()).apply()
}

/** 源可用性测试的共享状态：测试在独立作用域里跑，切换底部 Tab / 进出详情后继续并保留结果。 */
internal object SourceTestState {
    var health by mutableStateOf<Map<Long, Boolean>>(emptyMap())
    var checking by mutableStateOf(false)
    var checkedCount by mutableIntStateOf(0)
    var seq by mutableIntStateOf(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // 并发测试所有源：每个源最多重试一次，仍无响应的记为失效（名称后显示红色 ✗）
    fun start(snapshot: List<SourceItem>, timeoutMs: Int) {
        if (checking) return
        checking = true
        checkedCount = 0
        health = emptyMap()
        val mySeq = ++seq
        scope.launch {
            val semaphore = Semaphore(6)
            val results = runCatching {
                coroutineScope {
                    snapshot.map { s ->
                        async {
                            semaphore.withPermit {
                                val ok = SourceHealth.probe(s, timeoutMs)
                                if (mySeq == seq) checkedCount++
                                s.id to ok
                            }
                        }
                    }.awaitAll()
                }
            }.getOrDefault(emptyList())
            if (mySeq == seq) {
                health = results.toMap()
                checking = false
            }
        }
    }
}

@Composable
internal fun SourcesScreen(
    onMenu: () -> Unit,
    onOpenCategory: (SourceItem, LegadoCategory) -> Unit = { _, _ -> },
    bottomBar: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    var items by remember { mutableStateOf(loadSources(prefs)) }
    var query by remember { mutableStateOf("") }
    var expandedNames by remember {
        val req = SourceExpandRequest.name
        if (req != null) {
            SourceExpandRequest.name = null
            mutableStateOf(setOf(req))
        } else {
            mutableStateOf(setOf<String>())
        }
    }
    var expandedSites by remember { mutableStateOf(setOf<Long>()) }
    var manageMode by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<SourceItem?>(null) }
    val health = SourceTestState.health
    val checking = SourceTestState.checking
    val checkedCount = SourceTestState.checkedCount
    var pendingPrune by remember { mutableStateOf(false) }

    fun persist(next: List<SourceItem>) {
        items = next
        saveSources(prefs, next)
    }

    fun runCheck() {
        SourceTestState.start(items, netTimeoutMs(prefs))
    }

    val deadIds = health.filter { !it.value }.keys

    fun pruneDead() {
        persist(items.filterNot { it.id in deadIds })
        SourceTestState.health = emptyMap()
        pendingPrune = false
    }

    val needle = query.trim()
    // 源管理只展示已导入的分站点；按所属合集分组，合集下是站点，点开站点显示该站点的分类
    val groups = remember(items, needle) {
        val collectionOf: (SourceItem) -> String = { it.collection.ifBlank { it.name }.ifBlank { "未命名合集" } }
        items.groupBy(collectionOf)
            .map { (name, sites) -> name to sites }
            .filter { (name, sites) ->
                sites.isNotEmpty() && (needle.isEmpty() ||
                    name.contains(needle, ignoreCase = true) ||
                    sites.any { it.name.contains(needle, ignoreCase = true) })
            }
            .sortedWith(
                compareByDescending<Pair<String, List<SourceItem>>> { g -> g.second.any { it.enabled } }
                    .thenBy { it.first }
            )
    }

    HubScreen(
        title = "源管理",
        onMenu = onMenu,
        showChips = false,
        showSearchIcon = false,
        searchOpen = false,
        onToggleSearch = {},
        onCollapseSearch = {},
        extraActions = {
            val whiteText = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = Color.White)
            val stateText = androidx.compose.material3.ButtonDefaults.textButtonColors(
                contentColor = if (manageMode) Color(0xFFFFE082) else Color.White
            )
            TextButton(
                onClick = { manageMode = !manageMode },
                colors = stateText
            ) { Text(if (manageMode) "完成" else "管理") }
            if (checking) {
                TextButton(onClick = {}, colors = whiteText) { Text("测试中 $checkedCount/${items.size}") }
            } else {
                TextButton(onClick = { runCheck() }, colors = whiteText) { Text("测试") }
            }
            if (deadIds.isNotEmpty()) {
                TextButton(onClick = { pendingPrune = true }) {
                    Text("剔除失效 ${deadIds.size}", color = Color(0xFFFFCDD2))
                }
            }
        },
        queryInput = query,
        onQueryInputChange = { query = it },
        onSubmitSearch = {},
        onClearQuery = { query = "" },
        bottomBar = bottomBar
    ) { headerVisibleDp, headerScroll ->
        Column(Modifier.fillMaxSize()) {
            ListSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = "搜索源名称",
                modifier = Modifier.padding(top = headerVisibleDp + 12.dp, start = 12.dp, end = 12.dp)
            )
            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(top = 12.dp)) {
                    EmptyState(
                        icon = Icons.Default.List,
                        title = "还没有添加来源",
                        subtitle = "在「设置 → 添加源」中订阅仓库或粘贴书源 JSON。\n来源由你自己添加，App 不预置任何源。"
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(headerScroll.connection),
                    contentPadding = PaddingValues(
                        top = 8.dp,
                        start = 12.dp,
                        end = 12.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (groups.isEmpty()) {
                        item(key = "empty-filter") {
                            Text(
                                "没有匹配的源名称。",
                                color = TextMuted,
                                modifier = Modifier.padding(vertical = 24.dp)
                            )
                        }
                    }
                    items(groups, key = { it.first }) { (groupName, sites) ->
                    SourceGroupCard(
                        groupName = groupName,
                        sites = sites,
                        expanded = groupName in expandedNames,
                        onToggleExpand = {
                            expandedNames = if (groupName in expandedNames) {
                                expandedNames - groupName
                            } else {
                                expandedNames + groupName
                            }
                        },
                        expandedSiteIds = expandedSites,
                        manageMode = manageMode,
                        healthMap = health,
                        onToggleSiteExpand = { site ->
                            expandedSites = if (site.id in expandedSites) {
                                expandedSites - site.id
                            } else {
                                expandedSites + site.id
                            }
                        },
                        onToggleSite = { target, checked ->
                            persist(items.map { if (it.id == target.id) it.copy(enabled = checked) else it })
                        },
                        onDeleteSite = { target -> pendingDelete = target },
                        onOpenCategory = onOpenCategory
                    )
                }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            shape = RectangleShape,
            title = { Text("确认删除", fontWeight = FontWeight.Bold) },
            text = {
                Text("确定删除站点「${target.name.ifBlank { target.address }}」吗？删除后不可恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    persist(items.filter { it.id != target.id })
                    expandedSites = expandedSites - target.id
                    SourceTestState.health = SourceTestState.health - target.id
                    pendingDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }

    if (pendingPrune) {
        AlertDialog(
            onDismissRequest = { pendingPrune = false },
            shape = RectangleShape,
            title = { Text("剔除失效源", fontWeight = FontWeight.Bold) },
            text = {
                Text("检测到 ${deadIds.size} 个源站无法响应（已自动重试一次）。确定将它们从列表中删除吗？")
            },
            confirmButton = {
                TextButton(onClick = { pruneDead() }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPrune = false }) { Text("取消") }
            }
        )
    }
}

/** 一层折叠分组标题行：源合集名称 / 站点。 */
@Composable
private fun AccordionHeader(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null
) {
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Text(
            title,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        if (subtitle.isNotBlank()) {
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted
            )
            Spacer(Modifier.width(6.dp))
        }
        Icon(
            if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = if (expanded) "收起" else "展开",
            tint = TextMuted
        )
    }
}

/** 一个源合集：默认折叠只显示合集名称；点击展开该合集下的所有站点。 */
@Composable
private fun SourceGroupCard(
    groupName: String,
    sites: List<SourceItem>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    expandedSiteIds: Set<Long>,
    manageMode: Boolean,
    healthMap: Map<Long, Boolean>,
    onToggleSiteExpand: (SourceItem) -> Unit,
    onToggleSite: (SourceItem, Boolean) -> Unit,
    onDeleteSite: (SourceItem) -> Unit,
    onOpenCategory: (SourceItem, LegadoCategory) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Column(Modifier.fillMaxWidth()) {
            AccordionHeader(
                title = groupName,
                subtitle = "${sites.size} 个站点",
                expanded = expanded,
                onToggle = onToggleExpand
            )
            if (expanded) {
                HorizontalDivider(color = CardBorder)
                sites.forEachIndexed { index, site ->
                    if (index > 0) HorizontalDivider(color = CardBorder)
                    SourceSiteRow(
                        item = site,
                        siteExpanded = site.id in expandedSiteIds,
                        manageMode = manageMode,
                        health = healthMap[site.id],
                        onToggleExpand = { onToggleSiteExpand(site) },
                        onToggle = { checked -> onToggleSite(site, checked) },
                        onDelete = { onDeleteSite(site) },
                        onOpenCategory = { category -> onOpenCategory(site, category) }
                    )
                }
            }
        }
    }
}

/** 站点行：只显示站点名称；点击整行展开该站点下面的分类；管理模式下才显示开关和删除按钮。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceSiteRow(
    item: SourceItem,
    siteExpanded: Boolean,
    manageMode: Boolean,
    health: Boolean?,
    onToggleExpand: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onOpenCategory: (LegadoCategory) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    item.name.ifBlank { item.address },
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // 测试结果标记紧跟书源名称：有问题显示红色 ✗，正常显示绿色 ✓
                if (health == false) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "✗",
                        color = Color(0xFFD32F2F),
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                } else if (health == true) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "✓",
                        color = Color(0xFF2E7D32),
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            if (manageMode) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RectangleShape
                ) {
                    TextButton(
                        onClick = onDelete,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text(
                            "删除",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = item.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.scale(0.7f)
                )
                Spacer(Modifier.width(2.dp))
            }
            Icon(
                if (siteExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (siteExpanded) "收起分类" else "展开分类",
                tint = TextMuted
            )
        }
        if (siteExpanded) {
            val context = LocalContext.current
            val prefs = remember { Prefs.get(context) }
            var categories by remember(item.id, item.bookSourceJson, item.group) {
                mutableStateOf<List<LegadoCategory>?>(null)
            }
            LaunchedEffect(siteExpanded, item.id, item.bookSourceJson) {
                if (categories == null) {
                    val loaded = runCatching { LegadoService.loadCategories(item, netTimeoutMs(prefs)) }
                        .getOrDefault(emptyList())
                    val fallback = item.group.split(Regex("[,，、;；|/]+"))
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .map { LegadoCategory(it, "") }
                    categories = if (loaded.isNotEmpty()) loaded else fallback
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 8.dp)
            ) {
                HorizontalDivider(color = CardBorder)
                Spacer(Modifier.height(8.dp))
                val list = categories
                when {
                    list == null -> Text(
                        "正在加载分类…",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted
                    )
                    list.isEmpty() -> Text(
                        "暂无分类",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted
                    )
                    else -> FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        list.forEach { category ->
                            val clickable = category.url.isNotBlank()
                            Surface(
                                color = ChipBlueBg,
                                shape = RectangleShape,
                                modifier = if (clickable) {
                                    Modifier.clickable { onOpenCategory(category) }
                                } else {
                                    Modifier
                                }
                            ) {
                                Text(
                                    category.title,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ShelfBarBlue
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 订阅一个源仓库（Legado 书源合集）：粘贴合集链接或 JSON，一次导入并归为同一个源合集。 */
@Composable
internal fun LegadoImportDialog(
    existing: List<SourceItem>,
    onDismiss: () -> Unit,
    onSubscribed: (List<SourceItem>, SourceSubscription) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var input by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.onSuccess { text ->
                if (text.isNullOrBlank()) {
                    isError = true
                    message = "文件内容为空"
                } else {
                    input = text
                    isError = false
                    message = "已加载文件（${text.length} 字符），点击「订阅」导入"
                }
            }.onFailure { t ->
                isError = true
                message = "读取文件失败：${t.message ?: "未知错误"}"
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!loading) onDismiss() },
        shape = RectangleShape,
        title = { Text("源仓库", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; message = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("仓库名称（可选）") },
                    placeholder = { Text("不填则按链接 / JSON 自动命名") }
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it; message = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("仓库链接 / 书源 JSON") },
                    placeholder = { Text("https://… 或 [{\"bookSourceName\":…}]") },
                    minLines = 4,
                    maxLines = 8
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        enabled = !loading,
                        onClick = { picker.launch(arrayOf("*/*")) }
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "导入 JSON 文件")
                    }
                    Text(
                        "导入 JSON 文件",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }
                if (loading) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = ShelfBarBlue
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("正在获取并解析书源…", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                    }
                }
                message?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        it,
                        color = if (isError) MaterialTheme.colorScheme.error else Color(0xFF2E7D32),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !loading,
                onClick = {
                    val text = input.trim()
                    if (text.isBlank()) {
                        message = "请先粘贴仓库链接或书源 JSON"
                        isError = true
                        return@TextButton
                    }
                    loading = true
                    message = null
                    scope.launch {
                        try {
                            val result = LegadoImport.importText(
                                text,
                                existing,
                                preferredCollection = name.trim()
                            )
                            if (result.items.isEmpty()) {
                                isError = true
                                message = "没有可导入的新书源（共 ${result.total} 条，跳过重复或无效 ${result.skipped} 条）"
                                loading = false
                            } else {
                                val url = if (text.startsWith("http://") || text.startsWith("https://")) text else ""
                                onSubscribed(result.items, SourceSubscription(result.collection, url))
                            }
                        } catch (t: Throwable) {
                            isError = true
                            message = "订阅失败：${t.message ?: "未知错误"}"
                            loading = false
                        }
                    }
                }
            ) { Text("订阅") }
        },
        dismissButton = {
            TextButton(enabled = !loading, onClick = onDismiss) { Text("取消") }
        }
    )
}

package com.example.sourcehub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** 从「订阅」页点仓库跳回「源管理」时，记住要自动展开的合集名。 */
internal object SourceExpandRequest {
    var name: String? = null
}

private data class Repo(
    val name: String,
    val url: String,
    val subscribed: Boolean,
    val siteCount: Int,
    val enabled: Boolean
)

/**
 * 订阅页：只管理订阅源（仓库 / 合集）本身，不展开其下分站点。
 * 仓库名称来自已保存的订阅记录，以及已导入书源所属的合集；右上角「管理」进入管理模式后可删除整个订阅源。
 */
@Composable
internal fun SubscriptionScreen(
    onMenu: () -> Unit,
    onOpenCollection: (String) -> Unit = {},
    onSearchRepo: (String) -> Unit = {},
    bottomBar: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    var subs by remember { mutableStateOf(loadSubscriptions(prefs)) }
    var sources by remember { mutableStateOf(loadSources(prefs)) }
    var manageMode by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<Repo?>(null) }

    fun persistSubs(next: List<SourceSubscription>) {
        subs = next
        saveSubscriptions(prefs, next)
    }

    fun persistSources(next: List<SourceItem>) {
        sources = next
        saveSources(prefs, next)
    }

    val collectionOf: (SourceItem) -> String = {
        it.collection.ifBlank { it.name }.ifBlank { "未命名合集" }
    }

    fun setRepoEnabled(repo: Repo, checked: Boolean) {
        persistSources(sources.map {
            if (collectionOf(it) == repo.name) it.copy(enabled = checked) else it
        })
    }

    val repos = remember(subs, sources) {
        val byCollection = sources.groupBy(collectionOf)
        val out = LinkedHashMap<String, Repo>()
        fun rep(name: String, url: String, subscribed: Boolean): Repo {
            val items = byCollection[name].orEmpty()
            return Repo(
                name = name,
                url = url,
                subscribed = subscribed,
                siteCount = items.size,
                enabled = items.isEmpty() || items.all { it.enabled }
            )
        }
        subs.forEach { sub -> out[sub.name] = rep(sub.name, sub.url, true) }
        byCollection.forEach { (collection, _) ->
            if (!out.containsKey(collection)) out[collection] = rep(collection, "", false)
        }
        out.values.toList()
    }

    val needle = query.trim()
    val filteredRepos = remember(repos, needle) {
        repos.filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) }
    }

    HubScreen(
        title = "订阅",
        onMenu = onMenu,
        showChips = false,
        showSearchIcon = false,
        searchOpen = false,
        onToggleSearch = {},
        onCollapseSearch = {},
        extraActions = {
            TextButton(
                onClick = { manageMode = !manageMode },
                colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                    contentColor = if (manageMode) Color(0xFFFFE082) else Color.White
                )
            ) { Text(if (manageMode) "完成" else "管理") }
        },
        queryInput = "",
        onQueryInputChange = {},
        onSubmitSearch = {},
        onClearQuery = {},
        bottomBar = bottomBar
    ) { headerVisibleDp, headerScroll ->
        Column(Modifier.fillMaxSize()) {
            ListSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = "搜索订阅源名称",
                modifier = Modifier.padding(top = headerVisibleDp + 12.dp, start = 12.dp, end = 12.dp)
            )
            if (repos.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(top = 12.dp)) {
                    EmptyState(
                        icon = Icons.Default.Star,
                        title = "还没有订阅源",
                        subtitle = "在「设置 → 添加源」中订阅仓库或粘贴书源合集 JSON。"
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(headerScroll.connection),
                    contentPadding = PaddingValues(
                        top = 8.dp,
                        start = 16.dp,
                        end = 16.dp,
                        bottom = 16.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (filteredRepos.isEmpty()) {
                        item(key = "empty-filter") {
                            Text(
                                "没有匹配的订阅源名称。",
                                color = TextMuted,
                                modifier = Modifier.padding(vertical = 24.dp)
                            )
                        }
                    }
                    items(filteredRepos, key = { it.name }) { repo ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RectangleShape,
                        color = Color.White,
                        border = BorderStroke(1.dp, CardBorder)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    repo.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (repo.enabled) MaterialTheme.colorScheme.onSurface else TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (repo.url.isNotBlank()) {
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        repo.url,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            IconButton(onClick = { onSearchRepo(repo.name) }) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = "搜索该源",
                                    tint = ShelfBarBlue
                                )
                            }
                            if (manageMode) {
                                Spacer(Modifier.width(4.dp))
                                Switch(
                                    checked = repo.enabled,
                                    onCheckedChange = { setRepoEnabled(repo, it) },
                                    modifier = Modifier.scale(0.7f)
                                )
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = { pendingDelete = repo }) {
                                    Text("删除", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            shape = RectangleShape,
            title = { Text("确认删除订阅源", fontWeight = FontWeight.Bold) },
            text = {
                Text("确定删除订阅源「${target.name}」及其下 ${target.siteCount} 个分站点吗？删除后不可恢复。")
            },
            confirmButton = {
                TextButton(onClick = {
                    persistSubs(subs.filter { it.name != target.name })
                    persistSources(sources.filter {
                        it.collection.ifBlank { it.name } != target.name
                    })
                    pendingDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }
}

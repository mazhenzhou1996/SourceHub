package com.example.sourcehub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 当前正在浏览的站点分类（源合集 → 站点 → 分类 → 资源列表）。 */
internal object CategorySession {
    var source by mutableStateOf<SourceItem?>(null)
    var category by mutableStateOf<LegadoCategory?>(null)
}

@Composable
internal fun CategoryScreen(
    onBack: () -> Unit,
    onMenu: () -> Unit,
    onOpenDetail: (ResourceItem) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val source = CategorySession.source
    val category = CategorySession.category
    var reloadTick by remember { mutableIntStateOf(0) }
    var loading by remember(source?.id, category?.title) { mutableStateOf(true) }
    var error by remember(source?.id, category?.title) { mutableStateOf<String?>(null) }
    var items by remember(source?.id, category?.title) { mutableStateOf<List<ResourceItem>>(emptyList()) }

    LaunchedEffect(source?.id, category?.url, reloadTick) {
        val s = source
        val c = category
        if (s == null || c == null) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        error = null
        try {
            items = LegadoService.explore(s, c, netTimeoutMs(prefs))
        } catch (t: Throwable) {
            error = describeNetworkError(t)
        }
        loading = false
    }

    HubScreen(
        title = category?.title ?: "分类",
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
    ) { headerVisibleDp, headerScroll ->
        Box(Modifier.fillMaxSize().nestedScroll(headerScroll.connection)) {
            when {
                loading -> Column(
                    Modifier.fillMaxSize().padding(top = headerVisibleDp + 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = ShelfBarBlue)
                    Spacer(Modifier.height(14.dp))
                    Text("正在加载「${category?.title.orEmpty()}」…", color = TextMuted)
                }
                error != null -> Column(
                    Modifier.fillMaxSize().padding(top = headerVisibleDp + 48.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("加载失败", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        error.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = { reloadTick++ }) { Text("重试") }
                }
                items.isEmpty() -> Column(
                    Modifier.fillMaxSize().padding(top = headerVisibleDp + 48.dp, start = 24.dp, end = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("该分类下暂无内容", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "可以返回换个分类，或在「源管理」里检查该站点是否可用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = headerVisibleDp + 12.dp,
                        start = 12.dp,
                        end = 12.dp,
                        bottom = 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item(key = "count") {
                        Text(
                            "共 ${items.size} 条",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextMuted
                        )
                    }
                    items(items, key = { it.uid }) { item ->
                        ResourceCard(item = item) {
                            SearchSession.detail = item
                            onOpenDetail(item)
                        }
                    }
                }
            }
        }
    }
}
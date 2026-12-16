package com.example.sourcehub

import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject

internal data class CloudItem(
    val id: Long,
    val name: String,
    val provider: String,
    val link: String,
    val code: String,
    val addedAt: Long
)

private const val KEY_CLOUD_ITEMS = "cloud_items_json"

internal fun detectCloudProvider(link: String): String {
    val lower = link.lowercase()
    return when {
        lower.contains("aliyundrive") || lower.contains("alipan.com") -> "阿里云盘"
        lower.contains("pan.baidu.com") || lower.contains("yun.baidu.com") -> "百度网盘"
        lower.contains("pan.quark.cn") -> "夸克网盘"
        lower.contains("115.com") || lower.contains("115cdn.com") -> "115"
        lower.contains("cloud.189.cn") -> "天翼云盘"
        lower.contains("pan.xunlei.com") -> "迅雷云盘"
        lower.contains("123pan.com") || lower.contains("123684.com") -> "123云盘"
        lower.contains("weiyun.com") -> "腾讯微云"
        else -> "其他"
    }
}

internal fun loadCloudItems(prefs: SharedPreferences): List<CloudItem> {
    val raw = prefs.getString(KEY_CLOUD_ITEMS, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            CloudItem(
                id = o.optLong("id"),
                name = o.optString("name"),
                provider = o.optString("provider", "其他"),
                link = o.optString("link"),
                code = o.optString("code"),
                addedAt = o.optLong("addedAt")
            )
        }
    }.getOrDefault(emptyList())
}

internal fun saveCloudItems(prefs: SharedPreferences, items: List<CloudItem>) {
    val arr = JSONArray()
    items.forEach { item ->
        arr.put(
            JSONObject()
                .put("id", item.id)
                .put("name", item.name)
                .put("provider", item.provider)
                .put("link", item.link)
                .put("code", item.code)
                .put("addedAt", item.addedAt)
        )
    }
    prefs.edit().putString(KEY_CLOUD_ITEMS, arr.toString()).apply()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloudScreen(onMenu: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val keyboard = LocalSoftwareKeyboardController.current
    var items by remember { mutableStateOf(loadCloudItems(prefs)) }
    var selectedProvider by remember { mutableStateOf<String?>(null) }
    var queryInput by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }

    fun persist(next: List<CloudItem>) {
        items = next
        saveCloudItems(prefs, next)
    }

    val providers = remember(items) { items.map { it.provider }.distinct() }
    val needle = query.trim()
    val visible = remember(items, selectedProvider, needle) {
        items.filter { item ->
            val providerOk = selectedProvider == null || item.provider == selectedProvider
            val textOk = needle.isEmpty() ||
                item.name.contains(needle, ignoreCase = true) ||
                item.link.contains(needle, ignoreCase = true) ||
                item.provider.contains(needle, ignoreCase = true)
            providerOk && textOk
        }
    }

    HubScreen(
        title = "网盘（${visible.size}）",
        onMenu = onMenu,
        showChips = items.isNotEmpty(),
        searchOpen = searchOpen,
        onToggleSearch = {
            val next = !searchOpen
            searchOpen = next
            if (next) {
                queryInput = query
            } else {
                query = ""
                queryInput = ""
                keyboard?.hide()
            }
        },
        onCollapseSearch = { searchOpen = false },
        actionLabel = "添加链接",
        onAction = { editorOpen = true },
        searchPlaceholder = "搜索名称、网盘或链接",
        queryInput = queryInput,
        onQueryInputChange = { queryInput = it },
        onSubmitSearch = { query = queryInput.trim() },
        onClearQuery = {
            queryInput = ""
            query = ""
        },
        chips = {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedProvider == null,
                    onClick = { selectedProvider = null },
                    label = { Text("全部") },
                    shape = RectangleShape
                )
                providers.forEach { provider ->
                    FilterChip(
                        selected = selectedProvider == provider,
                        onClick = { selectedProvider = if (selectedProvider == provider) null else provider },
                        label = { Text(provider) },
                        shape = RectangleShape
                    )
                }
                AssistChip(
                    onClick = {
                        selectedProvider = null
                        query = ""
                        queryInput = ""
                        searchOpen = false
                        keyboard?.hide()
                    },
                    label = { Text("重置") },
                    shape = RectangleShape
                )
            }
        }
    ) { headerVisibleDp, headerScroll ->
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(top = headerVisibleDp)) {
                EmptyState(
                    icon = Icons.Default.Share,
                    title = "还没有网盘链接",
                    subtitle = "保存自己的网盘分享链接与提取码，统一整理、复制和打开；\nApp 不抓取账号 Cookie，也不做自动转存。",
                    buttonLabel = "添加分享链接"
                ) { editorOpen = true }
            }
        } else if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(top = headerVisibleDp + 24.dp), contentAlignment = Alignment.TopCenter) {
                Text("没有匹配的网盘链接。", color = TextMuted)
            }
        } else {
            LazyColumn(
                state = rememberLazyListState(),
                modifier = Modifier.fillMaxSize().nestedScroll(headerScroll.connection),
                contentPadding = PaddingValues(
                    top = headerVisibleDp + 12.dp,
                    start = 12.dp,
                    end = 12.dp,
                    bottom = 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(visible, key = { it.id }) { item ->
                    CloudItemCard(
                        item = item,
                        onOpen = { openExternalLink(context, item.link) },
                        onCopyLink = { copyToClipboard(context, item.link, "链接已复制") },
                        onCopyCode = { copyToClipboard(context, item.code, "提取码已复制") },
                        onDownload = {
                            if (isDirectFileUrl(item.link)) {
                                DownloadActions.addHttp(context, item.link, item.name)
                            } else {
                                android.widget.Toast.makeText(
                                    context,
                                    "这是网盘分享页链接，不能直接下载；请在官方 App 打开，或通过官方开放接口拿到直链后再添加",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        },
                        onDelete = { persist(items.filter { it.id != item.id }) }
                    )
                }
            }
        }
    }

    if (editorOpen) {
        CloudAddDialog(
            onDismiss = { editorOpen = false },
            onAdd = { name, link, code ->
                val item = CloudItem(
                    id = System.currentTimeMillis(),
                    name = name.ifBlank { "网盘分享" },
                    provider = detectCloudProvider(link),
                    link = link,
                    code = code,
                    addedAt = System.currentTimeMillis()
                )
                persist(items + item)
                editorOpen = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudItemCard(
    item: CloudItem,
    onOpen: () -> Unit,
    onCopyLink: () -> Unit,
    onCopyCode: () -> Unit,
    onDownload: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(42.dp)
                        .background(ShelfBarBlue),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        item.provider.take(1).ifEmpty { "盘" },
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        item.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(color = ChipBlueBg, shape = RectangleShape) {
                            Text(
                                item.provider,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = ShelfBarBlue
                            )
                        }
                        if (item.code.isNotBlank()) {
                            Spacer(Modifier.width(8.dp))
                            Text("提取码 ${item.code}", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                item.link,
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalArrangement = Arrangement.Center
            ) {
                TextButton(onClick = onOpen) { Text("打开") }
                if (isDirectFileUrl(item.link)) {
                    TextButton(onClick = onDownload) { Text("直链下载") }
                }
                TextButton(onClick = onCopyLink) { Text("复制链接") }
                if (item.code.isNotBlank()) {
                    TextButton(onClick = onCopyCode) { Text("复制提取码") }
                }
                TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudAddDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, link: String, code: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val provider = remember(link) { if (link.isBlank()) "" else detectCloudProvider(link.trim()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RectangleShape,
        title = { Text("添加网盘链接", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("分享链接") },
                    placeholder = { Text("https://pan.baidu.com/s/…") },
                    minLines = 2,
                    maxLines = 4
                )
                if (provider.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("识别为：", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                        Surface(color = ChipBlueBg, shape = RectangleShape) {
                            Text(
                                provider,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = ShelfBarBlue
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("名称（可选）") },
                    placeholder = { Text("例如：某课程资料") }
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("提取码（可选）") },
                    placeholder = { Text("4 位提取码") }
                )
                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val trimmed = link.trim()
                if (trimmed.isBlank()) {
                    error = "请填写分享链接"
                } else if (!trimmed.startsWith("http://", ignoreCase = true) &&
                    !trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    error = "链接需以 http:// 或 https:// 开头"
                } else {
                    onAdd(name.trim(), trimmed, code.trim())
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
package com.example.sourcehub

import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import org.json.JSONArray
import org.json.JSONObject

/** 书架里收藏的一本书（来自阅读书源）。 */
internal data class ShelfBook(
    val id: Long,
    val title: String,
    val author: String,
    val coverUrl: String,
    val description: String,
    val sourceId: Long,
    val sourceName: String,
    val bookUrl: String,
    val tocUrl: String,
    val bookType: Int,
    val addedAt: Long
)

private const val KEY_BOOKSHELF = "bookshelf_json"

internal fun loadShelf(prefs: SharedPreferences): List<ShelfBook> {
    val raw = prefs.getString(KEY_BOOKSHELF, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title")
            if (title.isBlank()) return@mapNotNull null
            ShelfBook(
                id = o.optLong("id"),
                title = title,
                author = o.optString("author"),
                coverUrl = o.optString("coverUrl"),
                description = o.optString("description"),
                sourceId = o.optLong("sourceId"),
                sourceName = o.optString("sourceName"),
                bookUrl = o.optString("bookUrl"),
                tocUrl = o.optString("tocUrl"),
                bookType = o.optInt("bookType", 0),
                addedAt = o.optLong("addedAt")
            )
        }
    }.getOrDefault(emptyList())
}

internal fun saveShelf(prefs: SharedPreferences, books: List<ShelfBook>) {
    val arr = JSONArray()
    books.forEach { b ->
        arr.put(
            JSONObject()
                .put("id", b.id)
                .put("title", b.title)
                .put("author", b.author)
                .put("coverUrl", b.coverUrl)
                .put("description", b.description)
                .put("sourceId", b.sourceId)
                .put("sourceName", b.sourceName)
                .put("bookUrl", b.bookUrl)
                .put("tocUrl", b.tocUrl)
                .put("bookType", b.bookType)
                .put("addedAt", b.addedAt)
        )
    }
    prefs.edit().putString(KEY_BOOKSHELF, arr.toString()).apply()
}

internal fun shelfBookToResource(b: ShelfBook): ResourceItem {
    val links = if (b.bookUrl.isNotBlank()) {
        listOf(ResourceLink(LinkType.PAGE, b.bookUrl, "查看详情 / 选集"))
    } else emptyList()
    return ResourceItem(
        uid = makeResourceUid(b.sourceId, b.title, b.bookUrl),
        title = b.title,
        sourceId = b.sourceId,
        sourceName = b.sourceName,
        author = b.author,
        category = legadoTypeLabel(b.bookType),
        description = b.description,
        coverUrl = b.coverUrl,
        links = links,
        pageUrl = b.bookUrl,
        tocUrl = b.tocUrl
    )
}

/** 源模块底部导航栏：书架 / 源管理 / 订阅 / 设置。 */
@Composable
internal fun SourceBottomBar(
    current: String,
    onSelect: (String) -> Unit
) {
    Surface(color = Color.White, shadowElevation = 8.dp) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            HorizontalDivider(color = CardBorder)
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
            ) {
                BottomTab(
                    key = "shelf",
                    label = "书架",
                    icon = Icons.Default.Home,
                    current = current,
                    onSelect = onSelect,
                    modifier = Modifier.weight(1f)
                )
                BottomTab(
                    key = "sources",
                    label = "源管理",
                    icon = Icons.Default.List,
                    current = current,
                    onSelect = onSelect,
                    modifier = Modifier.weight(1f)
                )
                BottomTab(
                    key = "subscribe",
                    label = "订阅",
                    icon = Icons.Default.Star,
                    current = current,
                    onSelect = onSelect,
                    modifier = Modifier.weight(1f)
                )
                BottomTab(
                    key = "settings",
                    label = "设置",
                    icon = Icons.Default.Settings,
                    current = current,
                    onSelect = onSelect,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun BottomTab(
    key: String,
    label: String,
    icon: ImageVector,
    current: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val selected = current == key
    val color = if (selected) ShelfBarBlue else TextMuted
    Column(
        modifier
            .fillMaxSize()
            .clickable { onSelect(key) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = color)
        Spacer(Modifier.height(2.dp))
        Text(
            label,
            fontSize = 12.sp,
            color = color,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
internal fun BookshelfScreen(
    onMenu: () -> Unit,
    onOpenDetail: (ResourceItem) -> Unit,
    onSearch: () -> Unit = {},
    bottomBar: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    var books by remember { mutableStateOf(loadShelf(prefs)) }

    HubScreen(
        title = "书架（${books.size}）",
        onMenu = onMenu,
        showChips = false,
        showSearchIcon = true,
        searchOpen = false,
        onToggleSearch = onSearch,
        onCollapseSearch = {},
        queryInput = "",
        onQueryInputChange = {},
        onSubmitSearch = {},
        onClearQuery = {},
        bottomBar = bottomBar
    ) { headerVisibleDp, headerScroll ->
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(top = headerVisibleDp).nestedScroll(headerScroll.connection)) {
                EmptyState(
                    icon = Icons.Default.Home,
                    title = "书架还是空的",
                    subtitle = "在阅读书源搜索结果的详情页点击「加入书架」，\n收藏的书就会出现在这里。"
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(headerScroll.connection),
                contentPadding = PaddingValues(
                    top = headerVisibleDp + 12.dp,
                    start = 12.dp,
                    end = 12.dp,
                    bottom = 24.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(books, key = { it.id }) { book ->
                    ShelfCard(
                        book = book,
                        onClick = { onOpenDetail(shelfBookToResource(book)) },
                        onRemove = {
                            val next = books.filter { it.id != book.id }
                            books = next
                            saveShelf(prefs, next)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfCard(
    book: ShelfBook,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            if (book.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = book.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.width(56.dp).height(76.dp).background(ChipBlueBg)
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    book.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    buildString {
                        append(book.sourceName)
                        if (book.author.isNotBlank()) append(" · ${book.author}")
                        append(" · ${legadoTypeLabel(book.bookType)}")
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
                if (book.description.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        book.description,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted
                    )
                }
            }
            TextButton(onClick = onRemove) {
                Text("移出", fontSize = 12.sp, color = TextMuted)
            }
        }
    }
}
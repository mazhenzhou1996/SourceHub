package com.example.sourcehub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun isMediaUrl(url: String): Boolean {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".webm") ||
        path.endsWith(".flv") || path.endsWith(".ts") || path.endsWith(".mov") || path.endsWith(".avi") ||
        path.endsWith(".mp3") || path.endsWith(".m4a") || path.endsWith(".aac") || path.endsWith(".flac") ||
        path.endsWith(".wav") || path.endsWith(".ogg")
}

internal fun mediaExtOf(url: String, fallback: String = "m3u8"): String {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    val ext = path.substringAfterLast('.', "")
    return if (ext.isNotEmpty() && ext.length <= 4 && ext.all { it.isLetterOrDigit() }) ext else fallback
}

/** 正文阅读会话，从详情页选集跳转时保持状态。 */
internal object ReaderSession {
    var sourceId by mutableStateOf(0L)
    var bookTitle by mutableStateOf("")
    var chapterTitle by mutableStateOf("")
    var chapterUrl by mutableStateOf("")
    var content by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var requestSeq by mutableIntStateOf(0)

    fun launch(sourceId: Long, bookTitle: String, chapterTitle: String, chapterUrl: String) {
        this.sourceId = sourceId
        this.bookTitle = bookTitle
        this.chapterTitle = chapterTitle
        this.chapterUrl = chapterUrl
        this.content = null
        this.error = null
        this.loading = false
        this.requestSeq++
    }
}

@Composable
internal fun ReaderScreen(
    onBack: () -> Unit,
    onMenu: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }

    LaunchedEffect(ReaderSession.requestSeq) {
        val url = ReaderSession.chapterUrl
        if (url.isBlank()) {
            ReaderSession.error = "缺少章节地址"
            return@LaunchedEffect
        }
        ReaderSession.loading = true
        ReaderSession.error = null
        try {
            val source = loadSources(prefs).firstOrNull { it.id == ReaderSession.sourceId }
                ?: throw IllegalStateException("找不到对应书源")
            val text = withContext(Dispatchers.IO) {
                LegadoService.loadContent(source, url, netTimeoutMs(prefs))
            }
            ReaderSession.content = text.ifBlank { "（本章没有获取到正文内容）" }
        } catch (t: Throwable) {
            ReaderSession.error = describeNetworkError(t)
        }
        ReaderSession.loading = false
    }

    HubScreen(
        title = ReaderSession.chapterTitle.ifBlank { ReaderSession.bookTitle.ifBlank { "阅读" } },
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
        Box(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = headerVisibleDp + 14.dp, bottom = 28.dp, start = 16.dp, end = 16.dp)
        ) {
            when {
                ReaderSession.loading -> Column(
                    Modifier.fillMaxWidth().padding(top = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = ShelfBarBlue)
                    Spacer(Modifier.height(12.dp))
                    Text("正在加载正文…", color = TextMuted)
                }
                ReaderSession.error != null -> Column(
                    Modifier.fillMaxWidth().padding(top = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("正文加载失败", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(ReaderSession.error.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = { ReaderSession.requestSeq++ }) { Text("重试") }
                }
                else -> Column {
                    if (ReaderSession.bookTitle.isNotBlank()) {
                        Text(
                            ReaderSession.bookTitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = TextMuted
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color.White,
                        border = BorderStroke(1.dp, CardBorder),
                        shape = RectangleShape
                    ) {
                        Text(
                            ReaderSession.content.orEmpty(),
                            modifier = Modifier.padding(16.dp),
                            fontSize = 17.sp,
                            lineHeight = 30.sp,
                            color = Color(0xFF1F242B)
                        )
                    }
                }
            }
        }
    }
}

/** 阅读书源在资源详情页里的目录/选集卡片。 */
@Composable
internal fun LegadoBookSection(
    source: SourceItem,
    item: ResourceItem,
    onOpenReader: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val scope = rememberCoroutineScope()
    var chapters by remember { mutableStateOf<List<LegadoChapter>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var expanded by remember { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf<String?>(null) }
    val tocUrl = item.tocUrl.ifBlank { item.pageUrl }

    LaunchedEffect(reloadTick, tocUrl) {
        loading = true
        error = null
        chapters = null
        try {
            chapters = withContext(Dispatchers.IO) {
                LegadoService.loadToc(source, tocUrl, netTimeoutMs(prefs))
            }
        } catch (t: Throwable) {
            error = describeNetworkError(t)
        }
        loading = false
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "目录 / 选集（${chapters?.size ?: 0}）",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = ShelfBarBlue
                )
                if (!loading && error != null) {
                    TextButton(onClick = { reloadTick++ }) { Text("重试") }
                }
            }
            when {
                loading -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ShelfBarBlue)
                    Spacer(Modifier.width(8.dp))
                    Text("正在加载目录…", style = MaterialTheme.typography.bodySmall, color = TextMuted)
                }
                error != null -> Text(
                    "目录加载失败：$error",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
                chapters.isNullOrEmpty() -> Text(
                    "没有获取到章节，可能是该书源规则不完整。",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
                else -> {
                    val list = chapters.orEmpty()
                    val isMediaSource = source.bookType == 4 || source.bookType == 1
                    val shown = if (expanded) list else list.take(30)
                    shown.forEachIndexed { idx, ch ->
                        val mediaChapter = isMediaSource || isMediaUrl(ch.url)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    actionMessage = "正在解析：${ch.name}"
                                    scope.launch {
                                        try {
                                            if (mediaChapter) {
                                                val playUrl = if (isMediaUrl(ch.url)) ch.url
                                                else withContext(Dispatchers.IO) {
                                                    LegadoService.loadContent(source, ch.url, netTimeoutMs(prefs))
                                                }
                                                actionMessage = null
                                                if (playUrl.startsWith("http://") || playUrl.startsWith("https://")) {
                                                    val ext = if (source.bookType == 1) "mp3" else "m3u8"
                                                    openStreamPlayer(context, playUrl, "${ch.name}.${mediaExtOf(playUrl, ext)}")
                                                } else {
                                                    actionMessage = "没有解析到可播放地址"
                                                }
                                            } else {
                                                ReaderSession.launch(source.id, item.title, ch.name, ch.url)
                                                actionMessage = null
                                                onOpenReader()
                                            }
                                        } catch (t: Throwable) {
                                            actionMessage = "解析失败：${describeNetworkError(t)}"
                                        }
                                    }
                                }
                                .padding(vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${idx + 1}",
                                modifier = Modifier.width(36.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextMuted
                            )
                            Text(
                                ch.name,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (mediaChapter) "播放 ›" else "阅读 ›",
                                style = MaterialTheme.typography.labelSmall,
                                color = ShelfBarBlue
                            )
                        }
                        if (idx < shown.lastIndex) {
                            HorizontalDivider(color = CardBorder)
                        }
                    }
                    if (list.size > 30) {
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起" else "展开全部 ${list.size} 集")
                        }
                    }
                }
            }
            actionMessage?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = TextMuted)
            }
        }
    }
}
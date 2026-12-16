package com.example.sourcehub

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.random.Random
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder

internal data class BtTask(
    val id: Long,
    val name: String,
    val link: String,
    val status: String,
    val addedAt: Long,
    val kind: String = KIND_BT,
    val demo: Boolean = false,
    val finalPath: String = "",
    val partPath: String = "",
    val etag: String = "",
    val totalSize: Long = 0
) {
    companion object {
        const val KIND_BT = "BT"
        const val KIND_HTTP = "HTTP"
    }
}

internal const val BT_STATUS_PENDING = "等待下载引擎"
private val BT_STATUS_FILTERS = listOf("获取元数据中", "下载中", "已暂停", "已完成", "失败")
private val BT_ACTIVE_STATES = setOf("下载中", "获取元数据中", "下载种子中", "等待下载引擎")
private const val KEY_BT_TASKS = "bt_tasks_json"
private const val KEY_DEMO_SEEDED = "demo_bt_seeded"
private const val DEMO_TOTAL_SIZE = 31487685162L
private val DEMO_MAGNET =
    "magnet:?xt=urn:btih:WOGH44DCWQRBJJQ2437RGIQQKIEEXTKV&dn=%E8%87%AA%E6%85%B8%E8%B6%85%E5%BC%BA%E5%90%88%E9%9B%86&xl=31487685162"

internal fun loadBtTasks(prefs: SharedPreferences): List<BtTask> {
    val raw = prefs.getString(KEY_BT_TASKS, null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            BtTask(
                id = o.optLong("id"),
                name = o.optString("name"),
                link = o.optString("link"),
                status = o.optString("status", BT_STATUS_PENDING),
                addedAt = o.optLong("addedAt"),
                kind = o.optString("kind", BtTask.KIND_BT),
                demo = o.optBoolean("demo", false),
                finalPath = o.optString("finalPath"),
                partPath = o.optString("partPath"),
                etag = o.optString("etag"),
                totalSize = o.optLong("totalSize")
            )
        }
    }.getOrDefault(emptyList())
}

internal fun saveBtTasks(prefs: SharedPreferences, tasks: List<BtTask>) {
    val arr = JSONArray()
    tasks.forEach { t ->
        arr.put(
            JSONObject()
                .put("id", t.id)
                .put("name", t.name)
                .put("link", t.link)
                .put("status", t.status)
                .put("addedAt", t.addedAt)
                .put("kind", t.kind)
                .put("demo", t.demo)
                .put("finalPath", t.finalPath)
                .put("partPath", t.partPath)
                .put("etag", t.etag)
                .put("totalSize", t.totalSize)
        )
    }
    prefs.edit().putString(KEY_BT_TASKS, arr.toString()).apply()
}

internal fun deriveBtName(link: String): String {
    if (link.startsWith("magnet:", ignoreCase = true)) {
        val dn = Regex("dn=([^&]+)").find(link)?.groupValues?.getOrNull(1)
        if (!dn.isNullOrBlank()) {
            runCatching { URLDecoder.decode(dn, "UTF-8") }.getOrNull()?.let { return it }
        }
        val hash = Regex("xt=urn:btih:([0-9a-zA-Z]+)").find(link)?.groupValues?.getOrNull(1)
        if (!hash.isNullOrBlank()) return hash.take(12)
    }
    val path = link.substringBefore('?').trimEnd('/').substringAfterLast('/')
    if (path.isNotBlank()) {
        return runCatching { URLDecoder.decode(path, "UTF-8") }.getOrDefault(path)
    }
    return "BT 任务"
}

private data class TaskDisplay(
    val name: String,
    val state: String,
    val progress: Float,
    val downloadRate: Int,
    val uploadRate: Int,
    val seeds: Int,
    val peers: Int,
    val totalSize: Long,
    val error: String?,
    val elapsedMs: Long = 0,
    val etaMs: Long? = null
)

private data class DemoState(
    val progress: Float = 0f,
    val seeds: Int = 12,
    val peers: Int = 35,
    val dlRate: Int = 0,
    val ulRate: Int = 0
)

private fun formatRate(bytesPerSec: Int): String {
    if (bytesPerSec <= 0) return "0 KB/s"
    val kb = bytesPerSec / 1024.0
    return if (kb >= 1024) String.format("%.1f MB/s", kb / 1024) else String.format("%.0f KB/s", kb)
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0 秒"
    val sec = ms / 1000
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return when {
        h > 0 -> "${h}时${m}分"
        m > 0 -> "${m}分${s}秒"
        else -> "${s}秒"
    }
}

private fun sanitizeForFolder(raw: String): String =
    raw.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim().trim('.')
        .ifBlank { "download" }.take(120)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BtScreen(onMenu: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    val keyboard = LocalSoftwareKeyboardController.current
    var tasks by remember { mutableStateOf(loadBtTasks(prefs)) }
    var selectedStatus by remember { mutableStateOf<String?>(null) }
    var queryInput by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var searchOpen by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }
    var streamPickTaskId by remember { mutableStateOf<Long?>(null) }
    val snapshots by TorrentEngine.snapshots.collectAsState()
    val httpStates by HttpDownloadEngine.states.collectAsState()
    val restored = remember { mutableSetOf<Long>() }
    var demoStates by remember { mutableStateOf<Map<Long, DemoState>>(emptyMap()) }
    var btTab by remember { mutableStateOf("shelf") }
    var shelfDir by remember { mutableStateOf<File?>(null) }
    // 已下载时长：累计值 + 当前进行中的时段；暂停/完成后把当前时段并入累计。
    var elapsedAccum by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }
    var sessionStart by remember { mutableStateOf<Map<Long, Long>>(emptyMap()) }

    // 一次性播种一条本地模拟任务：只驱动界面演示，不连接 tracker/DHT、不拉取任何文件
    LaunchedEffect(Unit) {
        if (tasks.isEmpty() && !prefs.getBoolean(KEY_DEMO_SEEDED, false)) {
            val id = System.currentTimeMillis()
            val demo = BtTask(
                id = id,
                name = "自慸超强合集（模拟）",
                link = DEMO_MAGNET,
                status = "下载中",
                addedAt = id,
                kind = BtTask.KIND_BT,
                demo = true
            )
            tasks = listOf(demo)
            saveBtTasks(prefs, tasks)
            prefs.edit().putBoolean(KEY_DEMO_SEEDED, true).apply()
        }
    }

    // 模拟进度：本地按固定节奏推进，速率/做种/连接数为演示数值
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(800)
            val active = tasks.filter { it.demo && it.status == "下载中" }
            if (active.isEmpty()) continue
            val next = demoStates.toMutableMap()
            active.forEach { t ->
                val old = next[t.id] ?: DemoState()
                next[t.id] = DemoState(
                    progress = (old.progress + 0.004f + Random.nextFloat() * 0.01f).coerceIn(0f, 1f),
                    seeds = (8..30).random(),
                    peers = (20..60).random(),
                    dlRate = (350_000..2_600_000).random(),
                    ulRate = (60_000..480_000).random()
                )
            }
            demoStates = next
        }
    }

    // 每秒刷新一次已下载时长：进行中任务记录开始时刻，退出进行中状态时并入累计时长。
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(1000)
            val now = System.currentTimeMillis()
            val active = tasks.filter { it.status in BT_ACTIVE_STATES }.map { it.id }.toSet()
            val newStart = sessionStart.toMutableMap()
            val newAccum = elapsedAccum.toMutableMap()
            active.forEach { id -> if (newStart[id] == null) newStart[id] = now }
            sessionStart.forEach { (id, start) ->
                if (id !in active) {
                    newAccum[id] = (newAccum[id] ?: 0) + (now - start)
                    newStart.remove(id)
                }
            }
            sessionStart = newStart
            elapsedAccum = newAccum
        }
    }

    LaunchedEffect(Unit) {
        TorrentEngine.init(context)
        StreamServer.start(context)
        tasks.forEach { t ->
            if (t.demo) return@forEach
            if (t.kind == BtTask.KIND_BT && t.link.startsWith("magnet:", true) && restored.add(t.id)) {
                TorrentEngine.addMagnet(
                    t.id,
                    t.link,
                    defaultDownloadDir(context),
                    startPaused = t.status == "已暂停"
                )
            } else if (t.kind == BtTask.KIND_BT && t.link.startsWith("http", true) &&
                t.status != "已完成" && t.status != "失败" && restored.add(t.id)
            ) {
                TorrentEngine.addTorrentUrl(t.id, t.link, defaultDownloadDir(context))
            } else if (t.kind == BtTask.KIND_HTTP && t.status != "已完成" && t.status != "失败" && restored.add(t.id)) {
                HttpDownloadEngine.start(
                    taskId = t.id,
                    url = t.link,
                    saveDir = defaultDownloadDir(context),
                    requestedName = t.name,
                    finalPath = t.finalPath,
                    partPath = t.partPath,
                    etag = t.etag,
                    total = t.totalSize,
                    startPaused = t.status == "已暂停"
                )
            } else if (t.kind == BtTask.KIND_HTTP && t.status == "已完成") {
                if (httpStates[t.id] == null) {
                    val exact = t.finalPath.takeIf { it.isNotBlank() }?.let { File(it) }
                        ?.takeIf { it.isFile }
                    val f = exact ?: HttpDownloadEngine.findCompletedFile(defaultDownloadDir(context), t.name)
                    f?.let { HttpDownloadEngine.attachExisting(t.id, it) }
                }
            }
        }
    }

    fun elapsedFor(task: BtTask): Long {
        val now = System.currentTimeMillis()
        return (elapsedAccum[task.id] ?: 0) + (sessionStart[task.id]?.let { now - it } ?: 0)
    }

    fun etaFor(state: String, progress: Float, totalSize: Long, downloadRate: Int): Long? {
        if (state !in BT_ACTIVE_STATES || totalSize <= 0 || progress <= 0f || progress >= 1f || downloadRate <= 0) return null
        val remaining = (totalSize * (1f - progress)).toLong().coerceAtLeast(0)
        if (remaining <= 0) return null
        return remaining * 1000L / downloadRate
    }

    fun displayFor(task: BtTask): TaskDisplay {
        if (task.demo) {
            val d = demoStates[task.id] ?: DemoState()
            val state = when {
                task.status == "已暂停" -> "已暂停"
                d.progress >= 1f -> "已完成"
                else -> "下载中"
            }
            return TaskDisplay(
                name = task.name,
                state = state,
                progress = d.progress,
                downloadRate = d.dlRate,
                uploadRate = d.ulRate,
                seeds = d.seeds,
                peers = d.peers,
                totalSize = DEMO_TOTAL_SIZE,
                error = null,
                elapsedMs = elapsedFor(task),
                etaMs = etaFor(state, d.progress, DEMO_TOTAL_SIZE, d.dlRate)
            )
        }
        if (task.kind == BtTask.KIND_HTTP) {
            val s = httpStates[task.id]
            val state = s?.state?.takeIf { it.isNotBlank() } ?: task.status
            val progress = when {
                s == null -> if (task.status == "已完成") 1f else 0f
                s.state == "已完成" -> 1f
                s.total > 0 -> (s.downloaded.toFloat() / s.total.toFloat()).coerceIn(0f, 1f)
                else -> 0f
            }
            val rate = (s?.speed ?: 0L).toInt()
            return TaskDisplay(
                name = task.name,
                state = state,
                progress = progress,
                downloadRate = rate,
                uploadRate = 0,
                seeds = 0,
                peers = 0,
                totalSize = s?.total ?: 0L,
                error = s?.error,
                elapsedMs = elapsedFor(task),
                etaMs = etaFor(state, progress, s?.total ?: 0L, rate)
            )
        }
        val snap = snapshots[task.id]
        val state = snap?.state?.takeIf { it.isNotBlank() } ?: task.status
        val progress = snap?.progress ?: 0f
        val rate = snap?.downloadRate ?: 0
        return TaskDisplay(
            name = snap?.name?.takeIf { it.isNotBlank() } ?: task.name,
            state = state,
            progress = progress,
            downloadRate = rate,
            uploadRate = snap?.uploadRate ?: 0,
            seeds = snap?.seeds ?: 0,
            peers = snap?.peers ?: 0,
            totalSize = snap?.totalSize ?: 0L,
            error = snap?.error,
            elapsedMs = elapsedFor(task),
            etaMs = etaFor(state, progress, snap?.totalSize ?: 0L, rate)
        )
    }

    // 引擎里的完成/失败状态同步回本地任务表
    LaunchedEffect(snapshots, httpStates) {
        var changed = false
        val next = tasks.map { t ->
            val live = when (t.kind) {
                BtTask.KIND_BT -> snapshots[t.id]?.state
                else -> httpStates[t.id]?.state
            }
            val target = when (live) {
                "已完成" -> "已完成"
                "失败" -> "失败"
                else -> t.status
            }
            val synced = if (t.kind == BtTask.KIND_HTTP) {
                val s = httpStates[t.id]
                if (s != null) {
                    t.copy(
                        finalPath = s.finalPath,
                        partPath = s.partPath,
                        etag = s.etag,
                        totalSize = s.total
                    )
                } else t
            } else t
            val withStatus = if (target != synced.status) synced.copy(status = target) else synced
            if (withStatus != t) changed = true
            withStatus
        }
        if (changed) {
            tasks = next
            saveBtTasks(prefs, next)
        }
    }

    fun persist(next: List<BtTask>) {
        tasks = next
        saveBtTasks(prefs, next)
    }

    fun togglePause(task: BtTask) {
        val display = displayFor(task)
        val paused = display.state == "已暂停"
        if (task.demo) {
            persist(tasks.map {
                if (it.id == task.id) it.copy(status = if (paused) "下载中" else "已暂停") else it
            })
            if (!paused) {
                val old = demoStates[task.id] ?: DemoState()
                demoStates = demoStates + (task.id to old.copy(dlRate = 0, ulRate = 0))
            }
            return
        }
        if (task.kind == BtTask.KIND_HTTP) {
            if (paused) HttpDownloadEngine.resume(task.id) else HttpDownloadEngine.pause(task.id)
        } else {
            if (paused) TorrentEngine.resume(task.id) else TorrentEngine.pause(task.id)
        }
        persist(tasks.map {
            if (it.id == task.id) it.copy(status = if (paused) "下载中" else "已暂停") else it
        })
    }

    fun deleteTask(task: BtTask) {
        if (!task.demo) {
            if (task.kind == BtTask.KIND_HTTP) {
                HttpDownloadEngine.remove(task.id, deleteFiles = false)
            } else {
                TorrentEngine.remove(task.id)
            }
        }
        persist(tasks.filter { it.id != task.id })
    }

    fun startStream(task: BtTask) {
        if (task.demo) {
            android.widget.Toast.makeText(context, "模拟任务不支持边下边播", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        StreamServer.start(context)
        if (task.kind == BtTask.KIND_HTTP) {
            if (!isMediaFileName(task.name) && !isMediaFileName(task.link.substringBefore('?'))) {
                android.widget.Toast.makeText(context, "该文件不是音视频，无法边下边播", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            openStreamPlayer(context, StreamServer.httpStreamUrl(task.id), task.name)
            return
        }
        val snap = snapshots[task.id]
        if (snap == null || !snap.hasMetadata || snap.files.isEmpty()) {
            android.widget.Toast.makeText(context, "正在获取元数据，稍后再试", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val media = snap.files.filter { it.size > 0 && isMediaFileName(it.path) }
        when {
            media.isEmpty() -> android.widget.Toast.makeText(context, "该任务里没有可播放的音视频文件", android.widget.Toast.LENGTH_SHORT).show()
            media.size == 1 -> openStreamPlayer(context, StreamServer.btStreamUrl(task.id, media[0].index), media[0].path)
            else -> streamPickTaskId = task.id
        }
    }

    val needle = query.trim()
    val visible = remember(tasks, selectedStatus, needle, snapshots, httpStates) {
        tasks.filter { t ->
            val display = displayFor(t)
            val statusOk = selectedStatus == null || display.state == selectedStatus
            val textOk = needle.isEmpty() ||
                display.name.contains(needle, ignoreCase = true) ||
                t.name.contains(needle, ignoreCase = true) ||
                t.link.contains(needle, ignoreCase = true)
            statusOk && textOk
        }
    }

    val rootDir = defaultDownloadDir(context)
    val insideDir = shelfDir?.takeIf { it.absolutePath != rootDir.absolutePath }
    val btTitle = when {
        btTab == "tasks" -> "下载（${visible.size}）"
        insideDir != null -> insideDir.name
        else -> "书架"
    }

    HubScreen(
        title = btTitle,
        onMenu = onMenu,
        onBack = if (insideDir != null) {
            {
                val parent = insideDir.parentFile
                shelfDir = if (parent != null && parent.absolutePath.startsWith(rootDir.absolutePath)) parent else null
            }
        } else null,
        showSearchIcon = false,
        showChips = btTab == "tasks" && tasks.isNotEmpty(),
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
        actionLabel = if (btTab == "tasks") "添加任务" else null,
        onAction = { editorOpen = true },
        searchPlaceholder = "搜索任务名称或链接",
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
                    selected = selectedStatus == null,
                    onClick = { selectedStatus = null },
                    label = { Text("全部") },
                    shape = RectangleShape
                )
                BT_STATUS_FILTERS.forEach { status ->
                    FilterChip(
                        selected = selectedStatus == status,
                        onClick = { selectedStatus = if (selectedStatus == status) null else status },
                        label = { Text(status) },
                        shape = RectangleShape
                    )
                }
                AssistChip(
                    onClick = {
                        selectedStatus = null
                        query = ""
                        queryInput = ""
                        searchOpen = false
                        keyboard?.hide()
                    },
                    label = { Text("重置") },
                    shape = RectangleShape
                )
            }
        },
        bottomBar = { BtBottomBar(btTab) { key -> btTab = key } }
    ) { headerVisibleDp, headerScroll ->
        if (btTab == "shelf") {
            BtShelfBrowser(
                tasks = tasks,
                rootDir = rootDir,
                currentDir = shelfDir,
                headerVisibleDp = headerVisibleDp,
                onOpenDir = { shelfDir = it }
            )
        } else if (tasks.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(top = headerVisibleDp)) {
                EmptyState(
                    icon = Icons.Default.PlayArrow,
                    title = "暂无下载任务",
                    subtitle = "支持 magnet 磁力链接、种子地址与 HTTP 直链；\n可从「源」搜索结果里一键添加。",
                    buttonLabel = "添加任务"
                ) { editorOpen = true }
            }
        } else if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(top = headerVisibleDp + 24.dp), contentAlignment = Alignment.TopCenter) {
                Text("没有匹配的任务。", color = TextMuted)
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
                items(visible, key = { it.id }) { task ->
                    val display = displayFor(task)
                    BtTaskCard(
                        task = task,
                        display = display,
                        onTogglePause = { togglePause(task) },
                        onStream = { startStream(task) },
                        onCopy = { copyToClipboard(context, task.link) },
                        onDelete = { deleteTask(task) }
                    )
                }
            }
        }
    }

    if (editorOpen) {
        BtAddDialog(
            onDismiss = { editorOpen = false },
            onAdd = { name, link ->
                val id = System.currentTimeMillis()
                val task = BtTask(
                    id = id,
                    name = name.ifBlank { deriveBtName(link) },
                    link = link,
                    status = "下载中",
                    addedAt = id,
                    kind = BtTask.KIND_BT
                )
                persist(tasks + task)
                TorrentEngine.init(context)
                if (link.startsWith("magnet:", ignoreCase = true)) {
                    if (!TorrentEngine.addMagnet(id, link, defaultDownloadDir(context), false)) {
                        android.widget.Toast.makeText(
                            context,
                            "添加失败：${TorrentEngine.lastError ?: "无法解析磁力链接"}",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    TorrentEngine.addTorrentUrl(id, link, defaultDownloadDir(context))
                }
                editorOpen = false
            }
        )
    }

    // 多文件种子：选择要边下边播的文件
    streamPickTaskId?.let { taskId ->
        val snap = snapshots[taskId]
        val media = snap?.files?.filter { it.size > 0 && isMediaFileName(it.path) }.orEmpty()
        if (snap == null || media.isEmpty()) {
            streamPickTaskId = null
        } else {
            AlertDialog(
                onDismissRequest = { streamPickTaskId = null },
                shape = RectangleShape,
                title = { Text("选择要播放的文件", fontWeight = FontWeight.Bold) },
                text = {
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        media.forEach { f ->
                            Column(
                                Modifier.fillMaxWidth().clickable {
                                    openStreamPlayer(context, StreamServer.btStreamUrl(taskId, f.index), f.path)
                                    streamPickTaskId = null
                                }.padding(vertical = 10.dp)
                            ) {
                                Text(f.path.substringAfterLast('/'), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(humanSize(f.size), style = MaterialTheme.typography.bodySmall, color = TextMuted)
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { streamPickTaskId = null }) { Text("取消") } }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BtTaskCard(
    task: BtTask,
    display: TaskDisplay,
    onTogglePause: () -> Unit,
    onStream: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val isHttp = task.kind == BtTask.KIND_HTTP
    val badgeColor = if (isHttp) Color(0xFF2E9E8F) else ShelfBarBlue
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
                        .background(badgeColor),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (isHttp) "HTTP" else "BT",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (isHttp) 12.sp else 15.sp
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        display.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(color = ChipBlueBg, shape = RectangleShape) {
                            Text(
                                display.state.ifBlank { task.status },
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (display.state == "失败") MaterialTheme.colorScheme.error else ShelfBarBlue
                            )
                        }
                        if (display.seeds > 0 || display.peers > 0) {
                            Spacer(Modifier.width(8.dp))
                            Text("做种 ${display.seeds} · 连接 ${display.peers}", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { display.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = badgeColor,
                trackColor = ChipBlueBg
            )
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val percent = (display.progress * 100).toInt().coerceIn(0, 100)
                val sizeText = if (display.totalSize > 0) {
                    "${humanSize((display.totalSize * display.progress).toLong())} / ${humanSize(display.totalSize)}"
                } else ""
                Text("$percent%  $sizeText", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                val speed = if (isHttp) "↓ ${formatRate(display.downloadRate)}"
                else "↓ ${formatRate(display.downloadRate)}  ↑ ${formatRate(display.uploadRate)}"
                Text(speed, style = MaterialTheme.typography.labelSmall, color = TextMuted)
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    "已用 ${formatDuration(display.elapsedMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
                val eta = display.etaMs
                Text(
                    when {
                        display.state == "已完成" -> "总时长 ${formatDuration(display.elapsedMs)}"
                        eta != null -> "剩余约 ${formatDuration(eta)}"
                        else -> "剩余 —"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
            }
            display.error?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                task.link,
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
                val canToggle = display.state == "下载中" || display.state == "已暂停" || display.state == "获取元数据中" || display.state == "下载种子中"
                if (canToggle) {
                    TextButton(onClick = onTogglePause) { Text(if (display.state == "已暂停") "继续" else "暂停") }
                }
                if (display.state != "失败" && display.state != "获取元数据中" && display.state != "下载种子中") {
                    TextButton(onClick = onStream) { Text("边下边播") }
                }
                TextButton(onClick = onCopy) { Text("复制链接") }
                TextButton(onClick = onDelete) { Text("删除", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun BtAddDialog(
    onDismiss: () -> Unit,
    onAdd: (name: String, link: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RectangleShape,
        title = { Text("添加 BT 任务", fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("磁力链接 / 种子地址") },
                    placeholder = { Text("magnet:?xt=urn:btih:… 或 https://…/a.torrent") },
                    minLines = 3,
                    maxLines = 5
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("名称（可选）") },
                    placeholder = { Text("留空则自动从链接提取") }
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
                    error = "请填写磁力链接或种子地址"
                } else if (!trimmed.startsWith("magnet:", ignoreCase = true) &&
                    !trimmed.startsWith("http://", ignoreCase = true) &&
                    !trimmed.startsWith("https://", ignoreCase = true)
                ) {
                    error = "链接需以 magnet: 或 http(s):// 开头"
                } else {
                    onAdd(name.trim(), trimmed)
                }
            }) { Text("添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

// ---------- BT 底部导航：书架 / 下载 ----------

@Composable
private fun BtBottomBar(current: String, onSelect: (String) -> Unit) {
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
                BtTab("shelf", "书架", Icons.Default.Home, current, onSelect, Modifier.weight(1f))
                BtTab("tasks", "下载", Icons.Default.List, current, onSelect, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BtTab(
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

// ---------- 书架：种子文件夹 / 文件 / 链接 ----------

private sealed interface ShelfEntry {
    data class FolderEntry(val file: File) : ShelfEntry
    data class FileEntry(val file: File) : ShelfEntry
    data class LinkEntry(val task: BtTask) : ShelfEntry
}

@Composable
private fun BtShelfBrowser(
    tasks: List<BtTask>,
    rootDir: File,
    currentDir: File?,
    headerVisibleDp: Dp,
    onOpenDir: (File) -> Unit
) {
    val context = LocalContext.current
    val dir = currentDir ?: rootDir
    val atRoot = dir.absolutePath == rootDir.absolutePath
    val all = dir.listFiles()?.toList().orEmpty()
    // 每个任务对应一个文件夹；任务文件夹内展示磁力/直链条目与落盘文件。
    val taskFolderPaths = tasks.map { File(rootDir, sanitizeForFolder(it.name)).absolutePath }.toSet()
    val taskFolders = if (atRoot) {
        tasks.map { t -> ShelfEntry.FolderEntry(File(rootDir, sanitizeForFolder(t.name))) }
    } else emptyList()
    val extraFolders = if (atRoot) {
        all.filter { it.isDirectory && !taskFolderPaths.contains(it.absolutePath) }
            .sortedBy { it.name.lowercase() }
            .map { ShelfEntry.FolderEntry(it) }
    } else emptyList()
    val files = all.filter { it.isFile && !it.name.endsWith(".part") && it.name != ".nomedia" }
        .sortedBy { it.name.lowercase() }
        .map { ShelfEntry.FileEntry(it) }
    val links = tasks.mapNotNull { t ->
        if (t.link.isBlank()) return@mapNotNull null
        val folder = File(rootDir, sanitizeForFolder(t.name))
        if (folder.absolutePath == dir.absolutePath) ShelfEntry.LinkEntry(t) else null
    }
    val entries = taskFolders + extraFolders + links + files

    if (entries.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = headerVisibleDp)) {
            EmptyState(
                icon = Icons.Default.Home,
                title = "书架为空",
                subtitle = "下载的种子文件夹与直链文件会显示在这里；\n长按链接条目可复制磁力/直链地址。"
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = headerVisibleDp + 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(entries) { e ->
            when (e) {
                is ShelfEntry.FolderEntry -> ShelfFolderRow(e.file) { onOpenDir(e.file) }
                is ShelfEntry.FileEntry -> ShelfFileRow(e.file) { openLocalFile(context, e.file) }
                is ShelfEntry.LinkEntry -> ShelfLinkRow(e.task) {
                    copyToClipboard(context, e.task.link, "链接已复制")
                }
            }
        }
    }
}

@Composable
private fun ShelfFolderRow(file: File, onClick: () -> Unit) {
    val childCount = remember(file) { file.listFiles()?.size ?: 0 }
    val subtitle = if (file.isDirectory) "$childCount 项" else "磁力任务"
    Surface(
        Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RowBadge(Icons.Default.Folder, ShelfBarBlue)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    file.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = TextMuted)
            }
            Icon(Icons.Default.KeyboardArrowRight, contentDescription = "进入", tint = TextMuted)
        }
    }
}

@Composable
private fun ShelfFileRow(file: File, onClick: () -> Unit) {
    val size = remember(file) { humanSize(file.length()) }
    Surface(
        Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RowBadge(Icons.Default.Description, Color(0xFF8A94A6))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    file.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium
                )
                Text(size.ifBlank { "未知大小" }, style = MaterialTheme.typography.labelSmall, color = TextMuted)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfLinkRow(task: BtTask, onCopy: () -> Unit) {
    Surface(
        Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onCopy, onLongClick = onCopy)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RowBadge(Icons.Default.Link, ChipBlueBg, ShelfBarBlue)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    task.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    task.link,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Text("长按复制", style = MaterialTheme.typography.labelSmall, color = TextMuted)
        }
    }
}

@Composable
private fun RowBadge(icon: ImageVector, bg: Color, fg: Color = Color.White) {
    Box(
        Modifier
            .size(42.dp)
            .background(bg),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(22.dp))
    }
}

private fun openLocalFile(context: Context, file: File) {
    val ext = file.extension.lowercase()
    val mime = when {
        ext in setOf("mp4", "mkv", "webm", "avi", "mov", "flv", "ts", "m4v") -> "video/*"
        ext in setOf("mp3", "m4a", "flac", "wav", "ogg", "opus") -> "audio/*"
        ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp") -> "image/*"
        else -> "*/*"
    }
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.fromFile(file), mime)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "选择应用打开").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        Toast.makeText(context, "没有可打开该文件的应用", Toast.LENGTH_SHORT).show()
    }
}
package com.example.sourcehub

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TorrentFinishedAlert
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

data class TorrentFileEntry(
    val index: Int,
    val path: String,
    val size: Long,
    val progress: Long
)

data class TorrentSnapshot(
    val taskId: Long,
    val name: String = "",
    val progress: Float = 0f,
    val downloadRate: Int = 0,
    val uploadRate: Int = 0,
    val seeds: Int = 0,
    val peers: Int = 0,
    val state: String = "",
    val totalSize: Long = 0,
    val savePath: String = "",
    val hasMetadata: Boolean = false,
    val finished: Boolean = false,
    val error: String? = null,
    val files: List<TorrentFileEntry> = emptyList()
)

internal fun limitToBytesPerSec(label: String): Int {
    val l = label.trim().lowercase()
    if (l.contains("不限") || l.isBlank()) return 0
    val num = Regex("(\\d+)").find(l)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    return when {
        l.contains("mb") -> num * 1024 * 1024
        l.contains("kb") -> num * 1024
        else -> num * 1024
    }
}

/**
 * libtorrent4j 封装：会话管理、任务映射、状态轮询、限速与 DHT 开关。
 *
 * 注意：告警回调里的 alert.handle() 指向 alert 内部成员，alert 释放后就悬空了，
 * 绝不能缓存。这里只记录 infoHash，每次操作/轮询都用 SessionManager.find(hash)
 * 取一份独立的 TorrentHandle，避免 native 层 use-after-free（SIGSEGV）。
 */
object TorrentEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hashByTask = ConcurrentHashMap<Long, Sha1Hash>()
    private val taskIdByHashHex = ConcurrentHashMap<String, Long>()
    private val pausedTasks = ConcurrentHashMap.newKeySet<Long>()
    private val _snapshots = MutableStateFlow<Map<Long, TorrentSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<Long, TorrentSnapshot>> = _snapshots.asStateFlow()
    @Volatile private var session: SessionManager? = null
    private var ticker: Job? = null
    @Volatile private var prefsRef: SharedPreferences? = null
    @Volatile private var started = false
    @Volatile var lastError: String? = null
        private set

    private fun findHandle(taskId: Long): TorrentHandle? {
        val sm = session ?: return null
        val hash = hashByTask[taskId] ?: return null
        return runCatching { sm.find(hash) }.getOrNull()
    }

    private fun registerHash(taskId: Long, hash: Sha1Hash) {
        hashByTask[taskId] = hash
        taskIdByHashHex[hash.toHex()] = taskId
    }

    private val alertListener = object : AlertListener {
        override fun types(): IntArray? = null

        override fun alert(alert: Alert<*>) {
            try {
                when (alert.type()) {
                    AlertType.ADD_TORRENT -> {
                        val a = alert as AddTorrentAlert
                        // 只在回调内读取，不保存 alert 的 handle
                        val hash = a.handle().infoHash()
                        val taskId = taskIdByHashHex[hash.toHex()] ?: return
                        registerHash(taskId, hash)
                        val handle = findHandle(taskId) ?: return
                        if (taskId in pausedTasks) runCatching { handle.pause() }
                        runCatching { refreshOne(taskId, handle) }
                    }
                    AlertType.METADATA_RECEIVED -> {
                        val a = alert as MetadataReceivedAlert
                        val hash = a.handle().infoHash()
                        val taskId = taskIdByHashHex[hash.toHex()] ?: return
                        registerHash(taskId, hash)
                        val handle = findHandle(taskId) ?: return
                        runCatching { refreshOne(taskId, handle) }
                    }
                    AlertType.TORRENT_FINISHED -> {
                        val a = alert as TorrentFinishedAlert
                        val hash = a.handle().infoHash()
                        val taskId = taskIdByHashHex[hash.toHex()] ?: return
                        val handle = findHandle(taskId) ?: return
                        runCatching { refreshOne(taskId, handle) }
                    }
                    AlertType.TORRENT_ERROR -> {
                        val a = alert as TorrentErrorAlert
                        val hashHex = a.handle().infoHash().toHex()
                        val taskId = taskIdByHashHex[hashHex] ?: return
                        val message = a.error().message ?: ""
                        _snapshots.update { map ->
                            map + (taskId to (map[taskId] ?: TorrentSnapshot(taskId)).copy(
                                state = "失败",
                                error = message.ifBlank { "种子错误" }
                            ))
                        }
                    }
                    else -> Unit
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun init(context: Context) {
        val prefs = Prefs.get(context)
        prefsRef = prefs
        if (started) return
        synchronized(this) {
            if (started) return
            try {
                val settings = SettingsPack()
                val sm = SessionManager()
                sm.addListener(alertListener)
                sm.start(SessionParams(settings))
                session = sm
                started = true
                applyPrefs(prefs)
                ticker = scope.launch {
                    while (isActive) {
                        try {
                            refreshAll()
                        } catch (_: Throwable) {
                        }
                        delay(700)
                    }
                }
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
            }
        }
    }

    fun applyPrefs(prefs: SharedPreferences) {
        prefsRef = prefs
        val sm = session ?: return
        scope.launch {
            try {
                sm.downloadRateLimit(limitToBytesPerSec(prefs.getString("bt_download_limit", "不限") ?: "不限"))
                sm.uploadRateLimit(limitToBytesPerSec(prefs.getString("bt_upload_limit", "不限") ?: "不限"))
                sm.maxConnections(prefsInt(prefs, "bt_max_connections", 200))
                if (prefs.getBoolean("bt_dht", true)) {
                    if (!sm.isDhtRunning()) sm.startDht()
                } else {
                    sm.stopDht()
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun addMagnet(taskId: Long, magnet: String, saveDir: File, startPaused: Boolean = false): Boolean {
        val sm = session ?: return false
        return try {
            saveDir.mkdirs()
            val params = AddTorrentParams.parseMagnetUri(magnet)
            val hashHex = runCatching {
                params.infoHashes.getBest()?.toHex() ?: params.infoHashes.getV1()?.toHex()
            }.getOrNull()
            if (hashHex.isNullOrBlank()) return false
            taskIdByHashHex[hashHex] = taskId
            var flags = TorrentFlags.AUTO_MANAGED
            if (startPaused) {
                pausedTasks.add(taskId)
                flags = flags.or_(TorrentFlags.PAUSED)
            }
            if (prefsRef?.getBoolean("bt_sequential", false) == true) {
                flags = flags.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            }
            sm.download(magnet, saveDir, flags)
            _snapshots.update {
                it + (taskId to TorrentSnapshot(
                    taskId = taskId,
                    state = if (startPaused) "已暂停" else "获取元数据中",
                    savePath = saveDir.absolutePath
                ))
            }
            true
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun addTorrentBytes(taskId: Long, bytes: ByteArray, saveDir: File): Boolean {
        val sm = session ?: return false
        return try {
            saveDir.mkdirs()
            val info = TorrentInfo(bytes)
            val hash = info.infoHash()
            registerHash(taskId, hash)
            sm.download(info, saveDir)
            _snapshots.update {
                it + (taskId to TorrentSnapshot(taskId = taskId, state = "下载中", savePath = saveDir.absolutePath))
            }
            true
        } catch (t: Throwable) {
            lastError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun addTorrentUrl(taskId: Long, url: String, saveDir: File) {
        scope.launch {
            try {
                _snapshots.update {
                    it + (taskId to TorrentSnapshot(taskId = taskId, state = "下载种子中", savePath = saveDir.absolutePath))
                }
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20000
                conn.readTimeout = 30000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "SourceHub/0.2 (Android)")
                try {
                    if (conn.responseCode !in 200..299) throw RuntimeException("HTTP ${conn.responseCode}")
                    val out = ByteArrayOutputStream()
                    conn.inputStream.use { input ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            if (out.size() > 16 * 1024 * 1024) throw RuntimeException("种子文件过大")
                        }
                    }
                    if (!addTorrentBytes(taskId, out.toByteArray(), saveDir)) {
                        _snapshots.update { it + (taskId to TorrentSnapshot(taskId, state = "失败", error = lastError ?: "种子解析失败")) }
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (t: Throwable) {
                _snapshots.update {
                    it + (taskId to TorrentSnapshot(taskId, state = "失败", error = t.message ?: "种子下载失败"))
                }
            }
        }
    }

    fun pause(taskId: Long) {
        pausedTasks.add(taskId)
        findHandle(taskId)?.let { h -> runCatching { h.pause() } }
        _snapshots.update { map ->
            val snap = map[taskId] ?: TorrentSnapshot(taskId)
            map + (taskId to snap.copy(state = "已暂停"))
        }
    }

    fun resume(taskId: Long) {
        pausedTasks.remove(taskId)
        findHandle(taskId)?.let { h -> runCatching { h.resume() } }
        _snapshots.update { map ->
            val snap = map[taskId] ?: TorrentSnapshot(taskId)
            map + (taskId to snap.copy(state = if (snap.hasMetadata) "下载中" else "获取元数据中"))
        }
    }

    fun remove(taskId: Long) {
        pausedTasks.remove(taskId)
        val sm = session
        val hash = hashByTask.remove(taskId)
        if (sm != null && hash != null) {
            runCatching {
                sm.find(hash)?.let { sm.remove(it) }
            }
        }
        val iterator = taskIdByHashHex.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value == taskId) iterator.remove()
        }
        _snapshots.update { it - taskId }
    }

    fun handleFor(taskId: Long): TorrentHandle? = findHandle(taskId)

    fun isPaused(taskId: Long): Boolean = taskId in pausedTasks

    private fun refreshAll() {
        val sm = session ?: return
        hashByTask.forEach { (id, hash) ->
            runCatching {
                val h = sm.find(hash) ?: return@runCatching
                refreshOne(id, h)
            }
        }
    }

    private fun refreshOne(taskId: Long, handle: TorrentHandle) {
        if (!handle.isValid()) return
        val status = handle.status()
        val ti = handle.torrentFile()
        val name = status.name().ifBlank { handle.getName() ?: "" }
        val files = ArrayList<TorrentFileEntry>()
        if (ti != null) {
            val fs = ti.files()
            val progress = runCatching { handle.fileProgress() }.getOrNull()
            for (i in 0 until fs.numFiles()) {
                files.add(
                    TorrentFileEntry(
                        index = i,
                        path = fs.filePath(i).replace('\\', '/'),
                        size = fs.fileSize(i),
                        progress = progress?.getOrNull(i) ?: 0L
                    )
                )
            }
        }
        val paused = taskId in pausedTasks || status.flags().and_(TorrentFlags.PAUSED).non_zero()
        val state = when {
            status.isFinished || status.isSeeding -> "已完成"
            paused -> "已暂停"
            !status.hasMetadata() -> "获取元数据中"
            else -> "下载中"
        }
        val total = status.totalWanted().takeIf { it > 0 } ?: (ti?.totalSize() ?: 0L)
        val snapshot = TorrentSnapshot(
            taskId = taskId,
            name = name,
            progress = status.progress().coerceIn(0f, 1f),
            downloadRate = status.downloadRate(),
            uploadRate = status.uploadRate(),
            seeds = status.numSeeds(),
            peers = status.numPeers(),
            state = state,
            totalSize = total,
            savePath = handle.savePath() ?: "",
            hasMetadata = status.hasMetadata() || ti != null,
            finished = status.isFinished || status.isSeeding,
            files = files
        )
        _snapshots.update { it + (taskId to snapshot) }
    }
}
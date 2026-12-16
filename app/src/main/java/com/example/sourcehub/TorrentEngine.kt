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
import org.libtorrent4j.AnnounceEntry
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
    /** 追加到每个任务的公共 tracker，缓解原种子 tracker 失效/失联导致的做种来源不足 */
    private val PUBLIC_TRACKERS: List<String> = """
        udp://tracker.opentrackr.org:1337/announce
        http://tracker.opentrackr.org:1337/announce
        udp://open.stealth.si:80/announce
        udp://tracker.torrent.eu.org:451/announce
        udp://open.demonii.com:1337/announce
        udp://open.tracker.cl:1337/announce
        http://open.tracker.cl:1337/announce
        udp://tracker.qu.ax:6969/announce
        http://tracker.qu.ax:6969/announce
        udp://tracker-udp.gbitt.info:80/announce
        udp://tracker.corpscorp.online:80/announce
        udp://tracker.bittor.pw:1337/announce
        udp://tracker.startwork.cv:1337/announce
        udp://tracker2.dler.org:80/announce
        http://tracker2.dler.org:80/announce
        http://tracker.dler.com:6969/announce
        udp://tracker.dler.org:6969/announce
        http://tracker.dler.org:6969/announce
        udp://explodie.org:6969/announce
        udp://tracker.t-rb.org:6969/announce
        udp://tracker.ixuexi.click:6969/announce
        udp://tracker.edkj.club:6969/announce
        https://tracker.aburaya.live:443/announce
        https://track3r.site:443/announce
        https://t1.hloli.org:443/announce
        http://tracker.edkj.club:6969/announce
        udp://tracker.tryhackx.org:6969/announce
        udp://tracker.peerfect.org:6969/announce
        udp://tracker.opentrackr.com:6969/announce
        udp://tracker.ilibr.org:6969/announce
        udp://mail.segso.net:6969/announce
        udp://tracker.ducks.party:1984/announce
        http://tracker.renfei.net:8080/announce
        udp://tracker.gmi.gd:6969/announce
        udp://tracker.nyaa.vc:6969/announce
        https://tracker.pmman.tech:443/announce
        https://ht.therarbg.to:443/announce
        udp://t.overflow.biz:6969/announce
        udp://retracker01-msk-virt.corbina.net:80/announce
        udp://bittorrent-tracker.e-n-c-r-y-p-t.net:1337/announce
        http://t.overflow.biz:6969/announce
        udp://tracker.wildkat.net:6969/announce
        udp://evan.im:6969/announce
        udp://tracker.004430.xyz:1337/announce
        udp://tr4ck3r.duckdns.org:6969/announce
        https://tracker.nekomi.cn:443/announce
        https://004430.xyz:443/announce
        http://004430.xyz:80/announce
        udp://tracker.skynetcloud.site:6969/announce
        udp://tracker.fnix.net:6969/announce
        udp://tracker.filemail.com:6969/announce
        udp://seedpeer.net:6969/announce
        udp://open.ftorrent.com:443/announce
        udp://ns575949.ip-51-222-82.net:6969/announce
        udp://martin-gebhardt.eu:25/announce
        udp://admin.52ywp.com:6969/announce
        https://tracker.7471.top:443/announce
        https://tr.nyacat.pw:443/announce
        http://tracker.mywaifu.best:6969/announce
        http://tracker.dhitechnical.com:6969/announce
        http://tr.nyacat.pw:80/announce
        https://tracker.gcrenwp.top:443/announce
        https://open.ftorrent.com:443/announce
        udp://udp.tracker.linvk.com:6969/announce
        udp://tracker.torrents.observer:80/announce
        udp://tracker.okade.pro:1337/announce
        udp://tracker.nyaa.net:6969/announce
        udp://tracker.linvk.com:6969/announce
        udp://tracker.evergarden.uk:1914/announce
        udp://tracker.cn.nyaa.net:6969/announce
        udp://tracker.bunk.im:6969/announce
        udp://tr3.ysagin.top:2715/announce
        udp://tr.btube3.com:2010/announce
        udp://t2.itrus.su:1212/announce
        udp://opentracker.lain.moscow:6969/announce
        udp://kolankoalastree.newtrackon.co.nz:1337/announce
        udp://anime-tracker.aruku.kro.kr:8081/announce
        https://tracker.zhuqiy.com:443/announce
        https://tracker.linvk.com:443/announce
        https://tracker.foreverpirates.co:443/announce
        https://edgev.duckdns.org:443/announce
        http://tracker.zhuqiy.dgj055.icu:80/announce
        http://tracker.okade.pro:1337/announce
        http://tracker.23794.top:6969/announce
        http://tr.highstar.shop:80/announce
        http://opentracker.lain.moscow:6969/announce
        udp://whybother.torrentonline.cc:42069/announce
        udp://tracker.playground.ru:6969/announce
        udp://t1.itrus.su:1212/announce
        udp://ipv4announce.sktorrent.eu:6969/announce
        https://tycho.sytes.net:443/announce
        https://t.213891.xyz:443/announce
        http://1337.abcvg.info:80/announce
    """.trimIndent().split(Regex("\\s+")).filter { it.isNotBlank() }.distinct()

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

    // SWIG 枚举按二进制类名反射取 swigValue，避免 Kotlin 嵌套枚举符号解析问题
    private fun swigEnumValue(binaryClass: String, field: String): Int {
        val cls = Class.forName(binaryClass)
        val obj = cls.getField(field).get(null) ?: return -1
        return cls.getMethod("swigValue").invoke(obj) as Int
    }

    /**
     * 速度对标调优：NAT 穿透（UPnP/NAT-PMP/LSD）、uTP+TCP 双栈、加密握手、
     * 全 tracker 汇报、连接/做种槽位与磁盘队列参数。
     */
    private fun tuneSpeedSettings(s: SettingsPack) {
        val boolCls = "org.libtorrent4j.swig.settings_pack\$bool_types"
        val intCls = "org.libtorrent4j.swig.settings_pack\$int_types"
        val policyCls = "org.libtorrent4j.swig.settings_pack\$enc_policy"
        val levelCls = "org.libtorrent4j.swig.settings_pack\$enc_level"
        fun b(name: String) = swigEnumValue(boolCls, name)
        fun i(name: String) = swigEnumValue(intCls, name)
        // 穿透与本地发现
        s.setBoolean(b("enable_lsd"), true)
        s.setBoolean(b("enable_upnp"), true)
        s.setBoolean(b("enable_natpmp"), true)
        // uTP 与 TCP 双栈，避免单一协议被运营商 QoS 限制
        s.setBoolean(b("enable_outgoing_utp"), true)
        s.setBoolean(b("enable_incoming_utp"), true)
        s.setBoolean(b("enable_outgoing_tcp"), true)
        s.setBoolean(b("enable_incoming_tcp"), true)
        // 加密握手：优先加密、允许明文兼容，降低对明文 BT 流量的限速
        val encEnabled = swigEnumValue(policyCls, "pe_enabled")
        val encBoth = swigEnumValue(levelCls, "pe_both")
        s.setInteger(i("out_enc_policy"), encEnabled)
        s.setInteger(i("in_enc_policy"), encEnabled)
        s.setInteger(i("allowed_enc_level"), encBoth)
        // tracker 策略：全部 tier、全部 tracker 都汇报，优先 UDP tracker
        s.setBoolean(b("announce_to_all_trackers"), true)
        s.setBoolean(b("announce_to_all_tiers"), true)
        s.setBoolean(b("prefer_udp_trackers"), true)
        // 连接与调度
        s.setInteger(i("connections_limit"), 500)
        s.setInteger(i("unchoke_slots_limit"), 8)
        s.setInteger(i("active_downloads"), 8)
        s.setInteger(i("active_seeds"), 5)
        s.setInteger(i("active_limit"), 15)
        s.setInteger(i("max_peerlist_size"), 3000)
        s.setInteger(i("connection_speed"), 30)
        s.setBoolean(b("close_redundant_connections"), true)
        s.setBoolean(b("smooth_connects"), true)
        s.setBoolean(b("prioritize_partial_pieces"), true)
        s.setBoolean(b("seeding_outgoing_connections"), true)
        // 磁盘：16 MiB 排队写入缓冲，2 线程校验分片
        s.setInteger(i("max_queued_disk_bytes"), 16 * 1024 * 1024)
        s.setInteger(i("hashing_threads"), 2)
    }

    /** 任务加入会话后补齐公共 tracker，避免原 tracker 失联时无节点可连 */
    private fun addPublicTrackers(handle: TorrentHandle) {
        runCatching {
            val existing = handle.trackers().map { it.url() }.toSet()
            PUBLIC_TRACKERS.forEach { url ->
                if (url !in existing) runCatching { handle.addTracker(AnnounceEntry(url)) }
            }
        }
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
                        addPublicTrackers(handle)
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
                tuneSpeedSettings(settings)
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
                sm.maxConnections(prefsInt(prefs, "bt_max_connections", 500))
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
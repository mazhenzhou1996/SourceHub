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
        http://004430.xyz/announce
        http://123.245.62.58:6969/announce
        http://1337.abcvg.info/announce
        http://135.125.198.235/announce
        http://135.125.198.235:2710/announce
        http://138.186.10.167:1337/announce
        http://140.235.237.23:6969/announce
        http://177.112.215.226:6969/announce
        http://178.162.242.56:6969/announce
        http://185.126.65.92:6969/announce
        http://190.22.59.205:1337/announce
        http://194.247.183.66:6969/announce
        http://207.241.226.111:6969/announce
        http://207.241.231.226:6969/announce
        http://211.75.205.187/announce
        http://211.75.205.187:6969/announce
        http://211.75.205.188/announce
        http://211.75.205.188:6969/announce
        http://211.75.210.221/announce
        http://211.75.210.221:6969/announce
        http://23.81.36.29:6969/announce
        http://31.38.161.123:6969/announce
        http://43.250.54.126:6969/announce
        http://46.188.15.49:6969/announce
        http://82.192.67.238:6969/announce
        http://93.158.213.92:1337/announce
        http://all4nothin.net/announce
        http://bittorrent.kali.org/announce
        http://bt.beatrice-raws.org/announce
        http://bt.edwardk.info:12891/announce
        http://bt.edwardk.info:2710/announce
        http://bt.edwardk.info:4040/announce
        http://bt.edwardk.info:63124/announce
        http://bt.edwardk.info:676/announce
        http://bt.edwardk.info:6767/announce
        http://bt.edwardk.info:6969/announce
        http://bt.nnm-club.info:2710/announce
        http://bt.zlofenix.org:81/announce
        http://bt02.nnm-club.cc:2710/announce
        http://bt02.nnm-club.info:2710/announce
        http://bt1.archive.org:6969/announce
        http://bt2.archive.org:6969/announce
        http://bt2.edwardk.info:2710/announce
        http://bt2.edwardk.info:4040/announce
        http://bt2.edwardk.info:6969/announce
        http://ehtracker.org/1/announce
        http://ehtracker.org/1104308/announce
        http://ehtracker.org/1113709/announce
        http://ehtracker.org/1226599/1080494xo5eXcwFOBq/announce
        http://ehtracker.org/2496841/announce
        http://ehtracker.org/2541477/announce
        http://ehtracker.org/2566145/1159106xUfsJkT9Btg/announce
        http://nyaa.tracker.wf:7777/announce
        http://open.demonii.si/announce
        http://open.touki.ru/announce
        http://open.tracker.cl:1337/announce
        http://opentracker.lain.moscow:6969/announce
        http://opentracker.xyz/announce
        http://opentrackr.org:1337/announce
        http://retracker.x2k.ru/announce
        http://retracker01-msk-virt.corbina.net/announce
        http://static.nyap2p.com:8080/announce
        http://sukebei.tracker.wf:8888/announce
        http://t-backup.213891.xyz/announce
        http://t.nyaatracker.com/announce
        http://t.overflow.biz:6969/announce
        http://torrent.arjlover.net:2710/announce
        http://torrent.fedoraproject.org:6969/announce
        http://torrent.ubuntu.com:6969/announce
        http://tr.nyacat.pw/announce
        http://tracker-udp.anirena.com/announce
        http://tracker-zhuqiy.dgj055.icu/announce
        http://tracker.004430.xyz:1337/announce
        http://tracker.ali213.net:8000/announce
        http://tracker.ali213.net:8080/announce
        http://tracker.auctor.tv:6969/announce
        http://tracker.dhitechnical.com:6969/announce
        http://tracker.dler.com:6969/announce
        http://tracker.dler.org:6969/announce
        http://tracker.edkj.club:6969/announce
        http://tracker.fansub.id/announce
        http://tracker.gcvchp.com:2710/announce
        http://tracker.gigatorrents.ws:2710/announce
        http://tracker.internetwarriors.net:1337/announce
        http://tracker.k.vu:6969/announce
        http://tracker.kali.org:6969/announce
        http://tracker.linkomanija.org:2710/announce
        http://tracker.minglong.org:8080/announce
        http://tracker.mywaifu.best:6969/announce
        http://tracker.novaopcj.eu.org:6969/announce
        http://tracker.nyaa.vc:6969/announce
        http://tracker.okade.pro:1337/announce
        http://tracker.opentrackr.org:1337/announce
        http://tracker.openzim.org/announce
        http://tracker.privateseedbox.xyz:2710/announce
        http://tracker.pussytorrents.org:3000/announce
        http://tracker.qu.ax:6969/announce
        http://tracker.renfei.net:8080/announce
        http://tracker.shittyurl.org/announce
        http://tracker.torrents.observer/announce
        http://tracker.trancetraffic.com/announce
        http://tracker.xdvdz.com:2710/announce
        http://tracker.zhuqiy.com/announce
        http://tracker.zhuqiy.dgj055.icu/announce
        http://tracker1.itzmx.com:8080/announce
        http://tracker2.dler.com/announce
        http://tracker2.dler.org/announce
        http://tracker3.dler.org:2710/announce
        http://tracker3.itzmx.com:6961/announce
        http://tracker3.itzmx.com:8080/announce
        http://www.arabp2p.net:2052/f5a1e35785c9f3885fd54f34b6e262b8/announce
        https://004430.xyz/announce
        https://1.tracker.eu.org/announce
        https://1337.abcvg.info/announce
        https://2.tracker.eu.org/announce
        https://3.tracker.eu.org/announce
        https://4.tracker.eu.org/announce
        https://5.tracker.eu.org/announce
        https://bt.beatrice-raws.org/announce
        https://edge-team.cc/announce
        https://open.ftorrent.com/announce
        https://retracker.x2k.ru/announce
        https://retracker2.x2k.ru/announce
        https://t.213891.xyz/announce
        https://t.zerg.pw/announce
        https://t1.hloli.org/announce
        https://torrent.ubuntu.com/announce
        https://tr-rh-zhuqiy.dgj055.icu/announce
        https://tr-zhuqiy-1.dgj055.icu/announce
        https://tr-zhuqiy-2.dgj055.icu/announce
        https://tr.nyacat.pw/announce
        https://tr.torland.ga/announce
        https://tr2.trkb.ru/announce
        https://track3r.site/announce
        https://tracker-zhuqiy.dgj055.icu/announce
        https://tracker.7471.top/announce
        https://tracker.aburaya.live/announce
        https://tracker.anibt.net/announce
        https://tracker.augrains.com/announce
        https://tracker.foreverpirates.co/announce
        https://tracker.gcrreen.xyz/announce
        https://tracker.hdarea.club/announce
        https://tracker.jdx3.org/announce
        https://tracker.keepfrds.com/announce
        https://tracker.kitaujisub.site/announce
        https://tracker.monikadesign.uk/announce
        https://tracker.moviesdb.top/announce
        https://tracker.nekomi.cn/announce
        https://tracker.qingwapt.org/announce
        https://tracker.shittyurl.org/announce
        https://tracker.vectahosting.eu/announce
        https://tracker.vectahosting.eu:8443/announce
        https://tracker.yume-hatsuyuki.moe/announce
        https://tracker.zhuqiy.com/announce
        https://tycho.sytes.net/announce
        https://w.wwwww.wtf/announce
        udp://103.27.158.117:1914/announce
        udp://109.201.134.183:80/announce
        udp://118.196.100.63:6969/announce
        udp://120.78.150.131:6969/announce
        udp://123.245.62.58:6969/announce
        udp://135.125.198.235:1984/announce
        udp://135.125.236.64:6969/announce
        udp://138.186.10.167:1337/announce
        udp://143.20.154.228:42069/announce
        udp://143.20.154.229:42069/announce
        udp://149.106.106.25:443/announce
        udp://151.242.104.187:80/announce
        udp://160.30.240.158:1337/announce
        udp://164.152.110.70:6969/announce
        udp://173.201.36.219:6969/announce
        udp://177.112.215.226:6969/announce
        udp://178.162.242.56:6969/announce
        udp://178.239.19.29:80/announce
        udp://184.174.97.26:6969/announce
        udp://185.121.168.96:1337/announce
        udp://185.216.179.62:25/announce
        udp://185.87.45.163:6969/announce
        udp://190.22.59.205:1337/announce
        udp://192.99.100.68:6969/announce
        udp://193.148.251.93:6969/announce
        udp://193.34.92.5:80/announce
        udp://194.169.160.46:1212/announce
        udp://194.247.183.66:6969/announce
        udp://209.141.59.25:6969/announce
        udp://211.75.205.187:6969/announce
        udp://211.75.205.187:80/announce
        udp://211.75.205.188:6969/announce
        udp://211.75.205.188:80/announce
        udp://211.75.210.221:6969/announce
        udp://211.75.210.221:80/announce
        udp://212.42.38.197:6969/announce
        udp://217.60.21.180:6969/announce
        udp://217.60.21.96:6969/announce
        udp://221.153.216.56:8081/announce
        udp://23.157.120.14:6969/announce
        udp://23.81.36.29:6969/announce
        udp://23.81.36.49:6969/announce
        udp://23.94.174.203:1337/announce
        udp://31.38.161.123:6969/announce
        udp://31.56.179.159:6969/announce
        udp://31.59.141.120:6969/announce
        udp://34.66.57.33:1337/announce
        udp://34.66.57.33:80/announce
        udp://38.180.157.12:2715/announce
        udp://43.154.112.29:17272/announce
        udp://43.250.54.126:6969/announce
        udp://45.134.88.121:6969/announce
        udp://45.137.199.107:6969/announce
        udp://45.38.170.167:6969/announce
        udp://46.188.15.49:6969/announce
        udp://47.76.201.250:6969/announce
        udp://5.255.124.190:6969/announce
        udp://51.15.41.46:6969/announce
        udp://51.222.82.36:6969/announce
        udp://51.81.222.188:6969/announce
        udp://60.172.236.18:6969/announce
        udp://65.109.28.17:6969/announce
        udp://65.109.28.33:6969/announce
        udp://74.119.149.136:6969/announce
        udp://74.81.245.60:2010/announce
        udp://82.192.67.238:6969/announce
        udp://83.102.180.21:80/announce
        udp://85.159.231.214:1212/announce
        udp://85.17.55.112:6969/announce
        udp://89.234.156.205:451/announce
        udp://91.211.5.21:6969/announce
        udp://91.216.110.53:451/announce
        udp://93.158.213.92:1337/announce
        udp://93.158.213.92:6969/announce
        udp://94.23.207.177:6969/announce
        udp://95.217.80.20:6969/announce
        udp://95.217.80.22:6969/announce
        udp://admin.52ywp.com:6969/announce
        udp://anime-tracker.aruku.kro.kr:8081/announce
        udp://announce.augrains.com:6969/announce
        udp://archive.torrentonline.cc:42069/announce
        udp://bittorrent-tracker.e-n-c-r-y-p-t.net:1337/announce
        udp://bttracker.debian.org:6969/announce
        udp://chihaya.toss.li:9696/announce
        udp://coeus.torrentonline.cc:42069/announce
        udp://dht.bt251.com:6969/announce
        udp://discover.curiousfacts.blog:6969/announce
        udp://evan.im:6969/announce
        udp://explodie.org:6969/announce
        udp://hidden.torrentonline.cc:42069/announce
        udp://ibksturm.synology.me:6969/announce
        udp://ipv4announce.sktorrent.eu:6969/announce
        udp://kolankoalastree.newtrackon.co.nz:1337/announce
        udp://leet-tracker.moe:1337/announce
        udp://leet-tracker.moe:23861/announce
        udp://leet-tracker.moe:38151/announce
        udp://mail.segso.net:6969/announce
        udp://martin-gebhardt.eu:25/announce
        udp://node01.edge-team.cc:42069/announce
        udp://ns575949.ip-51-222-82.net:6969/announce
        udp://obey.torrentonline.cc:42069/announce
        udp://open.demonii.com:1337/announce
        udp://open.ftorrent.com:443/announce
        udp://open.stealth.si/announce
        udp://open.stealth.si:80/announce
        udp://open.tracker.cl:1337/announce
        udp://opentracker.lain.moscow:6969/announce
        udp://opentracker2.lain.moscow:6969/announce
        udp://opentrackr.org:1337/announce
        udp://peerfect.org:6969/announce
        udp://qg.lorzl.gq:2710/announce
        udp://retracker01-msk-virt.corbina.net:80/announce
        udp://santost12.xyz:6969/announce
        udp://seedpeer.net:6969/announce
        udp://serpb.vpsburti.com:6969/announce
        udp://stairs.lat:6969/announce
        udp://su-data.com:6969/announce
        udp://t.overflow.biz:6969/announce
        udp://t.zerg.pw:1337/announce
        udp://t.zerg.pw:6969/announce
        udp://t1.itrus.su:1212/announce
        udp://t2.itrus.su:1212/announce
        udp://torrent.tracker.durukanbal.com:6969/announce
        udp://torrentclub.space:6969/announce
        udp://torrents.artixlinux.org:6969/announce
        udp://tr.btube3.com:2010/announce
        udp://tr3.ysagin.top:2715/announce
        udp://tr4ck3r.duckdns.org:6969/announce
        udp://tracker-udp.anirena.com:80/announce
        udp://tracker-udp.gbitt.info:80/announce
        udp://tracker.004430.xyz:1337/announce
        udp://tracker.23794.top:6969/announce
        udp://tracker.alt.cx:6969/announce
        udp://tracker.auctor.tv:6969/announce
        udp://tracker.bittor.pw:1337/announce
        udp://tracker.btzoo.eu:80/announce
        udp://tracker.bunk.im:6969/announce
        udp://tracker.cn.nyaa.net:6969/announce
        udp://tracker.corpscorp.online:80/announce
        udp://tracker.dhitechnical.com:6969/announce
        udp://tracker.dler.com:6969/announce
        udp://tracker.dler.org:6969/announce
        udp://tracker.ducks.party:1984/announce
        udp://tracker.edkj.club:6969/announce
        udp://tracker.evergarden.uk:1914/announce
        udp://tracker.farted.net:6969/announce
        udp://tracker.fastpeer.top:6969/announce
        udp://tracker.fatkhoala.org:13710/announce
        udp://tracker.fatkhoala.org:13790/announce
        udp://tracker.filemail.com:6969/announce
        udp://tracker.fnix.net:6969/announce
        udp://tracker.gmi.gd:6969/announce
        udp://tracker.ilibr.org:6969/announce
        udp://tracker.ilibr.org:80/announce
        udp://tracker.internetwarriors.net:1337/announce
        udp://tracker.ixuexi.click:6969/announce
        udp://tracker.k.vu:6969/announce
        udp://tracker.kali.org:6969/announce
        udp://tracker.novaopcj.eu.org:6969/announce
        udp://tracker.nyaa.net:6969/announce
        udp://tracker.nyaa.vc:6969/announce
        udp://tracker.okade.pro:1337/announce
        udp://tracker.opentrackr.com:1337/announce
        udp://tracker.opentrackr.com:6969/announce
        udp://tracker.opentrackr.org:1337/announce
        udp://tracker.orsvarn.com:6969/announce
        udp://tracker.peerfect.org:6969/announce
        udp://tracker.playground.ru:6969/announce
        udp://tracker.qu.ax:6969/announce
        udp://tracker.sbsub.com:2710/announce
        udp://tracker.segso.net:6969/announce
        udp://tracker.sigterm.xyz:6969/announce
        udp://tracker.skynetcloud.site:6969/announce
        udp://tracker.startwork.cv:1337/announce
        udp://tracker.t-rb.org:6969/announce
        udp://tracker.tallpenguin.org:15750/announce
        udp://tracker.torrent.eu.org:451/announce
        udp://tracker.torrents.observer:80/announce
        udp://tracker.transfur.org:6969/announce
        udp://tracker.tryhackx.org:6969/announce
        udp://tracker.wildkat.net:6969/announce
        udp://tracker.willy.pro:6969/announce
        udp://tracker2.dler.com:80/announce
        udp://tracker2.dler.org:80/announce
        udp://tracker3.itzmx.com:6961/announce
        udp://udp-tracker.shittyurl.org:6969/announce
        udp://v2.iperson.xyz:6969/announce
        udp://whybother.torrentonline.cc:42069/announce
        udp://www.torrent.eu.org:451/announce
        udp://zer0day.ch:1337/announce
        wss://qot.abiir.top/announce
        wss://spacetradersapi-chatbox.herokuapp.com/announce
        wss://tracker.magnetoo.io/announce
        wss://tracker.openwebtorrent.com/announce
        wss://tracker.webtorrent.dev/announce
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
package com.example.sourcehub

import android.content.Context
import android.widget.Toast

/** 判断是否是可以直接 HTTP 下载的文件直链（非网盘分享页）。 */
internal fun isDirectFileUrl(url: String): Boolean {
    val lower = url.lowercase()
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
    val host = runCatching { java.net.URI(url).host?.lowercase().orEmpty() }.getOrDefault("")
    if (host.isEmpty()) return false
    val cloudHosts = listOf(
        "pan.baidu.com", "yun.baidu.com", "aliyundrive.com", "alipan.com", "pan.quark.cn",
        "cloud.189.cn", "115.com", "115cdn.com", "pan.xunlei.com", "123pan.com", "123684.com", "weiyun.com"
    )
    if (cloudHosts.any { host == it || host.endsWith(".$it") }) return false
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    val ext = path.substringAfterLast('.', "")
    return ext in setOf(
        "mp4", "mkv", "avi", "mov", "webm", "flv", "ts", "mp3", "flac", "wav", "m4a", "aac", "ogg", "opus",
        "epub", "pdf", "zip", "rar", "7z", "cbz", "cbr", "txt", "torrent", "iso", "apk"
    )
}

/** 把搜索结果里的链接变成 BT/HTTP 任务或网盘条目（写入本地持久化并启动对应引擎）。 */
internal object DownloadActions {

    fun addBt(context: Context, link: String, title: String = ""): Boolean {
        val prefs = Prefs.get(context)
        val existing = loadBtTasks(prefs)
        if (existing.any { it.kind == BtTask.KIND_BT && it.link == link }) {
            Toast.makeText(context, "该任务已在 BT 列表中", Toast.LENGTH_SHORT).show()
            return false
        }
        val id = System.currentTimeMillis()
        val name = title.ifBlank { deriveBtName(link) }
        val task = BtTask(
            id = id,
            name = name,
            link = link,
            status = "下载中",
            addedAt = id,
            kind = BtTask.KIND_BT
        )
        saveBtTasks(prefs, existing + task)
        TorrentEngine.init(context)
        val ok = if (link.startsWith("magnet:", ignoreCase = true)) {
            TorrentEngine.addMagnet(id, link, defaultDownloadDir(context), false)
        } else {
            TorrentEngine.addTorrentUrl(id, link, defaultDownloadDir(context))
            true
        }
        Toast.makeText(
            context,
            if (ok) "已添加到 BT 任务：$name" else "添加失败：${TorrentEngine.lastError ?: "无法解析链接"}",
            Toast.LENGTH_SHORT
        ).show()
        return ok
    }

    fun addHttp(context: Context, url: String, title: String = ""): Long {
        val prefs = Prefs.get(context)
        val existing = loadBtTasks(prefs)
        val id = System.currentTimeMillis()
        val urlPath = url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        val urlExt = urlPath.substringAfterLast('.', "").lowercase()
            .takeIf { it.isNotEmpty() && it.length <= 5 && it.all { c -> c.isLetterOrDigit() } }
        val baseName = title.ifBlank { urlPath.ifBlank { "download_$id" } }
        // 用标题命名时补上直链里的扩展名，播放器/流服务才能识别媒体类型
        val name = if (urlExt != null && !baseName.substringAfterLast('.', "").equals(urlExt, ignoreCase = true)) {
            "$baseName.$urlExt"
        } else baseName
        val task = BtTask(
            id = id,
            name = name,
            link = url,
            status = "下载中",
            addedAt = id,
            kind = BtTask.KIND_HTTP
        )
        saveBtTasks(prefs, existing + task)
        HttpDownloadEngine.start(id, url, defaultDownloadDir(context), name)
        Toast.makeText(context, "已开始下载：$name", Toast.LENGTH_SHORT).show()
        return id
    }

    fun saveCloud(context: Context, link: String, title: String = "", code: String = ""): CloudItem? {
        val prefs = Prefs.get(context)
        val existing = loadCloudItems(prefs)
        existing.firstOrNull { it.link == link }?.let {
            Toast.makeText(context, "该链接已在网盘列表中", Toast.LENGTH_SHORT).show()
            return it
        }
        val now = System.currentTimeMillis()
        val item = CloudItem(
            id = now,
            name = title.ifBlank { "网盘分享" },
            provider = detectCloudProvider(link),
            link = link,
            code = code,
            addedAt = now
        )
        saveCloudItems(prefs, existing + item)
        Toast.makeText(context, "已保存到网盘：${item.provider}", Toast.LENGTH_SHORT).show()
        return item
    }
}
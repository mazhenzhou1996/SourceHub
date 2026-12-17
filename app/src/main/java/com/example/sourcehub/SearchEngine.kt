package com.example.sourcehub

import android.content.SharedPreferences
import android.util.Xml
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal fun netTimeoutMs(prefs: SharedPreferences): Int {
    val s = prefs.getString("net_timeout", "20 秒") ?: "20 秒"
    val sec = s.filter { it.isDigit() }.toIntOrNull() ?: 20
    return sec.coerceIn(5, 120) * 1000
}

internal fun netConcurrency(prefs: SharedPreferences): Int {
    val s = prefs.getString("net_concurrency", "2") ?: "2"
    return (s.toIntOrNull() ?: 2).coerceIn(1, 8)
}

internal fun prefsInt(prefs: SharedPreferences, key: String, def: Int): Int =
    prefs.getString(key, def.toString())?.filter { it.isDigit() }?.toIntOrNull() ?: def

internal object SearchEngine {
    suspend fun search(
        query: String,
        sources: List<SourceItem>,
        timeoutMs: Int,
        concurrency: Int,
        onlySourceId: Long? = null,
        onlyCollection: String? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): SearchReport = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val targets = sources.filter {
            it.enabled &&
                (onlySourceId == null || it.id == onlySourceId) &&
                (onlyCollection == null || it.collection.ifBlank { it.name } == onlyCollection)
        }
        val total = targets.size
        onProgress(0, total)
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))
        var done = 0
        val pairs = coroutineScope {
            targets.map { source ->
                async {
                    semaphore.withPermit {
                        try {
                            val list = searchWithRetry(source, query, timeoutMs)
                            SourceSearchStatus(source.id, source.name, list.size) to list
                        } catch (t: TimeoutCancellationException) {
                            SourceSearchStatus(source.id, source.name, 0, "超时") to emptyList()
                        } catch (c: CancellationException) {
                            throw c
                        } catch (t: Throwable) {
                            SourceSearchStatus(source.id, source.name, 0, describeNetworkError(t)) to emptyList()
                        }.also { onProgress(++done, total) }
                    }
                }
            }.awaitAll()
        }
        val raw = pairs.flatMap { it.second }
        val deduped = ArrayList<ResourceItem>()
        val seen = HashSet<String>()
        raw.sortedWith(compareByDescending<ResourceItem> { it.seeders }.thenBy { it.title })
            .forEach { item ->
                val key = item.title.trim().lowercase().replace(Regex("\\s+"), " ") +
                    "|" + (item.links.firstOrNull()?.url?.substringBefore('?') ?: item.pageUrl)
                if (seen.add(key)) deduped.add(item)
            }
        SearchReport(
            items = deduped,
            statuses = pairs.map { it.first },
            elapsedMs = System.currentTimeMillis() - started
        )
    }

    /** 初次请求遇超时 / 连接类 / 服务器临时错误时，自动重试一次；其余错误不重试。 */
    private suspend fun searchWithRetry(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem> {
        var last: Throwable? = null
        repeat(2) { attempt ->
            try {
                return withTimeout(timeoutMs.toLong()) {
                    AdapterRegistry.adapterFor(source).search(source, query, timeoutMs)
                }
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                last = t
                val msg = describeNetworkError(t)
                val retryable = t is TimeoutCancellationException || t is IOException ||
                    msg.contains("超时") || msg.contains("连接") || msg.contains("限流") ||
                    msg.contains("服务器") || msg.contains("中断") || msg.contains("429")
                if (attempt == 0 && retryable) return@repeat
                throw t
            }
        }
        throw last ?: IOException("未知错误")
    }
}

internal interface SourceAdapter {
    suspend fun search(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem>
}

internal object AdapterRegistry {
    fun adapterFor(source: SourceItem): SourceAdapter {
        val t = source.type.lowercase()
        return when {
            t.contains("书源") -> LegadoAdapter
            t.contains("rss") -> RssAdapter
            t.contains("网盘") || t.contains("opds") -> when {
                t.contains("opds") -> OpdsAdapter
                else -> CloudSourceAdapter
            }
            t.contains("json") || t.contains("bt") || t.contains("索引") || t.contains("其他") -> JsonIndexAdapter
            t.contains("小说") || t.contains("漫画") -> OpdsAdapter
            else -> JsonIndexAdapter
        }
    }
}

private object CloudSourceAdapter : SourceAdapter {
    override suspend fun search(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem> =
        throw IOException("网盘源请在「网盘」页直接管理链接")
}

private fun httpGetText(url: String, timeoutMs: Int, accept: String): String {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = timeoutMs
    conn.readTimeout = timeoutMs
    conn.instanceFollowRedirects = true
    conn.requestMethod = "GET"
    conn.setRequestProperty("User-Agent", "SourceHub/0.2 (Android)")
    conn.setRequestProperty("Accept", accept)
    try {
        val code = conn.responseCode
        if (code !in 200..299) throw IOException("HTTP $code")
        val stream = conn.inputStream
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    } finally {
        conn.disconnect()
    }
}

/** 把相对链接按来源地址补全为绝对地址；已经是绝对地址的原样返回。 */
internal fun resolveUrl(base: String, raw: String): String {
    val u = raw.trim()
    if (u.isBlank()) return ""
    val lower = u.lowercase()
    if (lower.startsWith("http://") || lower.startsWith("https://") ||
        lower.startsWith("magnet:") || lower.startsWith("data:") ||
        lower.startsWith("mailto:") || lower.startsWith("ftp://")
    ) return u
    return runCatching {
        val b = URL(base)
        if (u.startsWith("//")) "${b.protocol}:$u" else URL(b, u).toString()
    }.getOrDefault(u)
}

private fun baseUrlOf(source: String): String =
    source.substringBefore('?').substringBefore('#').let {
        if (it.endsWith("/")) it else it.substringBeforeLast('/') + "/"
    }

private fun classifyLink(url: String, hintType: String = "", hintRel: String = ""): LinkType {
    val u = url.trim()
    val lower = u.lowercase()
    return when {
        lower.startsWith("magnet:") -> LinkType.MAGNET
        u.substringBefore('?').lowercase().endsWith(".torrent") -> LinkType.TORRENT
        hintType.contains("bittorrent", true) || hintType.contains("torrent", true) -> LinkType.TORRENT
        lower.startsWith("http://") || lower.startsWith("https://") -> {
            val path = u.substringBefore('?').substringBefore('#').lowercase()
            when {
                path.endsWith(".mp4") || path.endsWith(".mkv") || path.endsWith(".avi") ||
                    path.endsWith(".mov") || path.endsWith(".webm") || path.endsWith(".flv") ||
                    path.endsWith(".mp3") || path.endsWith(".flac") || path.endsWith(".wav") ||
                    path.endsWith(".m4a") || path.endsWith(".epub") || path.endsWith(".pdf") ||
                    path.endsWith(".zip") || path.endsWith(".rar") || path.endsWith(".7z") ||
                    path.endsWith(".cbz") || path.endsWith(".cbr") || path.endsWith(".txt") ||
                    hintRel.contains("acquisition", true) && !hintType.contains("xml", true) && !hintType.contains("html", true) ->
                    if (isCloudHost(lower)) LinkType.CLOUD else LinkType.HTTP
                isCloudHost(lower) -> LinkType.CLOUD
                else -> LinkType.PAGE
            }
        }
        else -> LinkType.PAGE
    }
}

private fun isCloudHost(lower: String): Boolean =
    lower.contains("pan.baidu.com") || lower.contains("aliyundrive.com") || lower.contains("alipan.com") ||
        lower.contains("pan.quark.cn") || lower.contains("cloud.189.cn") || lower.contains("115.com") ||
        lower.contains("pan.xunlei.com") || lower.contains("123pan.com") || lower.contains("weiyun.com")

private fun queryMatches(query: String, vararg fields: String): Boolean {
    val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (tokens.isEmpty()) return true
    val haystack = fields.joinToString(" ").lowercase()
    return tokens.all { haystack.contains(it) }
}

internal fun buildResource(
    source: SourceItem,
    title: String,
    author: String,
    description: String,
    cover: String,
    tags: List<String>,
    links: List<ResourceLink>,
    sizeText: String,
    publishedAt: String,
    seeders: Int = 0,
    peers: Int = 0,
    license: String = "",
    pageUrl: String = "",
    tocUrl: String = ""
): ResourceItem? {
    val cleanTitle = title.trim()
    if (cleanTitle.isBlank()) return null
    val cleanLinks = links.distinctBy { it.url }
    val cleanTags = tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    return ResourceItem(
        uid = makeResourceUid(source.id, cleanTitle, cleanLinks.firstOrNull()?.url ?: pageUrl),
        title = cleanTitle,
        sourceId = source.id,
        sourceName = source.name,
        author = author.trim(),
        category = cleanTags.firstOrNull() ?: source.type,
        tags = cleanTags,
        description = description.trim().take(1200),
        coverUrl = cover.trim(),
        sizeText = sizeText.trim(),
        seeders = seeders,
        peers = peers,
        publishedAt = publishedAt.trim(),
        license = license.trim(),
        links = cleanLinks,
        pageUrl = pageUrl.trim(),
        tocUrl = tocUrl.trim()
    )
}

/** 阅读（Legado）格式书源适配器：规则解析见 LegadoSource.kt。 */
internal object LegadoAdapter : SourceAdapter {
    override suspend fun search(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem> =
        LegadoService.search(source, query, timeoutMs)
}

// ---------------- OPDS / Atom ----------------

internal object OpdsAdapter : SourceAdapter {
    override suspend fun search(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = if (source.address.contains("{query}")) {
            source.address.replace("{query}", encoded)
        } else {
            source.address
        }
        val xml = httpGetText(url, timeoutMs, "application/atom+xml, application/xml, text/xml, */*")
        return parseFeedXml(xml, source, query, url)
    }
}

internal object RssAdapter : SourceAdapter {
    override suspend fun search(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = if (source.address.contains("{query}")) {
            source.address.replace("{query}", encoded)
        } else {
            source.address
        }
        val xml = httpGetText(url, timeoutMs, "application/rss+xml, application/atom+xml, application/xml, text/xml, */*")
        return parseFeedXml(xml, source, query, url)
    }
}

private fun parseFeedXml(xml: String, source: SourceItem, query: String, feedUrl: String = ""): List<ResourceItem> {
    val base = feedUrl.ifBlank { baseUrlOf(source.address) }
    val parser = Xml.newPullParser()
    parser.setInput(StringReader(xml))
    val items = ArrayList<ResourceItem>()

    var inItem = false
    var title = ""
    var author = ""
    var summary = StringBuilder()
    var published = ""
    var cover = ""
    var linkText = ""
    var categoryText = ""
    var enclosure = ""
    var enclosureType = ""
    var enclosureLen = ""
    val rawLinks = ArrayList<Triple<String, String, String>>() // href, type, rel
    val tags = ArrayList<String>()
    var lastTag = ""

    fun resetItem() {
        title = ""
        author = ""
        summary = StringBuilder()
        published = ""
        cover = ""
        linkText = ""
        categoryText = ""
        enclosure = ""
        enclosureType = ""
        enclosureLen = ""
        rawLinks.clear()
        tags.clear()
    }

    fun finishItem() {
        val resLinks = ArrayList<ResourceLink>()
        fun addLink(raw: String, typeHint: String = "", relHint: String = "", label: String = "") {
            val u = resolveUrl(base, raw)
            if (u.isBlank()) return
            if (resLinks.any { it.url == u }) return
            resLinks.add(ResourceLink(classifyLink(u, typeHint, relHint), u, label))
        }
        rawLinks.forEach { (href, type, rel) ->
            val label = when {
                rel.contains("acquisition", true) -> "获取"
                rel.contains("enclosure", true) -> "下载"
                else -> ""
            }
            if (rel.contains("image", true) || type.startsWith("image/")) {
                if (cover.isBlank()) {
                    val resolved = resolveUrl(base, href)
                    // 跳过内嵌 base64 图片，避免把超大字符串存进结果
                    if (!resolved.startsWith("data:", ignoreCase = true)) cover = resolved
                }
            } else if (rel.contains("license", true)) {
                // 忽略
            } else {
                addLink(href, type, rel, label)
            }
        }
        if (enclosure.isNotBlank()) addLink(enclosure, enclosureType, "enclosure", "下载")
        if (linkText.isNotBlank()) addLink(linkText, "", "alternate", "")

        val pageUrl = resLinks.firstOrNull { it.type == LinkType.PAGE }?.url ?: ""
        val hasUseful = resLinks.isNotEmpty()
        if (title.isNotBlank() && hasUseful && queryMatches(query, title, author, summary.toString(), tags.joinToString(" "))) {
            buildResource(
                source = source,
                title = title,
                author = author,
                description = summary.toString(),
                cover = cover,
                tags = tags.toList(),
                links = resLinks,
                sizeText = enclosureLen.toLongOrNull()?.let { humanSize(it) } ?: "",
                publishedAt = published,
                pageUrl = pageUrl
            )?.let { items.add(it) }
        }
    }

    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> {
                val tag = parser.name.substringAfter(':').lowercase()
                lastTag = tag
                when (tag) {
                    "entry", "item" -> {
                        resetItem()
                        inItem = true
                    }
                    "link" -> if (inItem) {
                        val href = parser.getAttributeValue(null, "href")
                        if (!href.isNullOrBlank()) {
                            val type = parser.getAttributeValue(null, "type").orEmpty()
                            val rel = parser.getAttributeValue(null, "rel").orEmpty()
                            rawLinks.add(Triple(href, type, rel))
                        }
                    }
                    "enclosure" -> if (inItem) {
                        val url = parser.getAttributeValue(null, "url")
                        if (!url.isNullOrBlank()) {
                            enclosure = url
                            enclosureType = parser.getAttributeValue(null, "type").orEmpty()
                            enclosureLen = parser.getAttributeValue(null, "length").orEmpty()
                        }
                    }
                    "category" -> if (inItem) {
                        val term = parser.getAttributeValue(null, "term")
                            ?: parser.getAttributeValue(null, "label")
                        if (!term.isNullOrBlank()) tags.add(term)
                        categoryText = ""
                    }
                }
            }
            XmlPullParser.TEXT -> if (inItem) {
                val text = parser.text ?: ""
                when (lastTag) {
                    "title" -> title += text
                    "author", "creator" -> author += text
                    "summary", "content", "description", "encoded" -> summary.append(text)
                    "pubdate", "published", "updated" -> published += text
                    "link" -> linkText += text
                    "category" -> categoryText += text
                }
            }
            XmlPullParser.END_TAG -> {
                val tag = parser.name.substringAfter(':').lowercase()
                if (tag == "category" && inItem && categoryText.isNotBlank()) {
                    tags.add(categoryText.trim())
                    categoryText = ""
                }
                if (tag == "entry" || tag == "item") {
                    if (inItem) finishItem()
                    inItem = false
                }
            }
        }
        event = parser.next()
    }
    return items
}

// ---------------- JSON 索引 ----------------

internal object JsonIndexAdapter : SourceAdapter {
    override suspend fun search(source: SourceItem, query: String, timeoutMs: Int): List<ResourceItem> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val base = source.address
        val url = when {
            base.contains("{query}") -> base.replace("{query}", encoded)
            else -> {
                val sep = if (base.contains('?')) '&' else '?'
                "$base${sep}q=$encoded"
            }
        }
        val text = httpGetText(url, timeoutMs, "application/json, */*")
        return parseJsonIndex(text, source, query, baseUrlOf(url))
    }
}

private fun parseJsonIndex(text: String, source: SourceItem, query: String, base: String = ""): List<ResourceItem> {    val trimmed = text.trim()
    val arr: JSONArray = when {
        trimmed.startsWith("[") -> JSONArray(trimmed)
        else -> {
            val obj = JSONObject(trimmed)
            val keys = listOf("items", "results", "data", "list", "torrents", "resources")
            keys.firstNotNullOfOrNull { k -> obj.optJSONArray(k) } ?: JSONArray()
        }
    }
    val out = ArrayList<ResourceItem>()
    for (i in 0 until arr.length()) {
        val o = arr.optJSONObject(i) ?: continue
        val title = o.optString("title").ifBlank { o.optString("name") }
        if (title.isBlank()) continue
        val author = o.optString("author").ifBlank { o.optString("uploader") }
        val description = o.optString("description").ifBlank { o.optString("summary") }
        val cover = resolveUrl(base, o.optString("cover").ifBlank { o.optString("coverUrl") }.ifBlank { o.optString("poster") })
        val cat = o.optString("category").ifBlank { o.optString("type") }
        val tags = ArrayList<String>()
        if (cat.isNotBlank()) tags.add(cat)
        val tagsArr = o.optJSONArray("tags")
        if (tagsArr != null) {
            for (j in 0 until tagsArr.length()) {
                val t = tagsArr.optString(j)
                if (t.isNotBlank()) tags.add(t)
            }
        } else {
            o.optString("tags").split(',', '，', ' ').forEach { if (it.isNotBlank()) tags.add(it.trim()) }
        }
        val links = ArrayList<ResourceLink>()
        fun addLink(raw: String, hint: String = "", label: String = "") {
            val u = resolveUrl(base, raw)
            if (u.isBlank()) return
            if (links.any { it.url == u }) return
            links.add(ResourceLink(classifyLink(u, hint), u, label))
        }
        addLink(o.optString("magnet"), "magnet", "磁力")
        addLink(o.optString("torrent"), "torrent", "种子")
        addLink(o.optString("torrentUrl"), "torrent", "种子")
        addLink(o.optString("torrent_url"), "torrent", "种子")
        addLink(o.optString("url"), "", "下载")
        addLink(o.optString("link"), "", "链接")
        val linksArr = o.optJSONArray("links")
        if (linksArr != null) {
            for (j in 0 until linksArr.length()) {
                val item = linksArr.opt(j)
                when (item) {
                    is JSONObject -> addLink(item.optString("url"), item.optString("type"), item.optString("label"))
                    is String -> addLink(item)
                }
            }
        }
        if (links.isEmpty()) continue
        val sizeText = o.optString("sizeText").ifBlank {
            o.optString("size").ifBlank { o.optLong("sizeBytes", 0).takeIf { it > 0 }?.let { humanSize(it) } ?: "" }
        }
        val seeders = o.optInt("seeders", o.optInt("seeds", 0))
        val peers = o.optInt("peers", o.optInt("leechers", 0))
        val pageUrl = resolveUrl(base, o.optString("page").ifBlank { o.optString("pageUrl") }.ifBlank { o.optString("detailUrl") })
        val license = o.optString("license")
        val published = o.optString("publishedAt").ifBlank { o.optString("pubDate") }.ifBlank { o.optString("date") }
        if (!queryMatches(query, title, author, description, tags.joinToString(" "), o.optString("category"))) continue
        buildResource(
            source = source,
            title = title,
            author = author,
            description = description,
            cover = cover,
            tags = tags,
            links = links,
            sizeText = sizeText,
            publishedAt = published,
            seeders = seeders,
            peers = peers,
            license = license,
            pageUrl = pageUrl
        )?.let { out.add(it) }
    }
    return out
}

/** 源站可用性探测：对根站发起一次 GET，超时 / 连接类错误自动重试一次，仍失败判定为不可用。 */
internal object SourceHealth {
    suspend fun probe(source: SourceItem, timeoutMs: Int): Boolean = withContext(Dispatchers.IO) {
        val raw = source.address.trim().substringBefore('?').substringBefore('#').ifBlank { return@withContext false }
        var url = raw
        if (url.contains("{query}")) url = url.replace("{query}", "")
        repeat(2) { attempt ->
            var conn: HttpURLConnection? = null
            try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = (timeoutMs / 2).coerceAtLeast(300)
                conn.readTimeout = (timeoutMs / 2).coerceAtLeast(300)
                conn.instanceFollowRedirects = true
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Mobile Safari/537.36")
                val code = conn.responseCode
                return@withContext code in 200..399
            } catch (_: Throwable) {
                if (attempt == 1) return@withContext false
            } finally {
                conn?.disconnect()
            }
        }
        false
    }
}
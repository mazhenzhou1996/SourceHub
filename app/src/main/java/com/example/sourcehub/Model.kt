package com.example.sourcehub

enum class LinkType(val label: String) {
    MAGNET("磁力"),
    TORRENT("种子"),
    HTTP("直链"),
    CLOUD("网盘"),
    PAGE("页面")
}

data class ResourceLink(
    val type: LinkType,
    val url: String,
    val label: String = ""
)

data class ResourceItem(
    val uid: String,
    val title: String,
    val sourceId: Long,
    val sourceName: String,
    val author: String = "",
    val category: String = "",
    val tags: List<String> = emptyList(),
    val description: String = "",
    val coverUrl: String = "",
    val sizeText: String = "",
    val seeders: Int = 0,
    val peers: Int = 0,
    val publishedAt: String = "",
    val license: String = "",
    val links: List<ResourceLink> = emptyList(),
    val pageUrl: String = "",
    val tocUrl: String = ""
)

data class SourceSearchStatus(
    val sourceId: Long,
    val sourceName: String,
    val count: Int,
    val error: String? = null
)

data class SearchReport(
    val items: List<ResourceItem> = emptyList(),
    val statuses: List<SourceSearchStatus> = emptyList(),
    val elapsedMs: Long = 0
)

internal fun makeResourceUid(sourceId: Long, title: String, firstUrl: String): String =
    "$sourceId|${title.trim().lowercase()}|${firstUrl.substringBefore('?').trim().lowercase()}"

internal fun humanSize(bytes: Long): String {
    if (bytes <= 0) return ""
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024 && idx < units.lastIndex) {
        value /= 1024
        idx++
    }
    return if (idx == 0) "${value.toLong()} B" else String.format("%.2f %s", value, units[idx])
}
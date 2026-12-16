package com.example.sourcehub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val SETTING_TABS = listOf(
    "general" to "通用",
    "bt" to "BT",
    "network" to "网络",
    "about" to "关于"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScreen(
    generalOrientation: String,
    onGeneralOrientationChange: (String) -> Unit,
    onMenu: () -> Unit,
    sourceOnly: Boolean = false,
    bottomBar: (@Composable () -> Unit)? = null
) {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    var tab by remember { mutableStateOf("general") }
    var addSourceOpen by remember { mutableStateOf(false) }
    val tabs = if (sourceOnly) {
        listOf("general" to "通用", "about" to "关于")
    } else {
        SETTING_TABS
    }

    HubScreen(
        title = "设置",
        onMenu = onMenu,
        showChips = false,
        showSearchIcon = false,
        searchOpen = false,
        onToggleSearch = {},
        onCollapseSearch = {},
        queryInput = "",
        onQueryInputChange = {},
        onSubmitSearch = {},
        onClearQuery = {},
        background = PageBg,
        bottomBar = bottomBar
    ) { headerVisibleDp, _ ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = headerVisibleDp + 12.dp, bottom = 24.dp)
        ) {
            SettingsCard {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { addSourceOpen = true }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("添加源", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Text(">", color = TextMuted)
                }
            }
            if (!sourceOnly) {
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    tabs.forEach { (key, label) ->
                        FilterChip(
                            selected = tab == key,
                            onClick = { tab = key },
                            label = { Text(label) },
                            shape = RectangleShape
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    when (tab) {
                        "general" -> GeneralTab(generalOrientation, onGeneralOrientationChange, sourceOnly)
                        "bt" -> BtTab(prefs)
                        "network" -> NetworkTab(prefs)
                        else -> AboutTab()
                    }
                }
            }
        }
    }

    if (addSourceOpen) {
        LegadoImportDialog(
            existing = loadSources(prefs),
            onDismiss = { addSourceOpen = false },
            onSubscribed = { added, sub ->
                val current = loadSources(prefs)
                saveSources(prefs, current + added)
                val subs = loadSubscriptions(prefs)
                saveSubscriptions(
                    prefs,
                    if (subs.any { it.name == sub.name }) {
                        subs.map { if (it.name == sub.name) sub else it }
                    } else {
                        subs + sub
                    }
                )
                addSourceOpen = false
            }
        )
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        border = BorderStroke(1.dp, CardBorder),
        shape = RectangleShape
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content
        )
    }
}

@Composable
private fun CardTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = ShelfBarBlue
    )
    Spacer(Modifier.height(2.dp))
}

@Composable
private fun GeneralTab(
    generalOrientation: String,
    onGeneralOrientationChange: (String) -> Unit,
    sourceOnly: Boolean = false
) {
    val context = LocalContext.current
    val downloadDir = remember { defaultDownloadDir(context).absolutePath }
    SettingsCard {
        CardTitle("屏幕方向")
        SettingsOption("跟随系统", generalOrientation == "system") { onGeneralOrientationChange("system") }
        SettingsOption("竖屏", generalOrientation == "portrait") { onGeneralOrientationChange("portrait") }
        SettingsOption("横屏", generalOrientation == "landscape") { onGeneralOrientationChange("landscape") }
        Spacer(Modifier.height(4.dp))
        Text(
            "切换后立即生效，不需要再点确定。",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted
        )
    }
    if (!sourceOnly) {
        SettingsCard {
            CardTitle("下载保存目录")
            Text(downloadDir, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "BT 与 HTTP 下载的文件都保存在应用外部下载目录（无需存储权限，卸载应用时一并清理）。",
                style = MaterialTheme.typography.bodySmall,
                color = TextMuted
            )
        }
    }
}

@Composable
private fun BtTab(prefs: android.content.SharedPreferences) {
    var maxDownload by remember { mutableStateOf(prefs.getString("bt_download_limit", "不限") ?: "不限") }
    var maxUpload by remember { mutableStateOf(prefs.getString("bt_upload_limit", "不限") ?: "不限") }
    var connections by remember { mutableStateOf(prefs.getString("bt_max_connections", "200") ?: "200") }
    var dht by remember { mutableStateOf(prefs.getBoolean("bt_dht", true)) }
    var sequential by remember { mutableStateOf(prefs.getBoolean("bt_sequential", false)) }
    var streaming by remember { mutableStateOf(prefs.getBoolean("bt_stream", true)) }

    SettingsCard {
        CardTitle("速度限制")
        OptionGroup(
            title = "最大下载速度",
            options = listOf("不限", "1 MB/s", "5 MB/s", "10 MB/s"),
            value = maxDownload
        ) {
            maxDownload = it
            prefs.edit().putString("bt_download_limit", it).apply()
            TorrentEngine.applyPrefs(prefs)
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        OptionGroup(
            title = "最大上传速度",
            options = listOf("不限", "512 KB/s", "1 MB/s", "5 MB/s"),
            value = maxUpload
        ) {
            maxUpload = it
            prefs.edit().putString("bt_upload_limit", it).apply()
            TorrentEngine.applyPrefs(prefs)
        }
    }
    SettingsCard {
        CardTitle("连接")
        OptionGroup(
            title = "最大连接数",
            options = listOf("100", "200", "500"),
            value = connections
        ) {
            connections = it
            prefs.edit().putString("bt_max_connections", it).apply()
            TorrentEngine.applyPrefs(prefs)
        }
    }
    SettingsCard {
        CardTitle("功能开关")
        SettingsSwitch("启用 DHT 网络", dht) {
            dht = it
            prefs.edit().putBoolean("bt_dht", it).apply()
            TorrentEngine.applyPrefs(prefs)
        }
        SettingsSwitch("顺序下载", sequential) {
            sequential = it
            prefs.edit().putBoolean("bt_sequential", it).apply()
        }
        SettingsSwitch("边下边播（优先播放位置分片）", streaming) {
            streaming = it
            prefs.edit().putBoolean("bt_stream", it).apply()
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "下载/上传限速、最大连接数与 DHT 会实时应用到正在运行的 BT 会话；顺序下载对之后新添加的任务生效。",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted
        )
    }
}

@Composable
private fun NetworkTab(prefs: android.content.SharedPreferences) {
    var timeout by remember { mutableStateOf(prefs.getString("net_timeout", "20 秒") ?: "20 秒") }
    var concurrency by remember { mutableStateOf(prefs.getString("net_concurrency", "2") ?: "2") }
    var httpsOnly by remember { mutableStateOf(prefs.getBoolean("net_https_only", true)) }

    SettingsCard {
        CardTitle("来源请求")
        OptionGroup(
            title = "请求超时",
            options = listOf("10 秒", "20 秒", "30 秒"),
            value = timeout
        ) {
            timeout = it
            prefs.edit().putString("net_timeout", it).apply()
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        OptionGroup(
            title = "单源并发数",
            options = listOf("1", "2", "3"),
            value = concurrency
        ) {
            concurrency = it
            prefs.edit().putString("net_concurrency", it).apply()
        }
    }
    SettingsCard {
        CardTitle("安全")
        SettingsSwitch("仅允许 HTTPS 来源", httpsOnly) {
            httpsOnly = it
            prefs.edit().putBoolean("net_https_only", it).apply()
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "不执行来源返回的脚本；不读取、不保存第三方账号密码与 Cookie。",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted
        )
    }
}

@Composable
private fun AboutTab() {
    SettingsCard {
        Text("SourceHub", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("版本 0.3.21", style = MaterialTheme.typography.bodySmall, color = TextMuted)
        Spacer(Modifier.height(8.dp))
        Text(
            "源、BT、网盘链接的聚合管理与搜索下载工具。",
            style = MaterialTheme.typography.bodyMedium
        )
    }
    SettingsCard {
        CardTitle("使用提示")
        Text(
            "1. App 不预置任何来源，所有来源由用户自行添加。\n" +
                "2. 仅用于开源、公版、CC 授权或发布方明确允许检索和下载的内容。\n" +
                "3. BT 属于 P2P 协议，下载时本机也会向其他节点上传数据。\n" +
                "4. 网盘模块只保存链接与提取码，不做账号登录、Cookie 抓取或自动转存。",
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
            lineHeight = 20.sp
        )
    }
}

@Composable
private fun OptionGroup(
    title: String,
    options: List<String>,
    value: String,
    onChange: (String) -> Unit
) {
    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
    options.forEach { option ->
        SettingsOption(option, value == option) { onChange(option) }
    }
}

@Composable
private fun SettingsSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Switch(checked = checked, onCheckedChange = onChange)
        Spacer(Modifier.width(12.dp))
        Text(label)
    }
}

@Composable
private fun SettingsOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}
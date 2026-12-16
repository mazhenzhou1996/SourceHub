package com.example.sourcehub

import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat

@Composable
internal fun SourceHubApp() {
    val context = LocalContext.current
    val prefs = remember { Prefs.get(context) }
    var sectionName by rememberSaveable { mutableStateOf(HubSection.SOURCES.name) }
    val section = runCatching { HubSection.valueOf(sectionName) }.getOrDefault(HubSection.SOURCES)
    var menuOpen by remember { mutableStateOf(false) }
    var generalOrientation by remember { mutableStateOf(generalOrientationMode(prefs)) }
    // 源模块内部路由：list（来源列表） / search（聚合搜索） / category（站点分类资源） / detail（资源详情） / reader（阅读）
    var sourceRoute by rememberSaveable { mutableStateOf("list") }
    // 源页面底部导航：shelf（书架） / sources（源管理） / settings（设置）
    var sourceTab by rememberSaveable { mutableStateOf("sources") }
    // 详情页来源，返回时回到对应页面：search / category / shelf
    var detailOrigin by remember { mutableStateOf("search") }
    val onOrientationChange: (String) -> Unit = { mode ->
        generalOrientation = mode
        prefs.edit().putString(KEY_GENERAL_ORIENTATION, mode).apply()
        applyOrientationMode(context, mode)
    }

    LaunchedEffect(Unit) {
        applyOrientationMode(context, generalOrientation)
        TorrentEngine.init(context)
        TorrentEngine.applyPrefs(prefs)
        StreamServer.start(context)
    }

    LaunchedEffect(generalOrientation) {
        applyOrientationMode(context, generalOrientation)
    }

    BackHandler(
        enabled = menuOpen || (section == HubSection.SOURCES && sourceRoute != "list")
    ) {
        when {
            menuOpen -> menuOpen = false
            section == HubSection.SOURCES && sourceRoute == "reader" -> sourceRoute = "detail"
            section == HubSection.SOURCES && sourceRoute == "detail" -> sourceRoute = detailOrigin
            section == HubSection.SOURCES && sourceRoute == "category" -> sourceRoute = "list"
            section == HubSection.SOURCES && sourceRoute == "search" -> sourceRoute = "list"
        }
    }

    // 状态栏在蓝色顶栏之上用浅色图标；底部是浅色内容区，导航栏图标用深色。
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = true
        window?.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) window?.isNavigationBarContrastEnforced = false
        onDispose {
            controller?.isAppearanceLightStatusBars = true
            controller?.isAppearanceLightNavigationBars = true
        }
    }

    Box(Modifier.fillMaxSize()) {
        key(section) {
            when (section) {
                HubSection.SOURCES -> when (sourceRoute) {
                    "search" -> SearchScreen(
                        onBack = { sourceRoute = "list" },
                        onMenu = { menuOpen = true },
                        onOpenDetail = {
                            detailOrigin = "search"
                            sourceRoute = "detail"
                        }
                    )
                    "category" -> CategoryScreen(
                        onBack = { sourceRoute = "list" },
                        onMenu = { menuOpen = true },
                        onOpenDetail = {
                            detailOrigin = "category"
                            sourceRoute = "detail"
                        }
                    )
                    "detail" -> ResourceDetailScreen(
                        onBack = { sourceRoute = detailOrigin },
                        onMenu = { menuOpen = true },
                        onSearchRelated = { keyword ->
                            detailOrigin = "search"
                            SearchSession.launch(keyword, null, null, contentOnly = true)
                            sourceRoute = "search"
                        },
                        onOpenReader = { sourceRoute = "reader" }
                    )
                    "reader" -> ReaderScreen(
                        onBack = { sourceRoute = "detail" },
                        onMenu = { menuOpen = true }
                    )
                    else -> {
                        val bottomBar: @Composable () -> Unit = {
                            SourceBottomBar(
                                current = sourceTab,
                                onSelect = { sourceTab = it }
                            )
                        }
                        when (sourceTab) {
                            "shelf" -> BookshelfScreen(
                                onMenu = { menuOpen = true },
                                onOpenDetail = { book ->
                                    detailOrigin = "shelf"
                                    SearchSession.detail = book
                                    sourceRoute = "detail"
                                },
                                onSearch = {
                                    detailOrigin = "shelf"
                                    SearchSession.launch("", null, null, contentOnly = true)
                                    sourceRoute = "search"
                                },
                                bottomBar = bottomBar
                            )
                            "subscribe" -> SubscriptionScreen(
                                onMenu = { menuOpen = true },
                                onOpenCollection = { name ->
                                    SourceExpandRequest.name = name
                                    sourceTab = "sources"
                                },
                                onSearchRepo = { name ->
                                    SearchSession.launch("", null, onlyCollection = name, contentOnly = true)
                                    sourceRoute = "search"
                                },
                                bottomBar = bottomBar
                            )
                            "settings" -> SettingsScreen(
                                generalOrientation = generalOrientation,
                                onGeneralOrientationChange = onOrientationChange,
                                onMenu = { menuOpen = true },
                                sourceOnly = true,
                                bottomBar = bottomBar
                            )
                            else -> SourcesScreen(
                                onMenu = { menuOpen = true },
                                onOpenCategory = { site, category ->
                                    CategorySession.source = site
                                    CategorySession.category = category
                                    sourceRoute = "category"
                                },
                                bottomBar = bottomBar
                            )
                        }
                    }
                }
                HubSection.BT -> BtScreen(onMenu = { menuOpen = true })
                HubSection.CLOUD -> CloudScreen(onMenu = { menuOpen = true })
                HubSection.SETTINGS -> SettingsScreen(
                    generalOrientation = generalOrientation,
                    onGeneralOrientationChange = onOrientationChange,
                    onMenu = { menuOpen = true }
                )
            }
        }
        MainMenuOverlay(
            open = menuOpen,
            current = section,
            onClose = { menuOpen = false },
            onSelect = { selected ->
                sectionName = selected.name
                menuOpen = false
            }
        )
    }
}
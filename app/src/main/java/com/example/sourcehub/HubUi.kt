package com.example.sourcehub

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex

// 和 MediaHub 相同的顶栏蓝；内容区用浅灰蓝底，白色卡片承载条目。
internal val ShelfBarBlue = Color(0xFF2F6BD8)
internal val PageBg = Color(0xFFF2F4F8)
internal val CardBorder = Color(0xFFE1E7F0)
internal val ChipBlueBg = Color(0xFFE8F0FE)
internal val TextMuted = Color(0xFF6B7686)

internal const val PREFS_NAME = "sourcehub_prefs"

internal object Prefs {
    fun get(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, 0)
}

/**
 * SourceHub 通用页面骨架：
 * 蓝色标题栏 + 白色标签/搜索区（同一个偏移整体折叠）+ 主体内容。
 * 交互规则与 MediaHub 对齐：搜索无输入时下滑自动收起、重置清空筛选和搜索。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HubScreen(
    title: String,
    onMenu: () -> Unit,
    onBack: (() -> Unit)? = null,
    showChips: Boolean,
    showSearchIcon: Boolean = true,
    searchOpen: Boolean,
    onToggleSearch: () -> Unit,
    onCollapseSearch: () -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    extraActions: (@Composable () -> Unit)? = null,
    searchPlaceholder: String = "搜索",
    queryInput: String,
    onQueryInputChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onClearQuery: () -> Unit,
    background: Color = PageBg,
    bottomBar: (@Composable () -> Unit)? = null,
    chips: @Composable () -> Unit = {},
    content: @Composable BoxWithConstraintsScope.(headerVisibleDp: Dp, headerScroll: HeaderScrollState) -> Unit
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val headerScroll = remember { HeaderScrollState() }

    // 点搜索后还没输入关键字就向下滑列表：自动收起搜索框。
    LaunchedEffect(headerScroll.downScrollTick) {
        if (headerScroll.downScrollTick > 0 && searchOpen && queryInput.isBlank()) {
            onCollapseSearch()
            keyboard?.hide()
        }
    }

    Scaffold(
        containerColor = background,
        topBar = {
            Box(
                Modifier.graphicsLayer {
                    translationY = headerScroll.offsetPx
                }
            ) {
                TopAppBar(
                    title = { Text(title, fontWeight = FontWeight.Bold) },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = ShelfBarBlue,
                        titleContentColor = Color.White,
                        navigationIconContentColor = Color.White,
                        actionIconContentColor = Color.White
                    ),
                    navigationIcon = {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                            }
                        } else {
                            IconButton(onClick = onMenu) {
                                Icon(Icons.Default.Menu, contentDescription = "主菜单")
                            }
                        }
                    },
                    actions = {
                        // 搜索图标放在操作按钮左边，点击展开/收起搜索框。
                        if (showSearchIcon) {
                            IconButton(onClick = onToggleSearch) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = "搜索",
                                    tint = if (searchOpen || queryInput.isNotEmpty()) {
                                        Color(0xFFFFE082)
                                    } else {
                                        Color.White
                                    }
                                )
                            }
                        }
                        extraActions?.invoke()
                        if (actionLabel != null && onAction != null) {
                            TextButton(
                                onClick = onAction,
                                colors = ButtonDefaults.textButtonColors(contentColor = Color.White)
                            ) { Text(actionLabel) }
                        }
                        if (onBack != null) {
                            IconButton(onClick = onMenu) {
                                Icon(Icons.Default.Menu, contentDescription = "主菜单")
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (bottomBar != null) bottomBar()
        }
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().background(background)) {
            val density = LocalDensity.current
            val statusBarDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
            val navBarDp = with(density) { WindowInsets.navigationBars.getBottom(density).toDp() }
            val fixedTopBarDp = 64.dp
            var chipsHeightPx by remember { mutableIntStateOf(0) }
            val measuredChipsDp = with(density) { chipsHeightPx.toDp() }
            val headerHeightDp = statusBarDp + fixedTopBarDp + measuredChipsDp
            val headerVisibleDp = (
                headerHeightDp + with(density) { headerScroll.offsetPx.toDp() }
            ).coerceAtLeast(0.dp)
            SideEffect {
                val fixedHeaderPx = with(density) { (statusBarDp + fixedTopBarDp).roundToPx() }
                val totalHeaderPx = fixedHeaderPx + chipsHeightPx
                headerScroll.heightPx = totalHeaderPx
                headerScroll.offsetPx = headerScroll.offsetPx
                    .coerceIn(-totalHeaderPx.toFloat(), 0f)
            }

            if (showChips || searchOpen) {
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        .zIndex(2f)
                        .fillMaxWidth()
                        .graphicsLayer { translationY = headerScroll.offsetPx }
                        .padding(top = statusBarDp + fixedTopBarDp)
                        .onSizeChanged { size ->
                            if (size.height > 0) chipsHeightPx = size.height
                        }
                        .clipToBounds()
                        .background(Color.White)
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    if (showChips) {
                        chips()
                    }
                    if (searchOpen) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = queryInput,
                                onValueChange = onQueryInputChange,
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                placeholder = { Text(searchPlaceholder) },
                                trailingIcon = {
                                    if (queryInput.isNotEmpty()) {
                                        TextButton(onClick = onClearQuery) { Text("清除") }
                                    }
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    onSubmitSearch()
                                    keyboard?.hide()
                                })
                            )
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    onSubmitSearch()
                                    keyboard?.hide()
                                },
                                shape = RectangleShape
                            ) { Text("搜索") }
                        }
                    }
                }
            }

            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = if (bottomBar != null) innerPadding.calculateBottomPadding() else navBarDp)
            ) {
                content(headerVisibleDp, headerScroll)
            }
        }
    }
}

internal enum class HubSection(val title: String, val icon: ImageVector) {
    SOURCES("源", Icons.Default.List),
    BT("BT", Icons.Default.PlayArrow),
    CLOUD("网盘", Icons.Default.Share),
    SETTINGS("设置", Icons.Default.Settings)
}

/** 左侧抽屉浮层：点外面任意位置收起。 */
@Composable
internal fun MainMenuOverlay(
    open: Boolean,
    current: HubSection,
    onClose: () -> Unit,
    onSelect: (HubSection) -> Unit
) {
    if (!open) return
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(10f)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose
            )
    ) {
        Surface(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .width(300.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp
        ) {
            Column(Modifier.fillMaxSize()) {
                // 抽屉头部沿用顶栏蓝，和主界面连成一体。
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(ShelfBarBlue)
                        .padding(start = 20.dp, end = 12.dp, top = 28.dp, bottom = 20.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "SourceHub",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        IconButton(onClick = onClose) {
                            Icon(Icons.Default.Close, contentDescription = "收起菜单", tint = Color.White)
                        }
                    }
                    Text(
                        "源 · BT · 网盘",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                }
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp)
                ) {
                    HubSection.entries.forEach { entry ->
                        MenuRow(
                            text = entry.title,
                            icon = entry.icon,
                            selected = entry == current
                        ) { onSelect(entry) }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text(
                        "仅用于公开、合法授权的资源。来源由用户自行添加，请遵守当地法律法规与平台条款。",
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun MenuRow(
    text: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
            )
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) ShelfBarBlue else TextMuted
        )
        Spacer(Modifier.width(16.dp))
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 18.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) ShelfBarBlue else MaterialTheme.colorScheme.onSurface
        )
    }
}

/** 列表页顶部常驻名称筛选框：输入即实时过滤，带一键清除。 */
@Composable
internal fun ListSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        shape = RectangleShape,
        textStyle = MaterialTheme.typography.bodyMedium,
        placeholder = { Text(placeholder) },
        trailingIcon = if (query.isNotEmpty()) {
            { TextButton(onClick = { onQueryChange("") }) { Text("清除") } }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
    )
}

/** 页面空状态。 */
@Composable
internal fun EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    buttonLabel: String? = null,
    onButton: (() -> Unit)? = null
) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
    ) {
        Box(
            Modifier
                .width(72.dp)
                .height(72.dp)
                .background(ChipBlueBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = ShelfBarBlue, modifier = Modifier.width(36.dp).height(36.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = TextMuted,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        if (buttonLabel != null && onButton != null) {
            Spacer(Modifier.height(16.dp))
            Button(onClick = onButton, shape = RectangleShape) { Text(buttonLabel) }
        }
    }
}
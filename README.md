# SourceHub · 源汇

**Sources, BT and cloud links, one hub. · 一个入口，检索与下载所有公开源。**

SourceHub 是一个面向 Android 平板的源 / BT / 网盘链接聚合搜索与下载工具，把可配置的阅读源、BT 索引和网盘分享链接集中到同一套界面里检索、下载与边下边播。应用不预置任何来源，所有站点与规则由用户自行添加。

- 当前版本：**0.3.21（versionCode 24）**
- 应用包名：`com.example.sourcehub`
- 界面语言：中文
- 最低系统：Android 8.0（API 26）
- 目标 SDK：35

## 安装

<https://github.com/mazhenzhou1996/SourceHub/releases>

每个版本单独建一个 Release，历史版本全部保留，不覆盖、不删除；安装包文件名不带 `debug` 后缀。

## 功能概览

### 源（阅读 / 索引站点）

- 左侧抽屉进入「源」页，底部导航为 **书架 / 源管理 / 订阅 / 设置**。
- 支持 OPDS / RSS / BT 索引 / JSON 索引 / 网盘 / 其他类型，来源地址支持 `{query}` 占位符。
- 书源规则引擎复用 Legado 风格规则：`searchUrl` 模板、JSONPath 子集、CSS 选择器（jsoup，`@attr`/`@html`）、XPath、正则、`##` 替换与 `@js:` 脚本（Rhino，内置 `java.ajax(url)`、`baseUrl`、`key`、`page`、`result`）。
- 聚合搜索通过协程 + 信号量并发，带超时控制、按做种数排序并去重，逐源显示条数 / 超时 / 错误状态。
- 搜索结果进详情页：封面、来源、分类、大小、做种数、发布时间与简介；点击作者或标签自动发起关联搜索。
- **源管理**：合集名称 → 站点 → 分类 → 资源列表逐级展开；顶部常驻搜索框按合集名 / 站点名筛选；管理模式下才显示启停开关与删除按钮，删除分站点需二次确认。
- **订阅**：只管理订阅源（仓库 / 合集）本身，不展开分站点；可整源启停（联动其下全部分站点）或整库删除（二次确认）；每条订阅源带单源搜索入口。
- 「添加源」位于设置页顶部：不选类型，粘贴仓库链接 / 书源 JSON，或通过「+」选择本地 JSON 文件；名称与类型自动从书源识别。

### BT 与 HTTP 下载

- BT 页底部双导航：**书架 / 下载**。
- **书架**按任务分文件夹展示：每个 BT / 直链任务对应一个文件夹，点击展开；文件夹内是该任务的磁力 / 直链条目（长按复制）与已落盘文件，直链文件点击调起系统应用打开；`.part` 临时文件自动过滤。
- **下载页**任务列表：BT 任务（magnet / `.torrent` 地址）由 `TorrentEngine`（libtorrent4j）下载，覆盖元数据获取、状态轮询、做种 / 连接数、限速、DHT、顺序下载、暂停 / 继续 / 删除；HTTP 任务由 `HttpDownloadEngine` 断点续传，实时进度 / 速度、暂停 / 继续 / 删除。
- 任务卡片展示进度、已下载 / 总大小、上下行速率、**已用下载时长**与**预计剩余时间**（完成态显示总时长）。
- 任务持久化到 SharedPreferences（`kind` 区分 BT / HTTP），重启后自动恢复未完成任务。
- **边下边播**：`StreamServer` 在本机 127.0.0.1 起带 Range 的 HTTP 流；BT 按播放区间提升分片优先级并设置分片截止时间，等待分片完成后输出 206 / 200；HTTP 等待 `.part` 下载到请求位置后增量输出；多文件种子弹出文件选择，调用系统播放器。
- 状态标签筛选（获取元数据中 / 下载中 / 已暂停 / 已完成 / 失败）、名称 / 链接搜索与重置。

### 网盘

- 保存 / 删除分享链接与提取码，自动识别常见网盘。
- 直链文件提供「直链下载」；网盘分享页链接仅可打开 / 复制，不抓 Cookie、不登录、不自动转存。

### 设置

- 源模块内的设置只保留「添加源」入口，不显示通用 / 关于 / BT / 网络等其他分组。
- 全局设置：通用（屏幕方向、下载保存目录）、BT（限速 / 连接数 / DHT / 顺序下载 / 边下边播）、网络（超时 / 并发 / 仅 HTTPS）、关于。

## 界面设计

界面与交互借鉴 MediaHub：

- 蓝色顶部栏与白色标题、返回按钮。
- 白色标签 / 搜索区与顶栏共用同一个滚动偏移，整体折叠隐藏；回到顶部后恢复。
- 直角卡片、按钮与进度条控件。
- 书架、源管理、订阅、下载列表统一使用同款行组件与图标（文件夹 / 文件 / 链接）。
- 抽屉菜单在书架页与详情页持续显示。

## 0.3.21 更新内容

1. **BT 书架按任务分文件夹**
   - 每个 BT / 直链任务对应一个文件夹，点击展开；磁力 / 直链条目收进文件夹内部，长按复制；已落盘文件显示在同一文件夹内。
   - 子目录内不再重复出现同名文件夹；顶栏显示当前文件夹名，左上角可返回根目录。

2. **图标对齐 MediaHub**
   - 文件夹、文件、链接行统一使用 Material 扩展图标，替换原文字徽章。

3. **下载任务时长显示**
   - 任务卡片新增已用下载时长与预计剩余时间，完成态显示总时长。

## 工程结构

```text
SourceHub/
├─ app/src/main/java/com/example/sourcehub/
│  ├─ MainActivity.kt          入口与全局窗口配置
│  ├─ SourceHubApp.kt          根导航、源模块内路由与引擎启动
│  ├─ HubUi.kt                 HubScreen 页面骨架、抽屉、空状态
│  ├─ HeaderScroll.kt           头部整体折叠的嵌套滚动状态
│  ├─ AppOrientation.kt        屏幕方向
│  ├─ Model.kt                  ResourceItem / ResourceLink / SearchReport 等模型
│  ├─ SearchEngine.kt           OPDS / RSS / JSON 索引 / 书源适配器与并发聚合搜索
│  ├─ LegadoSource.kt           阅读书源 JSON 解析、规则引擎、搜索 / 目录 / 正文、导入
│  ├─ ReaderScreen.kt           书源正文阅读页与详情页目录 / 选集卡片
│  ├─ SearchScreen.kt           聚合搜索页与资源详情页
│  ├─ CategoryScreen.kt          站点分类资源列表
│  ├─ DownloadActions.kt        把链接变成 BT / HTTP 任务或网盘条目
│  ├─ SourcesScreen.kt          源管理（分站点分组 / 管理模式）与书源导入弹窗
│  ├─ SubscriptionScreen.kt     订阅页（订阅源仓库管理 / 整库删除）
│  ├─ ShelfScreen.kt            书架页与源页面底部导航栏
│  ├─ BtScreen.kt               BT / HTTP 任务页（书架 / 下载双栏、进度、时长、暂停、边下边播）
│  ├─ TorrentEngine.kt          libtorrent4j 封装
│  ├─ HttpDownloadEngine.kt     HTTP 断点续传下载
│  ├─ StreamServer.kt           本地 Range 流服务（边下边播）
│  ├─ CloudScreen.kt            网盘链接
│  ├─ SettingsScreen.kt         设置
│  └─ Util.kt                   剪贴板、外部链接、调用播放器
├─ app/src/main/res/            自适应图标（蓝色底 + 白色节点）
├─ gradle/wrapper/              Gradle Wrapper
└─ app/build.gradle.kts         版本号、SDK 与依赖配置
```

## 从源码构建

推荐环境：

- JDK 17
- Android SDK，Compile SDK 35
- Gradle 8.10.2（可使用项目 Wrapper）

Debug APK：

```bash
./gradlew assembleDebug
```

Windows PowerShell：

```powershell
.\gradlew.bat assembleDebug
```

构建产物位于：

```text
app/build/outputs/apk/debug/app-debug.apk
```

BT 页支持本地演示任务：进度 / 速率 / 做种 / 连接数由本地状态驱动，不连接 tracker / DHT、不拉取任何文件；演示任务不支持边下边播。

## 数据与隐私

- 应用不预置任何来源，也不要求注册账号。
- 来源规则、任务列表、书架与设置保存在本机应用私有 SharedPreferences。
- BT 属于 P2P 协议，下载时本机也会向其他节点上传数据。
- 网盘模块只保存链接与提取码，不做账号登录、Cookie 抓取或自动转存。

## 合规说明

- 阅读（Legado）书源只是通用规则解析器，App 不内置任何书源；用户需自行确保添加的书源指向公开、合法授权的内容。
- 仅用于开源、公版、CC 授权或发布方明确允许检索和下载的内容。
- 不得用于检索、下载或传播侵犯他人知识产权、违反当地法律法规的内容。

## 作者

silencesilme

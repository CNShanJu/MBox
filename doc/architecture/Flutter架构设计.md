# MBox Flutter 架构设计（Android + PC）

> 状态：架构评审稿 v1（2026-12-12）
> 定位：**架构唯一权威文档**。分层、模块、依赖、中控、端口、契约、门禁以本文为准；
> 页面、视觉、功能与交互见 [Flutter重构设计清单.md](Flutter重构设计清单.md)。
> 范围：Android 手机/平板 + Windows PC；iOS/macOS 为后续可扩展目标，不在 v1 实现。

---

## 0. 先看什么

### 0.1 一张图看懂

![MBox Flutter 架构图：模块与调用方向](Flutter架构图.png)

- 可交互版本：[Flutter架构图.html](Flutter架构图.html)（可切换“只看中控 / 只看数据层 / 只看插件层 / 只看平台适配”；**点击任意模块**查看职责、所在页面、谁用它、依赖谁、设计理由与一条真实链路）
- **视觉基线**：沿用现有 App 的主题与组件样式；`新版设计参考/` 只是功能与信息结构探索稿，**不是当前视觉**，也不作为 Flutter UI 的验收依据。
- 读图顺序：① 页面只拥有本屏状态 → ② 全局配置/备份/主题/长任务走 L3 → ③ 页面级取详情、起播可直接走 L2-S 契约 → ④ L2-S 通过 L2-D 的 `contracts/` 落数据，L2-D 是唯一碰 SQLite/文件的一层 → ⑤ 平台差异只在 L2-P → ⑥ 插件只认 L2-X 的扩展点，核心域不认识插件 → ⑦ 所有层只依赖 L0。

### 0.2 七个概念，先分清

| 概念 | 是什么 | 不是什么 | 例子 |
|---|---|---|---|
| 层（Layer） | 依赖方向的分级，决定“谁能 import 谁” | 不是一个具体目录 | L3 中控层 |
| 模块（Package） | 可独立编译、可单测的代码单元 | 不是页面 | `mbox_source` |
| 中心（Center） | 中控层内部的职责单元，各有窄接口 | 不是全局单例 | `ConfigCenter` |
| 端口（Port） | 由上层定义、下层实现的接口（依赖倒置） | 不是业务契约 | `ConfigStore` |
| 契约（Contract） | 领域能力对外的接口，跨包只认它 | 不是实现类 | `SourceDriver` |
| 仓储（Repository） | 数据访问接口，实现放在数据管理层 `impl/` | 不是 DAO，也不是表 | `HistoryRepository` |
| 扩展点（Extension Point） | 核心域暴露的稳定接口，插件实现它 | 不是插件本身 | `SubscriptionImporter` |

> 一句话：**层定方向，包定边界，中心定归属，端口做倒置，契约做解耦，仓储管数据，扩展点接插件。**

### 0.3 阅读顺序

| 你要定的事 | 看哪节 |
|---|---|
| 系统分几层、允许谁依赖谁 | §3、§5 |
| 有哪些包、各自负责什么 | §4 |
| 全局配置/信息/备份/长任务归谁 | §6 |
| 存储与平台能力怎么解耦 | §7、§13 |
| 插件/扩展点怎么接 | §8.6 + [Flutter插件系统设计.md](Flutter插件系统设计.md) |
| 领域能力暴露什么接口 | §8 |
| 启动、还原、切主题、播放落库怎么走 | §9 |
| 并发、取消、错误、日志怎么做 | §10、§11 |
| 怎么防止架构腐化 | §15、§16 |
| 先做什么、后做什么 | §17 |

---

## 1. 架构目标与原则

### 1.1 目标

1. **双端同核**：Android 与 Windows 共用同一套 Dart 业务代码、契约与组件，差异只在平台适配层。
2. **全局资产有唯一归属**：配置、主题、备份、更新、全局信息、长任务不允许散落在页面或存储实现里。
3. **页面足够轻**：页面只拥有“这一屏”的状态；不直接读文件/数据库、不创建线程、不编排跨域操作。
4. **可替换**：源引擎、播放内核、存储、传输、投屏都可在不改调用方的前提下替换实现。
5. **可测试**：领域与中控层不依赖 Flutter/平台；用端口 Fake 能跑完整成功/失败/回滚分支。
6. **可迁移**：老用户数据、主题、备份格式、源配置可平滑升级，失败可回滚。

### 1.2 八条原则

| # | 原则 | 落地方式 |
|---|---|---|
| P1 | 依赖单向 | 只允许 L5→L4→L3→L2→L1→L0；领域不得反向依赖中控 |
| P2 | 全局资产单写入口 | `ConfigCenter.update()`、`ThemeCenter.select()`、`BackupCenter`、`OperationCenter` |
| P3 | 契约先行 | 跨包只依赖抽象接口；实现放 internal/适配层 |
| P4 | 端口倒置 | 中控/领域定义端口，`data/platform` 实现，组合根注入 |
| P5 | 页面不越层 | feature 禁 import drift/dio/channel/中控 internal |
| P6 | 一切可取消 | 异步操作带 token/超时；页面销毁即取消；全局操作按安全点取消 |
| P7 | 双端差异下沉 | 平台差异只出现在 `platform`、`native`、`mbox_player_engines` 与 `mbox_source_host` |
| P8 | 不为分层而分层 | 不建空模块；模块因边界/复用/测试价值而存在 |

### 1.3 非目标

- 不做微服务化、不做多进程（Android 源宿主是唯一例外，出于崩溃隔离）。
- 不做通用插件框架，不对外提供 SDK。
- 不把 UI 状态塞进中控层；中控层不是全局 Redux store。
- 不为“以后可能用到”提前拆模块；先有边界，再有模块。

---

## 2. 系统上下文

```mermaid
flowchart LR
    U["用户<br/>Android / Windows"] --> APP["MBox 客户端"]
    APP --> S1["用户配置的源站<br/>CMS / JS / Jar / Py"]
    APP --> S2["直播源<br/>M3U / TXT"]
    APP --> LAN["局域网设备<br/>手机 / 平板 / PC"]
    APP --> TV["DLNA 电视 / 投屏设备"]
    APP --> UP["更新服务<br/>GitHub / Gitee 镜像"]
    APP --> OS["系统能力<br/>文件 / 通知 / PiP / 输入法 / WebView"]
```

**边界**：

- 客户端不生产内容，内容地址来自用户配置的源；源失效属于常态，必须有降级与换源路径。
- 无账号体系、无云同步；所有数据本地优先。
- 局域网与投屏是“本机服务的对外暴露”，默认只绑回环，用户显式开启才对外。
- 更新只做“检查 + 下载 + 提示安装”，不静默安装。

---

## 3. 分层架构

> 详细模块图见 §0.1（`Flutter架构图.png` / 可交互 HTML）。本节只定层、子层与职责，避免和总图重复。

| 层 | 子层 | 包 | 职责 | 不该做什么 |
|---|---|---|---|---|
| L0 | — | `mbox_core` | 纯模型、`Result/Failure`、端口接口、时钟/ID/算法 | 不依赖 Flutter、不依赖任何本仓包 |
| L1 | — | `core_network` `core_storage` `log`、`mbox_playback_api`、`mbox_player_engines` | 网络/存储/日志原语；播放契约；Media3 / mpv / system 引擎适配 | 不含业务会话/解析/重试；引擎不得反向依赖领域 |
| L2 | **L2-S 领域服务** | `mbox_source` `mbox_playback` `mbox_download` `mbox_transfer` `mbox_cast` `mbox_live` | 源、播放服务（会话/解析/轨道/重试）、下载、传输、投屏、直播 | 不依赖中控/页面/UI；不直接 import Media3/mpv |
| L2 | **L2-D 数据管理层** | `mbox_data` | 统一数据访问：contracts、schema/迁移、仓储实现、事务、查询、缓存、备份适配 | 不做 UI、不编排业务、不定义领域契约 |
| L2 | **L2-P 平台适配** | `platform`、`android_source_host` | channel、文件、通知、PiP、安全存储；Android 源宿主 | 不含业务规则；原生宿主不进入 Dart 分层 |
| L2 | **L2-X 插件层** | `mbox_extension_api`、`mbox_plugin` | 扩展点契约、插件安装/启用/更新、沙箱运行时、插件市场 | 不进核心域、不直接碰 DB/文件/UI；失败不影响主应用 |
| L3 | — | `mbox_control` | 配置、信息、长任务、备份、主题、生命周期、诊断、更新 | 不持有页面状态、不碰 Widget、不复制业务实体 |
| L4 | — | `features/*`、`mbox_patterns` | 页面与页面级 Controller；MBox 业务组件（海报卡/播放 HUD/剧集网格） | 不直接读文件/DB、不建线程池、不编排跨域写 |
| L5 | — | `apps/mbox_app` | 启动、路由、Shell、组合根 | 不写业务规则；只接线 |
| 外部 | — | `aurora_ui` | 独立可复用 UI Kit：tokens、通用组件、图标、动效 | 不依赖 MBox 任何包；可单独发布/给其他 App 用 |

**为什么 Media3 在 L1，不在 L2-S**：

- Media3 是**具体引擎**，不是业务能力；它只知道开流、解码、轨道、事件，不知道“换源”“重试”“记录历史”。
- L2-S 的 `mbox_playback` 是**播放服务**：会话、解析、换源、重试、轨道选择、进度；只依赖 `PlayerKernel` 契约和 `PlayerEngineFactory` 端口。
- 如果把 Media3 放进领域：换 mpv/系统内核要改领域；PC 端无法编译；领域单测被迫依赖 Android；这正是“库绑架业务”。
- 所以：`mbox_playback_api`（契约）与 `mbox_player_engines`（Media3/mpv/system 适配）在 L1；`mbox_playback` 在 L2-S；组合根按平台注入引擎。

**为什么 UI Kit 在外部，不在应用内**：

- `aurora_ui` 是**通用设计系统**：tokens、通用组件、图标、动效；不依赖 MBox 任何包、不读 MBox 配置、不含 MBox 文案。
- MBox 主题通过 `mbox_theme_bridge` 映射成 `AuroraThemeData`；MBox 业务组件（海报卡、播放 HUD、剧集网格）在 `mbox_patterns`，用 aurora 组件拼。
- 这样其他 App 可以直接依赖 `aurora_ui`，不用把 MBox 的业务、主题 JSON、资源一起搬过去。

**为什么数据管理层在 L2，不在 L1**：

- L1 是**技术能力**：SQLite 怎么打开、文件怎么原子写、HTTP 怎么发。它不知道“历史保留 70 条”“收藏片单”“旧库迁移”。
- L2-D 是**业务数据能力**：表结构、迁移、事务边界、查询聚合、缓存失效、备份导入导出、去重与保留。这些都带业务语义。
- 如果把仓储/迁移放进 L1，L1 就要依赖业务模型，破坏“基础设施不依赖业务”，也无法单独替换存储。

**特殊例外**：`native/android_source_host` 是 Android 独立进程，不属于 Dart 分层；通过 `SourceHostClient` 端口接入。

### 3.1 三条真实路径（从点击到落地）

| 用户动作 | 页面 → Controller | 调用链 | 写入 / 返回 |
|---|---|---|---|
| 首页点海报 | `HomePage` → `HomeController` | 首页推荐 `HomeRepository`；分类/推荐详情 `SourceRepository` → `SourceDriver` → `NetworkClient` | 返回 model → `HomeState.Ready` |
| 详情点播放 | `DetailPage` → `DetailController` | `SourceRepository.play` → `PlayInfo` → `PlaybackService` → `PlayerEngineFactory` → `PlayerKernel.open` | 事件流 → `PlaybackSessions` → 5s 心跳 → `HistoryRepository` |
| 设置里还原备份 | `SettingsPage` → `BackupController` | `OperationCenter.start(restore)` → `BackupCenter` → 8 域 import | 逐域校验 → 提交/回滚 → `InfoCenter.refreshHealth` |
| 切换主题 | `ThemePicker` → `ThemeController` | `ThemeCenter.select` → `ConfigCenter.update` → 背景预加载 | 全树通知，不重启；失败回退上一份 |

> 注意：前三步里，“读/播放”允许页面直达 L2；“还原/主题”属于全局写，必须经 L3。这就是 L4 两条通路的区别。

---

## 4. 模块清单

### 4.1 总表

| # | 包 / 目录 | 层 | 职责 | 允许依赖 | 对外契约 |
|---|---|---|---|---|---|
| 1 | `mbox_core` | L0 | 模型、Result、Failure、端口、工具、常量 | 无（仅 Dart SDK/轻量纯 Dart 包） | 纯 Dart API |
| 2 | `core_network` | L1 | Dio 客户端、拦截器、UA/Referer、证书策略、DoH | core | `NetworkClient` |
| 3 | `core_storage` | L1 | SQLite 打开、路径、原子文件、空间检测 | core | `DatabaseHandle`、`FileStore` |
| 4 | `log` | L1 | 日志接口、SQLite/文件 Sink、logcat 采集 | core | `LogStore` |
| 5 | `mbox_data` | **L2-D 数据管理** | 统一数据层：contracts、schema/迁移、仓储实现、事务、查询、缓存、备份适配 | core, core_storage, log | `contracts/` 下的 Repository / Store / UnitOfWork |
| 6 | `mbox_source` | L2-S 领域 | 源配置解析、CMS/JS 驱动、聚合搜索、广告过滤、HLS 净化 | core, core_network, log, data/contracts | `SourceRepository`、`SourceDriver`、`SourceHostClient` 端口 |
| 7 | `mbox_source_host` | L2-P 平台 | Android 源宿主 IPC 客户端实现 | core, mbox_source, extension_api | `SourceHostClient` / `ScriptRuntimeHost` 实现 |
| 8 | `mbox_playback` | L2-S 领域 | 播放服务：会话、解析、换源、重试、轨道、进度；引擎在 L1 | core, playback_api, log | `PlaybackService`、`PlaybackSessions` |
| 9 | `mbox_download` | L2-S 领域 | 下载队列、HLS 分片、断点、重封装 | core, core_network, log, data/contracts | `DownloadFacade` |
| 10 | `mbox_transfer` | L2-S 领域 | 备份 ZIP、导入导出、LAN 协议 | core, log | `TransferService` |
| 11 | `mbox_cast` | L2-S 领域 | DLNA 发现/控制、本机中继 | core, core_network | `CastService` |
| 12 | `mbox_live` | L2-S 领域 | 直播源解析、频道/分组 | core, core_network | `LiveService` |
| 13 | `mbox_control` | L3 | 中控层九中心 | core, mbox_theme, 领域契约, 自身端口 | 各中心窄接口 |
| 14 | `mbox_theme` | 横切 | 主题 spec、派生、JSON、背景规格（纯 Dart） | core | `ThemeSpec`、`ThemeCodec` |
| 15 | `aurora_ui` | **外部** | 独立可复用 UI Kit：tokens、通用组件、图标、动效 | Flutter（不依赖 MBox 任何包） | Widget API |
| 16 | `mbox_patterns` | L4 | MBox 业务组件：海报卡、Hero、统计卡、历史卡、剧集网格、播放 HUD | aurora_ui, core, mbox_theme | Pattern Widget API |
| 17 | `features/*` | L4 | 页面 + 页面 Controller | aurora_ui, mbox_patterns, theme, core, control, 领域契约, data/contracts | 路由入口 |
| 18 | `apps/mbox_app` | L5 | 启动、路由表、Shell、组合根 | 全部（仅 bootstrap/router/shell） | 可执行程序 |
| 19 | `platform` | L2-P 平台 | channel、SAF/文件、通知、PiP、安全存储、设备信息 | core | 端口实现 |
| 20 | `native/android_source_host` | — | Jar/Py/WebView 嗅探源宿主 | Android SDK + 现有 Kotlin 源实现 | IPC 协议 |
| 21 | `tools/*` | — | 图标生成、主题 parity、源 fixture、架构门禁 | 开发期任意 | CLI |

### 4.2 播放模块（L1 + L2-S）

| 包 | 层 | 职责 | 允许依赖 | 对外契约 |
|---|---|---|---|---|
| `mbox_playback_api` | L1 | `PlayerKernel`、`MediaRequest`、`PlayerEvent`、`TrackInfo`、`PlayerCapabilities`、`PlayerEngineFactory` | core | 纯 Dart 接口 |
| `mbox_player_engines` | L1 | Media3（Android）、media_kit/libmpv（Desktop）、系统播放器（Android fallback）适配；只实现 `PlayerKernel` | core, playback_api, log | `PlayerEngineFactory` 实现 |
| `mbox_playback` | L2-S | 播放服务：会话、地址解析、换源、重试、轨道选择、进度 | core, playback_api, log | `PlaybackService`、`PlaybackSessions` |

要点：

- **Media3 是引擎，不是领域**：换 mpv/系统内核不影响 `mbox_playback`，PC 端也不被 Android 依赖绑架。
- `mbox_playback` 只依赖 `PlayerKernel` 与 `PlayerEngineFactory` 端口；引擎由组合根按平台注入。
- 领域单测用 Fake Kernel；不需要 Android/Media3。
- `features/player_ui` 只依赖 `PlaybackService`/`PlaybackSessions` 状态，不 import Media3。

### 4.3 UI Kit 模块（可复用）

| 包 | 位置 | 职责 | 依赖 | 说明 |
|---|---|---|---|---|
| `aurora_ui` | 外部独立包/仓库 | 通用 tokens、32+ 通用组件、图标、动效、表单/浮层/表格 | Flutter only | 不依赖 MBox 任何包；可发布给其他 App |
| `mbox_theme_bridge` | 横切 | MBox `ThemePalette` → `AuroraThemeData` 映射 | `mbox_theme`、`aurora_ui` | 保留现有主题 JSON 语义 |
| `mbox_patterns` | L4 shared | MBox 业务组件：海报卡、Hero、统计卡、历史卡、剧集网格、播放 HUD | `aurora_ui`、core | 用通用组件拼，不写死颜色/字号 |

拆分口径：

- **通用组件进 `aurora_ui`**：按钮、输入、选择、导航、弹窗、抽屉、Toast、骨架、进度、空/错态、表格、Tabs、侧栏、窗口标题栏等。
- **MBox 业务组件进 `mbox_patterns`**：海报卡（3:4 + 角标）、Hero 横幅、观影数据卡、历史时间轴卡、选集网格、播放 HUD、手势层等。
- 其他 App 复用 `aurora_ui` 时，不需要 MBox 主题 JSON、资源、业务模型；只实现自己的 `AuroraThemeData`。
- `aurora_ui` 不 import `mbox_theme`、`mbox_core`、任何 feature；MBox 通过 bridge 适配。

### 4.4 插件层模块（L2-X）

| 包 | 层 | 职责 | 允许依赖 | 对外契约 |
|---|---|---|---|---|
| `mbox_extension_api` | L1 | 扩展点契约：SubscriptionImporter / FilterRuleProvider / ThemePackProvider / SubtitleProvider / ExportFormatProvider / ExtensionRegistry / PluginContext DTO | core | 纯 Dart 接口 |
| `mbox_plugin` | L2-X | 插件管理、Manifest 校验、权限代理、JS/Python 运行时、市场索引、安装/更新/回滚、注册表实现 | core, extension_api, data/contracts, log | `PluginManager`、`PluginMarketplace` |

**边界**：

- 核心域（source/theme/player/transfer）只依赖 `mbox_extension_api`，不 import `mbox_plugin`。
- 插件包只能依赖 `mbox_extension_api`、`data/contracts`、core；**不能** import feature/control/ui/drift。
- `mbox_plugin` 不渲染 UI；设置表单只接受 JSON Schema，由 `aurora_ui` 渲染。
- 插件代码、权限、崩溃状态、市场缓存归 `mbox_plugin`；全局安装/更新操作仍经 `OperationCenter`。

详见：[Flutter插件系统设计.md](Flutter插件系统设计.md)。

### 4.5 模块职责细化

**`mbox_core`**
- 领域模型（Vod、Episode、Source、PlaySession 等）。
- `Result<T, AppFailure>`、`AppFailure` 分类、`CancellationToken`、`Clock`、`IdGenerator`。
- 端口接口：`ConfigStore`、`SpaceInfo`、`DeviceInfo`、`NetworkStatus`、`SecureStore`、`FileAccess`。
- 不含：任何 Flutter import、任何具体网络/存储实现。

**`core_network` / `core_storage` / `log`**
- 只提供“能力”，不知道业务。
- `core_storage` 只做 SQLite 打开、路径、原子写、空间；**不建表、不做迁移**（迁移归 `mbox_data`）。
- `log` 只写不读业务；页面查询走 `DiagnosticsCenter`。

**`mbox_data`（L2-D 统一数据管理层）**

这是**所有持久化数据访问的唯一入口**，不是“顺手做适配”的边角包：

```
packages/mbox_data/
├─ contracts/            # 对外唯一可见：Repository / Store / UnitOfWork / DTO
│  ├─ history_repository.dart
│  ├─ favorite_repository.dart
│  ├─ download_task_repository.dart
│  ├─ local_progress_repository.dart
│  ├─ search_history_repository.dart
│  ├─ document_store.dart      # 源配置/主题等文档型数据
│  ├─ config_store.dart        # 配置端口实现
│  ├─ backup_store.dart        # 快照/ZIP 端口实现
│  └─ unit_of_work.dart        # 跨表事务边界
├─ schema/               # drift 表、索引、约束
├─ migrations/           # v1..vN、旧 Room 库映射、回滚点
├─ impl/                 # 仓储实现（internal，不导出）
├─ query/                # 历史分组、收藏筛选、统计聚合、计数
├─ cache/                # 内存/磁盘缓存、失效策略
├─ backup/               # 8 个备份域的 export/import 适配
└─ integrity/            # 去重、校验、保留/淘汰
```

职责：

1. **数据契约**：history/favorite/download/local/search 的 Repository，以及 `DocumentStore`、`UnitOfWork`；feature/control/领域只依赖 `contracts/`。
2. **Schema 与迁移**：drift 表、索引、版本链、旧 Room 库只读映射；升级失败可回滚。
3. **事务**：所有多表写走 `UnitOfWork`；禁止跨 Repository 各写一半。
4. **查询与聚合**：历史时间轴分组、收藏筛选、观影统计、计数；页面不做 N+1 拼装。
5. **缓存与保留**：缓存失效由数据层负责；历史 70 条、日志上限等保留策略在这里落地。
6. **备份适配**：8 个域的 export/import/validate；`BackupCenter` 只编排顺序与回滚，不碰表。
7. **完整性**：去重键、内容哈希、校验、异常修复；迁移/导入后做条数与进度核对。

红线：

- 只有 `mbox_data` 可以 import `drift` / `core_storage`；其他包一律不行。
- `impl/` 不导出；feature/control 只能 import `contracts/`。
- 数据层不依赖 feature/control/领域实现；领域通过 `contracts/` 或自身端口使用数据能力。
- 禁止在 UI 拼 SQL、直接开表、直接读文件。

**`mbox_source`**
- 源配置解析（JSON/CMS/批次/指纹）、源快照、聚合搜索、广告过滤、m3u8 净化。
- 驱动：CMS（纯 Dart）、JS（QuickJS FFI）、Host（Android 宿主，经端口）。
- 只暴露契约；`ApiConfig` 之类的全局单例不进入新架构。

**`mbox_playback` / `mbox_playback_api` / `mbox_player_engines`**
- `mbox_playback_api`（L1）：`PlayerKernel`、`MediaRequest`、`PlayerEvent`、`TrackInfo`、`PlayerCapabilities`、`PlayerEngineFactory`；纯 Dart。
- `mbox_player_engines`（L1）：Media3 / media_kit-libmpv / 系统播放器适配，只实现 `PlayerKernel`，不含业务。
- `mbox_playback`（L2-S）：播放服务，负责会话、地址解析、换源、重试、轨道、进度；只依赖 api 与 engine factory 端口。
- `PlaybackSessions` 只注册“谁在播”，不控制播放；字幕/音轨/缩放/缓存通过能力对象暴露，不泄漏内核类型。

**`mbox_download` / `mbox_transfer` / `mbox_cast` / `mbox_live`**
- 各自一个 Facade，内部实现 internal。
- 进度/状态用 Stream 暴露；不依赖页面。
- `transfer` 只负责 ZIP 与 LAN 传输，不决定备份顺序（归 `BackupCenter`）。

**`mbox_plugin` / `mbox_extension_api`（L2-X）**

- `mbox_extension_api`：只放扩展点接口与 DTO，纯 Dart；核心域与插件都依赖它，避免互相认识。
- `mbox_plugin`：Manifest 解析、签名/哈希校验、权限代理、Pack/JS/Python 运行时、市场索引、安装/更新/回滚、扩展注册表。
- 插件类型：`pack`（无代码）、`script`（runtime=js 双端沙箱 / runtime=python 仅 Android 源宿主）、`native`（P2，默认禁用）。
- 插件**不直接**访问 DB/文件/网络/UI；一律经 `PluginContext` 能力代理。
- 插件失败隔离：JS 独立 isolate、Python 独立进程、崩溃 3 次自动禁用、启动安全模式。

**`mbox_control`**
- 见 §6。它是编排层，不是业务实现层。

**`aurora_ui` / `mbox_theme_bridge` / `mbox_patterns`**
- `aurora_ui`：独立可复用 UI Kit，不依赖 MBox 任何包、不读 MBox 配置、不含 MBox 文案；主题走 `AuroraThemeData`。
- `mbox_theme_bridge`：把 MBox `ThemePalette`（12 键 + 圆角）映射成 `AuroraThemeData`，保留现有主题 JSON。
- `mbox_patterns`：MBox 业务组件（海报卡、Hero、统计卡、历史卡、剧集网格、播放 HUD），用 aurora 组件拼。
- 其他 App 只依赖 `aurora_ui`，不需要 MBox 主题/资源/业务模型；`aurora_ui` 可独立发版。

**`features/*` / `apps/mbox_app`**
- feature 内部分 `page/`、`controller/`、`widgets/`；Controller 用 Riverpod。
- app 只做启动、路由、Shell、组合根；组合根是唯一“认识所有人”的地方。

---

## 5. 依赖规则与允许依赖

### 5.1 方向规则

```
apps/mbox_app
   ↓
features/*  ──────────────┬──────────────┐
   ↓                      │              │
mbox_control              │ 页面级用例     │ 只读数据契约
   ↓                      │ 调领域契约     │ （history/favorite）
L2-S 领域服务 ←───────────┘              │
   ↓                                     │
L2-D 数据管理层 ←─────────────────────────┘
   ↓
L1 基础设施
   ↓
L0 mbox_core
```

- **全局资产写操作**（配置、主题、备份、更新、源切换、清库）只能经中控层。
- **页面级读/播放控制**（取详情、起播、暂停、选集）允许 feature → 领域契约。
- **所有持久化访问**只能经 L2-D 的 `contracts/`；feature/领域/中控都不碰 drift、表、文件。
- 领域层只向外发事件，不调用中控层；中控层订阅事件做聚合。

### 5.2 允许依赖表（比矩阵好读）

| 包 | 允许依赖 | 关键约束 |
|---|---|---|
| `mbox_core` | — | 纯 Dart；不依赖 Flutter、不依赖本仓任何包 |
| `core_network` | `core` | 只做网络能力，不做业务 |
| `core_storage` | `core` | 只做 DB/文件原语，不建表不迁移 |
| `log` | `core` | 只写不读业务 |
| `mbox_theme` | `core` | 纯 Dart，不依赖 Flutter |
| `aurora_ui` | Flutter only | 不依赖 MBox 任何包；可独立发布/复用 |
| `mbox_theme_bridge` | `mbox_theme`、`aurora_ui` | 只做主题映射，不含业务 |
| `mbox_patterns` | `aurora_ui`、`core` | MBox 业务组件，不碰数据/中控 |
| `mbox_playback_api` | `core` | 纯 Dart 播放契约，不依赖引擎 |
| `mbox_player_engines` | `core`、`playback_api`、`log` | 只实现引擎适配，不含会话/换源/重试 |
| `mbox_playback` | `core`、`playback_api`、`log`、`extension_api` | 只依赖契约；引擎由组合根注入 |
| `mbox_data` | `core`、`core_storage`、`log` | **唯一**允许 import drift/core_storage 的包；只导出 `contracts/` |
| `mbox_source` | `core`、`core_network`、`log`、`data/contracts`、`extension_api` | 配置/文档存储走 contracts，不碰 drift |
| `mbox_extension_api` | `core` | 纯 Dart 扩展点接口；不依赖 Flutter/插件实现 |
| `mbox_download` | `core`、`core_network`、`log`、`data/contracts` | 任务持久化走 contracts，不碰 drift |
| `mbox_transfer` | `core`、`log`、`extension_api` | 导出格式扩展点走 extension_api |
| `mbox_cast` | `core`、`core_network` | 只出快照 URL/headers |
| `mbox_live` | `core`、`core_network` | 直播源不参与点播搜索 |
| `mbox_plugin` | `core`、`extension_api`、`data/contracts`、`log` | 插件运行时/市场/注册表；不碰 feature/control/ui/drift |
| `mbox_control` | `core`、`mbox_theme`、领域契约、自身端口、`extension_api`、`mbox_plugin/contracts` | 不依赖 data 实现/features/ui/插件实现 |
| `features/*` | `aurora_ui`、`mbox_patterns`、`mbox_theme_bridge`、`core`、`mbox_control`、领域契约、`data/contracts`、`mbox_plugin/contracts` | 插件页只读 contracts，不碰运行时/沙箱 |
| `apps/mbox_app` | 全部 | 仅 `bootstrap/`、`router/`、`shell/` |

> 一句话记法：**UI 只用 aurora_ui/mbox_patterns/bridge/control/契约/数据契约/插件契约；领域只用 core/基础设施/数据契约/扩展点；中控只用契约/端口；数据层只管 contracts→impl；插件层只认 extension_api + data/contracts；播放服务只认 playback_api，引擎在 L1；只有组合根认识所有人。**

### 5.3 十七条禁止边（附原因）

| # | 禁止 | 原因 |
|---|---|---|
| F1 | `features → data/impl` / drift | 页面绕过契约直读表，迁移/替换失控 |
| F2 | `features → core_network` / `core_storage` | 页面自建客户端/文件访问，破坏证书/空间策略 |
| F3 | `features → 平台 channel 实现` | 平台差异泄漏到 UI，PC 端无法编译/运行 |
| F4 | `features → mbox_control/internal` | 中控内部实现被页面绑定，无法演进 |
| F5 | `control → mbox_data`（任何路径） | 中控依赖具体存储，端口失效 |
| F6 | `control → features` / UI 包 | 反向依赖，环 |
| F7 | 领域 → `control` | 领域被全局治理绑架，无法独立测试 |
| F8 | 领域 → `features` / UI 包 | 业务层依赖界面，环 |
| F9 | `aurora_ui → MBox 业务/数据/主题包` | 设计系统被 MBox 污染，失去复用价值 |
| F10 | `theme → Flutter/业务` | 主题纯逻辑无法单测，且被 UI 反向绑定 |
| F11 | 领域 → `data/impl` | 只能依赖 `data/contracts` 或自身端口，不能碰表 |
| F12 | `data → 领域/中控/页面` | 数据层反向依赖，形成环；数据层只能向下依赖 core/基础设施 |
| F13 | 领域 → `mbox_plugin` 实现 | 核心域只认 `extension_api`，不认插件运行时 |
| F14 | `mbox_plugin → features/control/UI/领域实现/drift` | 插件层不能反向依赖宿主内部；只能 `extension_api` + `data/contracts` |
| F15 | `features → mbox_plugin` 运行时/沙箱 | 插件页只读 `contracts`，不能直接执行/管理运行时 |
| F16 | `mbox_playback → Media3/mpv/平台 channel` | 播放服务必须与具体引擎解耦；引擎只在 `mbox_player_engines` |
| F17 | `mbox_patterns → 数据/中控/网络` | 业务组件只做展示与交互，不读数据、不发请求 |

### 5.4 强制手段

1. **pubspec 层面**：禁止边对应的包**不写进依赖**，从根上编译不过（最强）。
2. **custom_lint**：
   - `avoid_material_import`
   - `avoid_feature_infra_import`
   - `avoid_control_data_import`
   - `avoid_domain_control_import`
   - `avoid_internal_import`
3. **CI 脚本** `tools/arch_check.dart`：扫描 import，输出 `path:line + 规则号`，命中即失败。
4. **组合根白名单**：只有 `bootstrap/`、`router/`、`shell/` 允许全量依赖，脚本按目录放行。

---

## 6. 中控层（Control Plane）

### 6.1 为什么需要

现有 Android 实现的全局职责是散的：配置在 `SystemConfig/PlayConfig/LiveConfig`，启动在 `AppStartupCoordinator`，主题在 `ThemeRuntime`，备份编排在 `BackupDialog`，长任务在 `HeavyTaskUtil` 与各页 Handler。结果是：

- 没有唯一写入口，配置冲突与静默覆盖；
- 跨域操作（还原、导入、清库）写在页面里，页面一关就失联；
- 无法统一做互斥、进度、回滚、审计；
- 测试只能靠真机点。

Flutter 版把它们收敛为 **一个包、九个中心、各自窄接口**。

### 6.2 九个中心

| 中心 | 拥有的全局资产 | 关键接口 | 明确不管 |
|---|---|---|---|
| `AppKernel` | 启动阶段、就绪门禁、前后台、内部重启标记、全局锁 | `ready(phase)`、`bootPhase`、`restart(mark)` | 页面导航、业务初始化细节 |
| `ConfigCenter` | 全部配置键、schema、默认值、迁移 | `snapshot`、`read/watch`、`update`、`reset` | 业务字段计算 |
| `InfoCenter` | 全局信息只读投影 | `snapshot()`、`watchRuntime`、`watchHealth` | 历史/收藏/下载实体 |
| `OperationCenter` | 全局长任务、互斥、进度、审计 | `start(AppOperation)`、`watch(id)`、`cancel(id)` | 领域算法 |
| `BackupCenter` | 备份域、清单、快照、回滚 | `export()`、`restore()`、`listSnapshots()` | ZIP 字节、表结构 |
| `ThemeCenter` | 当前主题、草稿、背景生效 | `select()`、`commitDraft()`、`watch` | 颜色派生、组件绘制 |
| `SessionCenter` | 启动来源、开屏阶段、深链队列、播放会话注册 | `launchKind`、`deepLinks`、`registerSession()` | 播放控制、页面栈 |
| `DiagnosticsCenter` | 日志门控、崩溃摘要、自检 | `logs()`、`crashSummary`、`selfCheck()` | 日志页 UI |
| `UpdateCenter` | 更新渠道、检查、下载、安装编排 | `check()`、`download()`、`install()` | 分片下载实现 |

**中心协作图**（实线=调用，点线=事件订阅）：

```mermaid
flowchart LR
  subgraph UI[页面/Controller]
    P1[设置/主题]
    P2[源管理]
    P3[备份/还原]
  end
  subgraph CP[mbox_control]
    K[AppKernel]
    CFG[ConfigCenter]
    INFO[InfoCenter]
    OP[OperationCenter]
    BK[BackupCenter]
    TH[ThemeCenter]
    SE[SessionCenter]
    DG[DiagnosticsCenter]
    UP[UpdateCenter]
  end
  subgraph PORT[端口]
    CS[(ConfigStore)]
    BS[(BackupStore)]
    UI2[(UpdateInstaller)]
  end
  subgraph DOM[领域]
    REPO[各 Repository]
    SRC[SourceRepository]
  end
  P1 --> TH
  P1 --> INFO
  P2 --> OP
  P3 --> OP
  K --> CFG
  K --> TH
  K --> INFO
  OP --> BK
  OP --> UP
  OP --> SRC
  BK --> CFG
  BK --> REPO
  TH --> CFG
  CFG --> CS
  BK --> BS
  UP --> UI2
  REPO -.事件.-> INFO
  SRC -.事件.-> INFO
```

> 读法：页面只碰 `ThemeCenter / InfoCenter / OperationCenter` 三个入口；`OperationCenter` 负责编排，`BackupCenter` 才动数据；所有落盘都经 `ConfigStore / BackupStore` 端口。

### 6.3 包结构

```
packages/mbox_control/
├─ control_plane.dart        # Provider 聚合，不含业务逻辑
├─ kernel/
│  ├─ app_kernel.dart        # 启动阶段、门禁、前后台、内部重启
│  ├─ boot_phase.dart
│  └─ global_lock.dart
├─ config/
│  ├─ config_center.dart
│  ├─ config_key.dart        # ConfigKey<T>
│  ├─ config_schema.dart     # 版本/默认值/校验/备份域
│  └─ migrations/
├─ info/
│  ├─ info_center.dart
│  ├─ app_info.dart
│  ├─ runtime_status.dart
│  └─ health_summary.dart
├─ operation/
│  ├─ operation_center.dart
│  ├─ app_operation.dart
│  └─ operation_lock.dart
├─ backup/
│  ├─ backup_center.dart
│  ├─ backup_domain.dart
│  ├─ backup_manifest.dart
│  └─ restore_plan.dart
├─ theme/theme_center.dart
├─ session/session_center.dart
├─ diagnostics/diagnostics_center.dart
├─ update/update_center.dart
└─ ports/                    # ConfigStore / BackupStore / UpdateInstaller
```

### 6.4 AppKernel 启动阶段

| 阶段 | 内容 | 失败策略 |
|---|---|---|
| P0 | 错误边界、日志、崩溃摘要 | 最先执行；失败降级到最小 UI |
| P1 | 配置快照（同步） | 用内置默认并提示 |
| P2 | 主题应用 + 背景预加载 | 回退默认主题 |
| P3 | 数据库打开 + 迁移（异步） | 不阻断首页，进只读/引导 |
| P4 | 设备与能力探测 | 缺失能力降级 |
| P5 | 源快照（缓存优先） | 无源进引导 |
| P6 | 路由与 Shell 首帧 | 首页可交互 |
| P7 | 延迟：健康检查、更新、备份清理、统计预热 | 失败只记日志 |

- 页面不得假设 P3/P5 已完成，统一 `await kernel.ready(phase)`。
- 内部重启（切主题/换源/导入）写一次性标记；只有用户主动启动才触发开屏烟花、自动更新、首页“上次看到”。

### 6.5 ConfigCenter

**配置域**：

| 域 | 典型键 |
|---|---|
| `system` | 主题模式、选中主题、语言、忽略证书、无痕、首页模块开关 |
| `play` | 内核、解码、缩放、倍速、跳过片头尾、后台播放、缓存 |
| `download` | 并发、仅 Wi-Fi、限速、保存目录、外部下载器 |
| `live` | 当前直播源、密码、超时、常用频道 |
| `source` | 当前点播源、订阅指纹、批次顺序 |
| `lan` | 开关、端口、配对设备 |
| `update` | 渠道、最近检查时间、跳过版本 |
| `privacy` | 历史保留条数、统计开关、日志级别 |

**接口**：

```dart
abstract interface class ConfigCenter {
  ConfigSnapshot get snapshot;                  // 首帧同步可用
  T read<T>(ConfigKey<T> key);
  Stream<T> watch<T>(ConfigKey<T> key);
  Future<ConfigResult> update<T>(ConfigKey<T> key, T value);
  Future<ConfigResult> reset(ConfigScope scope);
}
```

**六条保证**：

1. 唯一写入口：校验 → 暂存 → 原子提交（tmp+rename）→ diff 事件 → 必要时审计。
2. 首帧不 await：启动读本地快照，校验/迁移异步补跑，失败回退上一份。
3. 反应式：跨页共享 `watch`，不轮询、不手工广播。
4. 迁移链：v1→vN 逐级迁移；未知键保留 `raw`；高版本拒绝并提示。
5. 范围重置：单键/单域/全部三级，全部需确认，返回“改了哪些键”。
6. 敏感项分离：配对令牌、证书例外走安全存储，不进备份、不进日志。

**禁止**：UI 直接读文件/SharedPreferences；同一键多写入口；校验失败静默夹取而不告知。

### 6.6 InfoCenter

只读投影，不是第二份数据库：

| 投影 | 内容 |
|---|---|
| `AppInfo` | 版本、构建号、渠道、commit、平台、设备型号、ABI、能力 |
| `RuntimeStatus` | 网络、存储、电量、前后台、语言、字号、窗口/断点 |
| `HealthSummary` | 源总数/正常/异常/最近刷新、下载、播放、更新、备份 |
| `ThemeStatus` | 当前主题 id/类型/跟随系统/背景模式 |

```dart
abstract interface class InfoCenter {
  InfoSnapshot snapshot();
  Stream<RuntimeStatus> get runtime;
  Stream<HealthSummary> get health;
  Future<void> refreshHealth();
}
```

- 只做聚合与节流（健康度最多 30s 一次）。
- 不持有历史/收藏/下载实体；页面计数问各自 Repository。

### 6.7 OperationCenter

所有“用户主动触发、跨域、耗时不可感知”的动作必须注册为 `AppOperation`：

| 操作 | 阶段 | 可取消 | 互斥组 |
|---|---|---|---|
| `restoreBackup` | 预检 → 快照 → 暂存 → 应用 → 校验 → 提交 → 清理 | 部分 | `data` |
| `importBackup` | 解析 → 兼容检查 → 预检 → 快照 → 应用 → 校验 | 部分 | `data` |
| `importSource` | 解析 → 校验 → 落盘 → 切换快照 → 健康刷新 | 是 | `source` |
| `clearData` | 确认 → 清理 → 校验 → 审计 | 否 | `data` |
| `applyTheme` | 解析 → 预加载背景 → 提交 → 通知 | 否 | `theme` |
| `checkUpdate` / `downloadUpdate` | 检查 → 下载 → 校验 → 安装 | 下载可取消 | `update` |
| `migrateData` | 备份旧库 → 映射 → 校验 → 切换 | 否 | `data` |
| `rebuildSourceCache` | 清理 → 重建 → 校验 | 是 | `source` |
| `installPlugin` / `updatePlugin` | 下载 → 验签/哈希 → 暂存 → 权限确认 → 原子切换 → 注册扩展 | 下载可取消 | `plugin` |
| `removePlugin` | 反注册 → 停运行时 → 删代码 → 保留数据（可选） | 否 | `plugin` |

**规则**：

1. 同互斥组只允许一个操作；冲突排队或明确拒绝，不并发写。
2. 操作是应用级的：页面切走不取消；UI 按 `operationId` 重新附着。
3. 前台必须可见：标题 + 阶段 + 百分比；结束给结果；禁止静默长任务。
4. 取消只在安全点生效；不可取消阶段提示“正在写入，请稍候”。
5. 超时（默认 10 分钟，迁移/还原可配 30 分钟）→ 失败并回滚。
6. 每个操作写审计日志（开始/阶段/结果/耗时/错误）。
7. 崩溃中断的操作，下次启动标记“上次未完成”，引导重试或回滚。

### 6.8 BackupCenter

**域注册表（顺序即依赖顺序）**：

| # | 域 | 内容 | 进备份 |
|---|---|---|---|
| 1 | `config` | 配置键（除敏感项） | ✅ |
| 2 | `subscription` | 订阅地址、批次、本地源包 | ✅ |
| 3 | `theme` | 用户主题 + 背景图 | ✅ |
| 4 | `favorite` | 收藏、片单 | ✅ |
| 5 | `history` | 历史、进度 | ✅ |
| 6 | `download` | 下载任务元数据 | ✅ |
| 7 | `local_progress` | 本地视频进度 | ✅ |
| 8 | `search_history` | 搜索历史 | ✅ |
| — | `logs` / `secure` | 日志、配对令牌、证书例外 | ❌ |

**导出**：

```
data 锁 → 空间预检 → 逐域收集到临时目录 → manifest（逐条 SHA-256 + 归档 SHA-256）
→ 原子移动 → 校验 → 释放锁 → 审计
```

**还原**：

```
解析 manifest → 兼容检查 → 空间预检 → 系统快照（1h 租约）
→ 逐域暂存并校验 → 原子提交（逐域回滚点）→ 校验条数/进度/指纹
→ 成功删本次快照 / 失败自动回滚 → 审计 + 逐域结果
```

**沿用旧口径**：快照按内容哈希去重；系统备份禁止手动删除；成功后删除该项；回滚恢复原键集合与数据库缺失状态；本机私有/鉴权/证书开关不跨备份；日志不复制不覆盖。

### 6.9 ThemeCenter

- 解析 `ThemeSpec` → `ThemePalette`（派生在 `mbox_theme`）。
- 草稿/提交两段式：编辑页改草稿，保存才提交；列表选择即时提交。
- 背景图预加载后切换，避免闪白；跟随系统亮暗无需重建页面。
- 失败回退上一份主题并提示；不静默半生效。

### 6.10 Session / Diagnostics / Update

- **SessionCenter**：判定用户主动启动 vs 内部重启；维护开屏阶段；深链队列（通知/更新/导入）；播放会话注册表（只注册，不控制）。
- **DiagnosticsCenter**：日志开关/级别/保留；崩溃摘要；自检（存储、数据库、源宿主、播放内核）；导出诊断包（不含隐私）。
- **UpdateCenter**：渠道（正式/预发布）、检查、下载、校验、安装编排；更新说明清洗；不静默安装。

### 6.11 中心协作

```
AppKernel ──启动──▶ ConfigCenter / ThemeCenter / InfoCenter
OperationCenter ──编排──▶ BackupCenter / UpdateCenter
BackupCenter ──读配置、逐域导入──▶ ConfigCenter / 各 Repository
InfoCenter ◀──订阅事件── 各领域服务
ThemeCenter ──写选择──▶ ConfigCenter
```

**禁止环形**：`ConfigCenter` 不知道 `BackupCenter`；`BackupCenter` 可读配置；`OperationCenter` 只编排不实现领域逻辑。

### 6.12 中控层红线

1. 不持有页面状态、不做 Widget、不做动画。
2. 不复制历史/收藏/下载实体，只拿聚合摘要。
3. 不提供 `ControlPlane.get()`；每个中心独立 Provider。
4. 不直接读文件/DB，一律经端口。
5. 所有跨域写操作必须经 `OperationCenter`。
6. 中心之间禁止环形调用。
7. 每个中心必须能用 Fake 端口在纯 Dart 单测里跑通（含失败/回滚分支）。

---

## 7. 端口与适配

| 端口 | 定义 | 实现 | 用途 |
|---|---|---|---|
| `ConfigStore` | `mbox_control/ports` | `mbox_data` | 配置快照读写、原子提交 |
| `BackupStore` | `mbox_control/ports` | `mbox_data`/`mbox_transfer` | 临时目录、快照、空间 |
| `BackupDomain` | `mbox_control/backup` | `mbox_data/backup` | 8 域 export/import/validate |
| `UpdateInstaller` | `mbox_control/ports` | `platform` | APK / Windows 安装 |
| `DocumentStore` | `mbox_data/contracts` | `mbox_data/impl` | 源配置、主题草稿、键值文档 |
| `UnitOfWork` | `mbox_data/contracts` | `mbox_data/impl` | 跨表事务边界 |
| `ExtensionRegistry` | `mbox_extension_api` | `mbox_plugin` | 扩展点注册/反注册/查询 |
| `PluginManager` | `mbox_plugin/contracts` | `mbox_plugin` | 安装/启用/更新/卸载/状态 |
| `PluginStore` | `mbox_data/contracts` | `mbox_data/impl` | 插件元数据、授权、崩溃计数 |
| `ScriptRuntimeHost` | `mbox_extension_api` | `android_source_host` | Python 插件执行（Android） |
| `SpaceInfo` | `mbox_core` | `platform` | 存储余量（1GB 预检口径） |
| `Clock` | `mbox_core` | `platform` | 可注入时间，统计与测试 |
| `DeviceInfo` | `mbox_core` | `platform` | 版本/型号/ABI/能力 |
| `NetworkStatus` | `mbox_core` | `platform` | 在线/类型/计量 |
| `SecureStore` | `mbox_core` | `platform` | 配对令牌、证书例外 |
| `FileAccess` | `mbox_core` | `platform` | SAF / 原生文件对话框 |
| `SourceHostClient` | `mbox_source` | `mbox_source_host` | Android 宿主 IPC |
| `PlayerHost` | `mbox_player_engines` | `platform channel` | Media3 纹理与事件 |

**三类“端口”别混**：

1. **中控端口**（`ConfigStore`/`BackupStore`/`UpdateInstaller`）：定义在中控，由 data/platform 实现，中控不 import 实现。
2. **数据契约**（`HistoryRepository`/`DocumentStore`/`UnitOfWork`）：定义在 `mbox_data/contracts`，由 `mbox_data/impl` 实现，feature/领域只 import contracts。
3. **扩展/插件契约**（`ExtensionRegistry`/`PluginManager`/`PluginContext`）：定义在 `mbox_extension_api` 或 `mbox_plugin/contracts`；核心域只认扩展点，不 import 插件实现。

**依赖倒置**：接口在 L0/L3/L2-D/L2-X，实现在 L1/L2；领域不 import 具体实现。单测全部用 Fake 端口。

---

## 8. 领域契约

### 8.1 基础类型

```dart
sealed class Result<T> { ... }          // Ok<T> / Err<T>
sealed class AppFailure { ... }         // 分类 + 用户文案 + retryable
class CancellationToken { ... }
```

- 契约只返回 `Future<Result<T>>` 或 `Stream<T>`；不向 UI 抛裸异常。
- 事件流必须可取消订阅；高频事件（进度）做节流。

### 8.2 源

```dart
abstract interface class SourceRepository {
  SourceSnapshot get snapshot;
  Stream<SourceSnapshot> get changes;
  Future<Result<void>> import(SourceImportRequest request);
  Future<Result<void>> activate(String sourceId);
  Future<HealthReport> refreshHealth();
}

abstract interface class SourceDriver {
  Future<Result<HomePage>> home(SourceContext ctx);
  Future<Result<CategoryPage>> category(SourceContext ctx, CategoryRequest req);
  Future<Result<VodDetail>> detail(SourceContext ctx, String vodId);
  Future<Result<List<SearchItem>>> search(SourceContext ctx, String keyword, int page);
  Future<Result<PlayInfo>> play(SourceContext ctx, PlayRequest req);
}
```

- 驱动不感知 UI、不写数据库、不读配置；`SourceContext` 带请求头快照与配置。
- 聚合搜索由 `SearchAggregator` 负责并发、分组、每源翻页；驱动只做单源。

### 8.3 播放

```dart
abstract interface class PlayerKernel {
  Future<Result<void>> open(MediaRequest request);
  Future<void> play();
  Future<void> pause();
  Future<void> seek(Duration position);
  Future<void> setSpeed(double speed);
  Stream<PlayerEvent> get events;
  Future<List<TrackInfo>> tracks();
  Future<void> selectTrack(TrackType type, String? id);
  Future<void> setScale(ScaleMode mode);
  PlayerCapabilities get capabilities;
}
```

- `PlayerKernel` 定义在 `mbox_playback_api`（L1），由 `mbox_player_engines` 的 Media3/mpv/system 实现；`mbox_playback`（L2-S）只依赖契约与 `PlayerEngineFactory`。
- `PlaybackSessions` 只注册当前会话（vodId/sourceId/episode/kernel），供通知/历史/InfoCenter 使用。
- 页面只依赖 `PlaybackService` / `PlaybackSession` 状态，不 import Media3/media_kit。

### 8.4 下载 / 传输 / 投屏 / 直播

- `DownloadFacade`：`enqueue/pause/resume/delete/observe`，内部调度、分片、重封装。
- `TransferService`：`packZip/unpackZip/serveLan`，不决定备份顺序。
- `CastService`：`discover/play/stop`，只出快照 URL/headers。
- `LiveService`：`groups/channels/resolve`，直播源不参与点播搜索。

### 8.5 事件规范

- 跨模块事件一律 typed `Stream`，禁止 EventBus。
- 事件只描述“发生了什么”，不携带可变对象；需要读取时回查 Repository。
- 高频流（播放进度、下载进度）必须 `distinct` + 节流。

### 8.6 扩展点与插件

核心域只认扩展点，不认插件：

| 扩展点 | 消费方 | 插件类型 | 说明 |
|---|---|---|---|
| `subscription.importer` | `mbox_source` 导入服务 | pack / js / py | 自定义订阅解析，返回 `ImportPlan`，不直接写库 |
| `filter.rules` | 过滤服务 | pack / js | 本地过滤规则，按 priority 合并 |
| `theme.pack` | `ThemeCenter` | pack | 主题包，走 ThemeCodec 校验后导入草稿 |
| `splash.pack` | `SessionCenter` | pack | 节日/节气开屏素材 |
| `source.template` | 源管理 | pack | 源配置模板 |
| `subtitle.provider` | 播放器字幕菜单 | js | 字幕搜索/解析 |
| `export.format` | `mbox_transfer` | js | 自定义导出格式 |

- 接口在 `mbox_extension_api`；实现在 `mbox_plugin`；消费方只查 `ExtensionRegistry`。
- 插件安装/更新/卸载走 `OperationCenter`（`plugin` 互斥组）；插件页面只读 `PluginManager` 契约。
- 插件不能直接访问 DB/文件/网络/UI；只能经 `PluginContext` 能力代理。
- 完整设计（manifest、权限、沙箱、市场、SDK）见 [Flutter插件系统设计.md](Flutter插件系统设计.md)。

---

## 9. 关键运行时流程

### 9.1 启动

```mermaid
sequenceDiagram
  autonumber
  participant App
  participant K as AppKernel
  participant C as ConfigCenter
  participant T as ThemeCenter
  participant D as mbox_data
  participant S as SourceRepository
  participant R as Router
  App->>K: boot()
  K->>C: loadSnapshot（同步）
  C-->>K: ConfigSnapshot
  K->>T: applyActiveTheme()
  T-->>K: palette + background ready
  K->>D: openAndMigrate（异步）
  K->>S: loadCachedSnapshot()
  K->>R: firstFrame()
  R-->>App: 首页可交互
  Note over K: P7 延迟：健康检查 / 更新 / 备份清理 / 统计预热
```

首页首帧后并行：源健康、更新检查、备份清理、统计预热；开屏期间只预取，不装配首页。

### 9.2 恢复备份

```mermaid
sequenceDiagram
  autonumber
  participant U as 设置页
  participant O as OperationCenter
  participant B as BackupCenter
  participant D as 8 个备份域
  participant I as InfoCenter
  U->>O: start(restore)
  O->>B: prepare()
  B->>B: 兼容检查 / 空间预检 / 系统快照
  loop 按依赖顺序逐域
    B->>D: import(domain)
    D-->>B: validate → 暂存结果
  end
  alt 全部通过
    B->>D: commit()
    B->>I: refreshHealth()
    B-->>O: success（逐域结果）
  else 任一失败
    B->>D: rollback(snapshot)
    B-->>O: failure（逐域原因）
  end
  O-->>U: 阶段进度 + 最终结果
```

### 9.3 切换主题

```
UI → ThemeCenter.select(id)
 → 解析 ThemeSpec（失败拒绝）
 → ConfigCenter.update(theme)
 → 预加载背景 → 通知全树 → 即时生效，不重启
```

### 9.4 导入订阅

```
UI → OperationCenter.start(importSource)
 → 解析（后台 isolate）→ 校验/去重/批次
 → SourceRepository 原子替换快照
 → InfoCenter 健康刷新 → 首页刷新
```

### 9.5 播放落历史

```mermaid
sequenceDiagram
  autonumber
  participant P as PlayerController
  participant K as PlayerKernel
  participant S as PlaybackSessions
  participant H as HistoryRepository
  participant I as InfoCenter
  P->>K: open(MediaRequest)
  K-->>P: prepared / position / ended 事件
  P->>S: register(session)
  loop 每 5s
    P->>H: saveProgress(position)
  end
  K-->>P: ended
  P->>H: finishSession(completed)
  H->>I: 聚合摘要变化（不复制历史实体）
```

### 9.6 搜索

```
SearchAggregator：4 并发、两波分发
 → 第一波全部启用点播源
 → 已返回源进入第二波（翻页/续查）
 → 按源分组、返回顺序追加、不按片名去重
 → 慢源 >8s 显示“仍在搜索”骨架
```

---

## 10. 并发与任务模型

| 工作 | 执行位置 | 约束 |
|---|---|---|
| UI / 动画 | 主 isolate | 单帧同步工作 <8ms；禁止 JSON/DB/图片解码 |
| 数据库 | drift 后台 isolate | 所有查询异步；禁止主线程 |
| 大 JSON 解析 | `Isolate.run` | 订阅/详情/备份清单 |
| JS 源 | 每源独立 isolate | 超时销毁重建；内存上限 |
| 下载 | 独立池（2–3） | 分片并发受控；写盘串行 |
| HLS 合并 | 独立任务 | 不阻塞下载队列 |
| 图片解码 | 引擎 | `cacheWidth` 限制尺寸 |
| 字幕解析 | isolate | 大 ASS 不占主线程 |

**TaskScheduler**：

- 优先级：`userBlocking` / `visible` / `background`。
- 每优先级有并发上限；队列有界，满则拒绝并返回可读错误。
- 所有任务带 `CancellationToken` + 超时；结果回写前校验 token。
- 禁止在 Widget 内 `Future.delayed` 轮询；禁止页面自建 isolate。

---

## 11. 错误处理与可观测性

### 11.1 失败分类

| 分类 | 示例 | 重试 |
|---|---|---|
| `network.timeout` | 连接/读超时 | 1 次退避重试 |
| `network.http` | 5xx | 1 次；仍失败换线路 |
| `source.invalid` | 配置错误/结构变更 | 不重试；提示换源/更新源 |
| `source.auth` | 401/403 | 有限续期后重试 |
| `source.region` | 地域限制 | 不重试；提示 |
| `parse.format` | JSON/HTML 结构不符 | 不重试；记录样本 |
| `storage.full` | 空间不足 | 不重试；引导清理 |
| `permission.denied` | 权限/SAF | 不重试；引导授权 |
| `player.decode` | 解码失败 | 换内核/软解/换源 |
| `player.source` | 地址失效 | 净化↔原地址互换一次 |
| `cancelled` | 用户取消/页面销毁 | 静默 |
| `unknown` | 其他 | 记录并提示 |

### 11.2 日志

- 业务日志：结构化字段（模块/级别/操作 id/耗时/结果），批量写 SQLite，2 万条上限。
- 错误流：Android logcat；PC 滚动文件（8MB×6）。
- 禁止 `print`；禁止把请求头/Cookie/令牌写日志。
- 全局长任务必须写审计日志（开始/阶段/结果）。

### 11.3 崩溃

- `FlutterError.onError` + `PlatformDispatcher.onError` + isolate error。
- 本地保存崩溃摘要（时间/版本/栈/最近操作 id），下次启动提示导出。
- Android 源宿主崩溃单独上报，不影响主进程。

---

## 12. 数据架构

### 12.1 统一数据管理层（L2-D）

`mbox_data` 是**所有持久化访问的唯一入口**，分六块：

| 块 | 职责 |
|---|---|
| `contracts/` | 对外唯一可见：Repository、DocumentStore、UnitOfWork、DTO |
| `schema/` | drift 表、索引、约束、外键 |
| `migrations/` | v1..vN、旧 Room 库映射、回滚点 |
| `impl/` | 仓储实现（internal，不导出） |
| `query/` | 历史分组、收藏筛选、统计聚合、计数 |
| `cache/` + `backup/` + `integrity/` | 缓存失效、8 域备份适配、去重/校验/保留 |

### 12.2 十条数据规则

1. **唯一入口**：只有 `mbox_data` 可以 import `drift` / `core_storage`。
2. **契约外露**：feature/control/领域只 import `contracts/`；`impl/` 不导出。
3. **单写者**：每类数据只有一个 Repository；跨表写走 `UnitOfWork`。
4. **事务边界**：多表写必须原子；禁止“写一半再补”。
5. **迁移可回滚**：升级前快照；失败不删旧库；旧 Room 库只读映射。
6. **保留策略**：历史 70 条、日志上限、缓存容量等在这里落地，不散在页面。
7. **查询下沉**：分组、筛选、统计由 `query/` 提供，页面不拼 N+1。
8. **缓存自治**：缓存失效、重建、去重由数据层负责，UI 不感知。
9. **备份适配**：8 域 export/import/validate 在这里；`BackupCenter` 只编排。
10. **完整性**：迁移/导入后做条数、进度、指纹核对；异常可修复。

### 12.3 其他

- **唯一真相**：每类资产只有一个 Repository；中控层只拿聚合摘要。
- **表与迁移**：表结构、索引、迁移链见设计清单 §16；本文只定规则。
- **备份**：8 域注册表，顺序与回滚点由 `BackupCenter` 决定。
- **插件**：插件代码不进备份；插件配置可选进备份，密钥/授权不进；卸载/重装由市场或 `.mboxplugin` 恢复。
- **日志**：独立库/文件，不参与备份。

---

## 13. 平台抽象

### 13.1 平台能力矩阵

| 能力 | Android | Windows |
|---|---|---|
| JSON/CMS 源 | ✅ | ✅ |
| JS 源 | ✅ | ✅ |
| Jar/Py 源 | ✅（宿主进程） | ❌ |
| 插件 pack / JS | ✅ | ✅ |
| 插件 Python | ✅（源宿主进程） | ❌ |
| 插件 native | P2 | P2 |
| WebView 嗅探 | ✅ | ✅（WebView2） |
| P2P/迅雷 | ✅ | ❌ |
| 播放内核 | `media3_engine`（+ system fallback） | `mpv_engine`（media_kit/libmpv） |
| PiP / 后台播放 | ✅ | ⚠️ 最小化/托盘（P2） |
| 本地视频 | MediaStore | 目录扫描 |
| 更新 | APK | 安装包/便携 ZIP |

### 13.2 Channel 边界

| Channel | 方向 | 内容 |
|---|---|---|
| `PlayerHost` | 双向 | 创建/控制/事件/轨道/纹理 |
| `SourceHost` | 双向 | jar/py 调用、嗅探、大结果走 socket |
| `ScriptRuntimeHost` | 双向 | Python 插件执行、沙箱结果/错误 |
| `FileAccess` | 双向 | SAF、原生文件对话框 |
| `Notification` | 单向 | 下载/播放/LAN 通知 |
| `UpdateInstaller` | 单向 | APK 安装 |
| `Logcat` | 单向 | 错误流采集 |
| `SecureStore` | 双向 | 令牌/证书例外 |
| `DeviceInfo` | 单向 | 版本/型号/ABI/能力 |

**规则**：channel 只在 `platform` 或对应领域包的 `platform/` 子目录；UI 不 import channel。

### 13.3 Android 源宿主

- 独立进程，复用现有 Kotlin `:spider` 实现；崩溃隔离。
- 按需启动，空闲 5 分钟退出；小参数走 MethodChannel，大结果走本地 socket。
- 仅回环 + 随机 token；不对外暴露端口。
- Python 插件复用该宿主执行（`ScriptRuntimeHost`），受限 builtins + 能力代理；崩溃不影响主进程。
- PC 无宿主，源管理/插件页标注“仅 Android”。

---

## 14. 安全与隐私

1. **密钥**：配对令牌、证书例外只进 `SecureStore`；不写日志、不进备份。
2. **局域网**：默认绑 `127.0.0.1`；配对码 6 位、限流、HttpOnly Cookie；关闭即停监听并清配对。
3. **ZIP**：条目名只用于识别，绝不当落盘路径；限制条目数与单条大小；解压到临时目录再按 hash 收录。
4. **路径**：所有下载/解压路径做目录穿越校验；下载完成做魔数校验。
5. **证书**：默认严格校验；“忽略证书错误”只由用户显式开启；分享/还原不得自动开启。
6. **权限**：最小权限；存储走 SAF；Android 11+ 不申请全盘权限。
7. **更新**：校验 SHA-256；Android 校验包名/签名；Windows 提示来源。
8. **隐私**：统计与日志全本地；无痕模式不写历史/统计；导出诊断包前脱敏。

---

## 15. 测试策略

| 层 | 内容 | 工具 |
|---|---|---|
| 契约测试 | 每个端口/领域契约的 Fake 与真实实现同套用例 | `flutter_test` |
| 单元 | 主题派生、进度、历史分组、收藏筛选、搜索聚合、备份哈希、HLS | `test` |
| Golden | 45 组件 × 明暗 × 3 断点 × 6 态 | `golden_toolkit` |
| Widget | 页面状态机、空/错态、多选、键盘导航 | `flutter_test` |
| 集成 | Android 模拟器、Windows 本地 | `integration_test` |
| 兼容 | 旧库迁移、旧主题、旧备份、新旧互导 | fixture |
| 架构 | import 规则、允许依赖表 | `arch_check` |
| 源 | 20–30 个 fixture 源的归一化快照 | CLI |

**测试数据**：全部 fixture 入库；不依赖线上源站；迁移 fixture 覆盖 Room schema 各版本。

---

## 16. 架构门禁

| # | 规则 | 验证 |
|---|---|---|
| G1 | features 禁 Material/Cupertino | custom_lint + CI |
| G2 | features 禁 drift/dio/channel、禁 `data/impl` | pubspec 不声明 + import 脚本 |
| G3 | features 禁 `mbox_control/internal` | custom_lint |
| G4 | control 禁 data 任何路径/features/ui | pubspec + CI |
| G5 | 领域禁 control/features/ui | pubspec + CI |
| G6 | `aurora_ui` 禁 MBox 业务/数据/主题包 | pubspec + CI |
| G7 | theme 纯 Dart | 分析器 + CI |
| G8 | 组合根白名单目录 | 目录级 import 脚本 |
| G9 | 无全局可变单例 | 评审 + lint（禁用 static mutable） |
| G10 | 全局长任务必须 `AppOperation` | 评审 + 用例覆盖 |
| G11 | 配置唯一写入口 | 评审 + 搜索 `ConfigStore.commit` 调用点 |
| G12 | 端口实现只在 data/platform/native | import 脚本 |
| G13 | 事件单向、无 EventBus | 依赖检查 |
| G14 | 每中心有 Fake 与失败分支单测 | 覆盖率门禁 |
| G15 | UI 不读文件/DB | 评审 + 禁用 API 列表 |
| G16 | 只有 `mbox_data` 可 import drift/core_storage | import 脚本（全仓扫描） |
| G17 | 领域/feature/control 禁 `data/impl` | import 脚本 |
| G18 | 多表写必须走 `UnitOfWork` | 评审 + 事务用例 |
| G19 | schema/迁移只允许在 `mbox_data` | 路径检查 + 评审 |
| G20 | 核心域禁 import `mbox_plugin`，只认 `extension_api` | import 脚本 |
| G21 | 插件禁 import feature/control/ui/drift/平台实现 | 插件包静态扫描 |
| G22 | 插件网络/文件/UI 只能经 `PluginContext` 代理 | 评审 + 沙箱用例 |
| G23 | 安装/更新必须验签、校验哈希、确认权限 | 安装用例 + 市场测试 |
| G24 | `mbox_playback` 禁 import Media3/mpv/channel | import 脚本 |
| G25 | `mbox_patterns` 禁数据/中控/网络 | import 脚本 |
| G26 | `aurora_ui` 可独立构建/发版，不依赖 MBox | 独立 CI + 依赖检查 |

---

## 17. 演进路线

| 阶段 | 架构重点 | 冻结内容 |
|---|---|---|
| M0 | UI 设计系统、主题 bridge、组件分层 | `aurora_ui` / `mbox_theme_bridge` / `mbox_patterns` API |
| M1 | `mbox_control` 九中心、端口、drift、迁移 | L0–L3 边界、Config/Operation/Backup 接口 |
| M2 | 源引擎、Android 宿主 IPC、聚合搜索 | `SourceRepository` / `SourceDriver` / `SourceHostClient` |
| M3 | 首页、片库、详情、收藏、历史 | feature 内部结构 |
| M4 | 双播放内核、HUD、会话 | `PlayerKernel` / `PlaybackSessions` |
| M5 | 下载、LAN、备份、投屏、直播、本地、插件层（pack/JS/市场） | `DownloadFacade` / `TransferService` / `CastService` / `PluginManager` |
| M6 | 观影数据、片单、历史时间轴、PC | 统计口径、数据表 |
| M7 | 迁移灰度、回滚、发布 | 迁移脚本与兼容矩阵 |

**原则**：M1 结束前不写业务页面；M2 宿主原型最早启动；接口冻结后只加不破。

---

## 18. ADR 摘要

| # | 决策 | 选择 |
|---|---|---|
| A1 | 仓库形态 | melos + pub workspace，monorepo |
| A2 | 全局治理 | 独立 `mbox_control`，九中心窄接口 |
| A3 | 解耦方式 | 端口 + 依赖倒置，组合根注入 |
| A4 | Android Jar/Py | 独立源宿主进程 + IPC |
| A5 | 播放 | 契约在 L1 `mbox_playback_api`，服务在 L2-S `mbox_playback`，引擎在 L1 `mbox_player_engines`（Media3/mpv/system） |
| A6 | 状态 | Riverpod + 不可变状态 |
| A7 | 路由 | go_router + 自定义 Page/Overlay |
| A8 | 数据库 | drift + 迁移链 + 旧库只读迁移 |
| A9 | 主题 | 沿用现有 JSON 语义，运行时生效 |
| A10 | UI | 独立 `aurora_ui` + MBox `mbox_patterns` + `mbox_theme_bridge`；`aurora_ui` 可复用/可发布 |
| A11 | 事件 | typed Stream，禁 EventBus |
| A12 | 应用标识 | 同包名同签名，应用内升级 |
| A13 | 数据访问 | 独立 L2-D `mbox_data`：contracts/impl 分离，唯一碰 SQLite/文件的一层 |
| A14 | 插件 | 独立 L2-X：`extension_api` 契约 + `mbox_plugin` 运行时/市场；核心域只认扩展点 |
| A15 | 引擎与业务分离 | 具体播放引擎/平台通道不得进入播放服务；服务只认 `PlayerKernel`/`PlayerEngineFactory` |

> 产品/功能决策（4 Tab、首页观影数据、收藏片单、历史保留条数等）见设计清单 §2、§23。

---

## 19. 待确认

1. `mbox_control` 独立包，还是先放 `apps/mbox_app/lib/control`？（建议独立）
2. `core_network` / `core_storage` 独立包，还是并入 `data`/`core`？（建议独立）
3. 页面级用例是否允许直接调领域契约？（建议允许；全局写必须走中控）
4. 播放会话归 `SessionCenter` 注册还是 `PlaybackSessions` 独立？（建议：注册/摘要归 Session，控制归 player）
5. 配置快照单 JSON 还是分域文件？（建议分域 + 索引）
6. Android 源宿主 IPC 用 MethodChannel + socket，还是本地 HTTP？（建议 Channel + socket）
7. 迁移策略：正式版应用内升级，beta 用独立包名 + 备份导入？（建议是）
8. 主题编辑实时预览范围：仅采样卡，还是整页？（建议采样卡）

---

## 20. 架构评审清单

### 20.1 分层与依赖

- [ ] L0–L5 分层无环，依赖只向下
- [ ] 每个包职责单一，有明确“不做什么”
- [ ] 允许依赖表与实际 pubspec 一致
- [ ] 十七条禁止边都有强制手段（pubspec/lint/CI）
- [ ] 播放服务不 import Media3/mpv；引擎只在 L1
- [ ] `aurora_ui` 不 import MBox 任何包；MBox 组件在 `mbox_patterns`
- [ ] 组合根只在白名单目录，且只接线

### 20.2 中控层

- [ ] 九中心边界清晰，无重叠职责
- [ ] 每类全局资产只有一个所有者
- [ ] 配置单写入口、首帧同步读、迁移可回滚
- [ ] 全局长任务都有 `AppOperation`、进度、取消、审计
- [ ] 备份 8 域、快照、回滚、保留策略完整
- [ ] 中控不持有业务实体、不碰 UI、无全局单例
- [ ] 中心之间无环

### 20.3 数据管理层

- [ ] `mbox_data` 是唯一能 import drift/core_storage 的包
- [ ] 对外只导出 `contracts/`，`impl/` 不导出
- [ ] 每类数据只有一个 Repository，跨表写走 `UnitOfWork`
- [ ] 迁移链可回滚，旧 Room 库只读映射，有 fixture
- [ ] 分组/筛选/统计查询下沉到 `query/`，页面不拼 N+1
- [ ] 缓存失效、保留淘汰、去重校验都在数据层
- [ ] 8 域备份适配在数据层，`BackupCenter` 只编排
- [ ] 没有 UI/领域反向依赖数据层实现

### 20.4 插件层

- [ ] 核心域只依赖 `extension_api`，不 import `mbox_plugin`
- [ ] 插件只经 `PluginContext` 访问网络/存储/配置/UI
- [ ] 权限默认拒绝，安装逐条确认，新增权限重新确认
- [ ] Pack 不执行代码；JS 独立 isolate；Python 仅在 Android 宿主
- [ ] 签名/哈希/兼容校验失败拒绝安装或启用
- [ ] 插件崩溃/超时/非法输出不影响主应用
- [ ] 安装/更新/卸载走 `OperationCenter`，可回滚
- [ ] 市场不静默安装/更新，降级需显式确认
- [ ] 主题包/过滤包/订阅导入/字幕源四个示例通过

### 20.5 端口与契约

- [ ] 每个端口有 Fake 与失败分支单测
- [ ] 领域契约不泄漏 Flutter/平台类型
- [ ] 事件流可取消、可节流、无 EventBus
- [ ] 返回统一 `Result`，不抛裸异常

### 20.6 运行时

- [ ] 启动阶段与失败策略明确
- [ ] 并发/isolate/取消/超时/背压有规则
- [ ] 错误分类与重试策略可执行
- [ ] 日志与崩溃可定位，且不泄隐私
- [ ] 平台差异只在适配层

### 20.7 质量

- [ ] 迁移、主题、备份兼容有 fixture
- [ ] 架构门禁可在 CI 跑
- [ ] 旧 10 模块映射完整
- [ ] 待确认项有结论

---

> 评审建议：先定 §3 分层、§6 中控边界、§5 允许依赖；
> 这三块定稿后再写页面与播放器，能避免大部分返工。

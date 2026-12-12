# MBox Flutter 重构设计清单（Android + PC）

> 状态：设计稿 v1（2026-12-12）
> 范围：以现有 MBox（`com.github.tvbox.osc.mbox`，v3.7.0）为功能基线，用 Flutter 重写客户端；
> 视觉与主题语义延续当前 App，内部逻辑全部重新分层；首页、收藏、观看历史重新设计。
> 本文是设计与实施清单，不含代码；所有“必须/禁止”均为验收口径。
> **架构（分层/模块/依赖/中控/端口/门禁）以 [Flutter架构设计.md](Flutter架构设计.md) 为准；本文 §4、§5 只保留设计视角摘要。**

---

## 0. 一页读懂

### 0.1 这次重构到底改什么

| 维度 | 保留 | 重做 |
|---|---|---|
| 功能 | 多源订阅、点播/直播、搜索、下载、局域网、备份、投屏、主题、日志、更新 | 内部实现与状态管理 |
| 视觉 | 现有主题 token、浅色/深色/自定义主题、背景图规则、海报卡比例 | 组件全部自绘，不依赖 Material/Cupertino |
| 平台 | Android 手机/平板 | 新增 Windows PC（macOS/Linux 预留） |
| 首页 | Hero、继续观看、分类 | 新增「观影数据」模块，重排信息层级 |
| 收藏 | 收藏能力 | 片单分组、智能分组、批量管理、筛选排序 |
| 历史 | 断点续播、记录 | 时间轴分组、筛选、列表/网格双视图、PC 表格 |
| 逻辑 | 业务规则与兼容格式 | 全局单例/大 Fragment/epoch 计数全部替换为分层 + 可取消异步 |

### 0.2 五个硬结论

1. **“不用原生默认组件”落地为：禁用 Material/Cupertino 的视觉组件**，只使用 Flutter framework 的布局、绘制、手势、滚动、文本与焦点原语，自建 `aurora_ui` 通用设计系统 + `mbox_patterns` MBox 业务组件。详见 §6。
2. **Jar / Python 源是最大技术风险**：Dart 不能直接跑 JVM/CPython。Android 侧保留一个 Kotlin「源宿主」进程，通过 IPC 提供 jar/py/js 源能力；PC 只支持 JSON/CMS 与 JS 源。详见 §14。
3. **播放器双内核，但引擎在基建**：`mbox_playback_api`（L1 契约）、`mbox_player_engines`（L1：Android Media3 / PC media_kit-libmpv / system）、`mbox_playback`（L2-S 会话/解析/换源/重试）；HUD 自绘。详见 §13。
4. **主题不再需要重启**：现有五通道换肤（Inflater 反射/drawable 重建/样式补登）在 Flutter 里整体消失，主题变成纯数据 + `InheritedNotifier`，切换即时生效。现有主题 JSON 必须可导入。详见 §7。
5. **数据必须可平滑升级**：保持同一 applicationId 与签名，首启读取旧 Room 库与旧目录，一次性迁移；新旧版本可回滚（迁移前自动快照）。详见 §16。
6. **必须有显式中控层**：全局配置、全局信息、备份/还原、导入导出、更新、主题切换、长时间全局操作统一归 `mbox_control`（Control Plane），不由页面或存储层各自为政。详见 §5。

### 0.3 交付物

- `doc/architecture/Flutter重构设计清单.md`（本文）
- 后续：`doc/architecture/Flutter-ADR.md`（逐项决策记录）、`doc/design/flutter-design-system.md`（组件规格与 golden 基准）

---

## 1. 目标、非目标与验收标准

### 1.1 目标

1. **双端一致**：Android 手机/平板与 Windows PC 使用同一套 Dart 业务代码与组件库，布局按断点重排，不做等比放大。
2. **全自建视觉体系**：不出现任何 Material/Cupertino 组件、主题、弹窗、SnackBar、TextField 外观；品牌识别与现有 App 一致。
3. **逻辑可测试**：领域层不依赖 UI/平台；纯逻辑单测覆盖率达到现有 461 个 JVM 单测的规则面。
4. **体验升级**：首页可看到观影数据；收藏可组织；历史一眼看懂“看到哪、还剩多久、哪个源”。
5. **可平滑迁移**：老用户升级不丢订阅、收藏、历史、主题、下载记录、设置。

### 1.2 非目标（v1 明确不做）

- 账号体系、云同步、会员、弹幕（延续现有产品决策）。
- iOS / Android TV 专用 Leanback 首页（Android TV 仅保证 D-pad 可操作，不做 TV 专属布局）。
- PC 端的 Jar/Python 源、P2P/迅雷特化通道（能力矩阵见 §14.6）。
- 多窗口播放、PC 端系统级画中画（P2 再评估）。
- 在线视频源的内容分发能力（仍由用户自行配置源）。

### 1.3 验收标准（Definition of Done）

| 项 | 标准 |
|---|---|
| 组件 | 组件画廊可逐项展示 6 态（默认/hover/focus/pressed/disabled/selected）× 明暗 × 3 断点 |
| 主题 | 导入现有全部内置与用户主题 JSON，色值与派生值逐一比对一致（golden） |
| 页面 | §8 路由表 100% 可导航，空/错/加载态齐全 |
| 功能 | §24.5 功能清单 P0 全通过；P1 通过率 ≥ 90% |
| 数据 | 旧库迁移后条数、播放进度、收藏指纹与迁移前一致；失败可回滚 |
| 性能 | 冷启动、滚动帧率、内存达到 §20 指标 |
| 质量 | 静态检查 0 error；单测 + golden + 关键链路集成测试全绿；双端构建产物可安装/运行 |

---

## 2. 关键决策（ADR 摘要）

| # | 决策 | 选择 | 理由 | 被否方案 |
|---|---|---|---|---|
| D1 | UI 基础 | `package:flutter/widgets.dart` + 独立 `aurora_ui` + `mbox_patterns` | 满足“全自建”；通用组件可复用给其他 App；Material 的视觉与主题耦合会破坏现有主题语义 | 用 Material 3 改主题（快，但不符合要求） |
| D2 | 状态管理 | Riverpod + freezed 不可变状态 | 依赖注入、自动释放、易测试；替代现有静态单例 | Bloc（样板多）、Provider（缺少编译期依赖图） |
| D3 | 路由 | go_router + 自定义 Page/Overlay | 深链（通知、更新、导入）、桌面返回栈、可测试 | Navigator 1.0 手写栈 |
| D4 | 数据库 | drift（SQLite）+ 反应式查询 | 类型安全、迁移可控、可读旧表 | sqflite 裸 SQL；Isar（迁移与生态风险） |
| D5 | Android 播放引擎 | Media3 1.11.1（Kotlin 插件，L1 `media3_engine`） | 复用现有内核投资、PiP/后台/MediaSession 成熟 | 全平台 media_kit（Android 包体与系统集成劣势） |
| D6 | PC 播放引擎 | media_kit（libmpv，L1 `mpv_engine`） | 格式覆盖、字幕/libass、硬解、跨平台 | video_player（格式弱） |
| D7 | Jar/Py 源 | Android 独立「源宿主」进程 + IPC | 保留存量源；崩溃隔离优于现状 | 放弃 jar/py（伤存量用户）；PC 内嵌 JVM（过重） |
| D8 | JS 源 | Dart FFI + QuickJS（双端） | 无 JVM 依赖，PC 可用；与现有 JS 源 API 对齐 | 全部走 Android 宿主（PC 失去 JS 源） |
| D9 | 主题 | 沿用现有 12 键 + 圆角组 + 背景组；新增派生层 | 存量主题零改造；Flutter 运行时切换天然成立 | 换新 token 体系（会破坏用户主题） |
| D10 | 应用标识 | 保持 `com.github.tvbox.osc.mbox` + 原签名 | 应用内升级、读旧私有目录 | 换包名（老用户需手动迁移） |
| D11 | 首页导航 | 4 Tab：首页 / 直播 / 片库 / 我的 | 首页承载推荐+数据，分类独立成片库；与设计参考一致 | 维持 2 Tab + 首页内嵌分类（信息拥挤） |
| D12 | 数据互通 | 备份 ZIP 兼容 schema 1/2/3；新增 schema 4 | 新旧版本互导；迁移可回滚 | 只支持新格式 |
| D13 | 全局治理 | 新增独立 `mbox_control` 中控层（配置/信息/操作/备份/主题/生命周期） | 全局资产有唯一归属；页面只拿窄接口；避免配置散落在 data 与 UI | 全部塞进 `AppCompositionRoot`（无契约、易成上帝对象）；继续用静态单例 |
| D14 | 播放分层 | `mbox_playback_api`（契约）+ `mbox_player_engines`（L1 引擎）+ `mbox_playback`（L2-S 服务） | 引擎可替换、PC/Android 同服务、领域单测不依赖 Media3 | 把 Media3 写进领域包（换引擎/跨端/测试都被绑架） |
| D15 | UI 复用 | 独立 `aurora_ui` + `mbox_theme_bridge` + `mbox_patterns` | 通用组件可给其他 App；MBox 业务组件不污染 UI Kit | 全部写死在一个 `mbox_ui` 里（无法复用、主题耦合） |

> D11 会改变现有底栏结构，属于产品决策，需确认（见 §24）。

---

## 3. 技术栈

| 领域 | 选型 | 说明 |
|---|---|---|
| SDK | Flutter stable（FVM 锁定） / Dart 3 | CI 与本地同版本 |
| 状态 | flutter_riverpod + riverpod_generator | 页面 Controller 用 `Notifier`，跨页状态用 `StreamProvider` |
| 模型 | freezed + json_serializable | 不可变、copyWith、sealed union |
| 路由 | go_router | 支持桌面/移动返回、深链、路由级守卫 |
| 数据库 | drift + sqlite3_flutter_libs | 后台 isolate，反应式查询 |
| 网络 | dio + 自定义拦截器 | 统一 UA/Referer/证书策略/DoH |
| 图片 | cached_network_image + 自定义 ImageProvider | 尺寸裁剪、占位、失败重试、内存上限 |
| 图标 | vector_graphics（SVG 编译） | 由现有矢量 drawable 批量转换 |
| 播放 | media_kit（PC）/ media3 channel（Android） | 统一 `PlayerKernel` |
| JS | flutter_js（QuickJS）或自建 FFI | 与现有 `jsapi` 对齐 |
| 本地 HTTP | shelf / dart:io HttpServer | 局域网、m3u8 净化、投屏中继 |
| 压缩 | archive | 备份/主题包，含 Zip Slip 防护 |
| 日志 | logger + 自定义 Sink（SQLite/文件） | 双通道：业务日志 / 错误流 |
| 动画 | flutter_animate（可选）+ 自绘 | 开屏烟花、骨架、页面转场 |
| 桌面 | window_manager + screen_retriever | 无边框标题栏、窗口尺寸记忆 |
| 测试 | flutter_test + mocktail + golden_toolkit（只做基准） | 组件 golden、Widget、集成 |
| Lint | flutter_lints + custom_lint 自定义规则 | 禁 Material/Cupertino、禁 UI 直连数据源 |

**版本纪律**：所有依赖锁定精确版本并提交 `pubspec.lock`；升级单独 PR，附回归清单。

---

## 4. 工程与模块结构

> 本节是工程结构摘要；模块职责、依赖矩阵、禁止边以 [Flutter架构设计.md](Flutter架构设计.md) §4–§5 为准。

采用 **melos + pub workspace** 的 monorepo，业务按 feature 切分，基础设施独立，禁止 feature 互相 import。

```
mbox/
├─ apps/
│  └─ mbox_app/                 # 启动、路由、DI、Shell、平台入口
│     ├─ lib/main.dart
│     ├─ lib/bootstrap/         # 启动装配、迁移、错误边界
│     ├─ lib/router/            # go_router 路由表
│     ├─ lib/shell/             # 底栏/侧栏/标题栏/窗口
│     └─ android/ windows/ macos/
├─ packages/
│  ├─ aurora_ui/                # 独立可复用 UI Kit：tokens、通用组件、图标、动效（可拆仓/发布）
│  ├─ mbox_theme/               # 纯 Dart：ThemeSpec、派生、JSON 读写、背景规格
│  ├─ mbox_theme_bridge/        # MBox ThemePalette → AuroraThemeData 映射
│  ├─ mbox_patterns/            # MBox 业务组件：海报卡/Hero/统计卡/历史卡/剧集网格/播放 HUD
│  ├─ mbox_core/                # Result/Failure、日志接口、端口(Port)、平台能力抽象
│  ├─ mbox_control/             # ★ 中控层：内核/配置/信息/操作/备份/主题/会话/诊断/更新
│  ├─ mbox_data/                # L2-D 统一数据管理层：contracts、schema/迁移、仓储、事务、查询、缓存、备份适配
│  ├─ mbox_extension_api/       # 扩展点契约（纯 Dart）：订阅导入/过滤/主题包/字幕/导出
│  ├─ mbox_plugin/              # L2-X 插件层：Manifest、权限、JS/Python 运行时、市场、注册表
│  ├─ mbox_source/              # 源契约、配置解析、聚合搜索、广告过滤、m3u8 净化
│  ├─ mbox_source_host/         # Android 源宿主 IPC 客户端（Dart 侧契约）
│  ├─ mbox_playback_api/        # L1 播放契约：PlayerKernel/MediaRequest/Event/EngineFactory
│  ├─ mbox_player_engines/      # L1 引擎适配：Media3 / media_kit-libmpv / system
│  ├─ mbox_playback/            # L2-S 播放服务：会话/解析/换源/重试/轨道/进度
│  ├─ mbox_download/            # 下载引擎、HLS、归档
│  ├─ mbox_transfer/            # 备份 ZIP / 导入导出 / LAN 协议（传输实现）
│  ├─ mbox_cast/                # DLNA 发现与控制、中继
│  └─ mbox_live/                # 直播源解析与频道模型（可并入 source）
├─ features/
│  ├─ home/  live/  library/  detail/  player_ui/  search/
│  ├─ history/  favorites/  downloads/  local_media/
│  ├─ sources/  settings/  theme_editor/  stats/  onboarding/  logs/  plugins/
├─ native/
│  └─ android_source_host/      # Kotlin：jar/py/WebView 嗅探（Android only）
└─ tools/
   ├─ icon_gen/                 # SVG → Dart 常量
   ├─ theme_parity/             # 与旧主题派生结果比对
   └─ source_fixtures/          # 源兼容回归样本
```

### 4.1 依赖方向（强制）

```
features/*  →  aurora_ui / mbox_patterns / mbox_theme_bridge / mbox_core
features/*  →  mbox_control（只经各中心的窄接口，不 import internal）
features/*  →  mbox_source / mbox_playback / mbox_download / mbox_transfer / mbox_cast（只经契约）
mbox_control → mbox_theme / mbox_core
mbox_control → 领域契约（源/播放/下载/传输/投屏）+ 端口（ConfigStore/BackupStore/Clock）
mbox_data    → mbox_core / core_storage / log（实现 contracts 与中控端口）
mbox_source  → mbox_core / mbox_source_host（IPC 契约）；配置由 SourceConfigProvider 端口注入
mbox_playback → mbox_playback_api / mbox_core（引擎由组合根注入）
mbox_player_engines → mbox_playback_api / mbox_core / log
aurora_ui    → Flutter only（不依赖 MBox 任何包）
```

- `aurora_ui` 不依赖任何 MBox 包/资源/文案；`mbox_patterns` 只组合 aurora 组件，不读数据/中控。
- `mbox_theme` 不依赖 UI，也不依赖控制层（纯数据与算法）；`mbox_theme_bridge` 负责映射到 `AuroraThemeData`。
- **播放服务不依赖引擎**：`mbox_playback` 只认 `PlayerKernel`/`PlayerEngineFactory`；Media3/mpv 只在 `mbox_player_engines`。
- **中控层不依赖 `mbox_data`、不依赖具体业务实现**：只依赖端口与领域契约；由组合根把 `mbox_data`/`mbox_transfer` 的适配器注入。
- **领域层不反向依赖中控层**：源/播放/下载只暴露事件与状态，由中控层订阅聚合；避免环形依赖。
- 禁止 feature 直接 import drift 表、dio、平台 channel；禁止 feature import `mbox_control/src/internal/**`。
- 用 `custom_lint` 守住：`features/**` 不得 import `package:drift/*`、`package:dio/*`、`package:flutter/material.dart`、`mbox_control/internal`。
- 组合根只有一个：`apps/mbox_app/lib/bootstrap/composition_root.dart`，负责装配实现并注入 Provider；它只做“接线”，不承载业务规则。

### 4.2 逻辑重构对照（旧 → 新）

| 现有实现 | 问题 | Flutter 方案 |
|---|---|---|
| `ApiConfig` 全局单例 + 8 组 Provider 注册表 | 全局可变状态、初始化顺序脆弱 | `SourceRepository` 持有不可变 `SourceSnapshot`；切换源整体替换并广播 |
| `PlayFragment` 1887 行 | View/解析/换源/历史/手势耦合 | `PlaybackPage`（只渲染）+ `PlaybackController`（状态机）+ `Resolver` + `PlayerSession` |
| `DetailActivity` 2059 行 | 四套 epoch + 多异步源竞态 | `DetailController`：一个 `RequestToken` + sealed 状态；子任务各自可取消 |
| `epoch` 自增计数 | 容易漏判、难测试 | `CancellableOperation` / `AsyncValue` + token 比对；统一在 Controller |
| `EventBus` 已移除、直调扇出 | 调用方耦合 | 领域事件用 typed `Stream`（Repository 暴露），页面 `StreamProvider` 订阅 |
| `Hawk/PrefsDataStore` | UI 裸读、键散落 | `ConfigCenter` 类型化配置 + 不可变 `ConfigSnapshot`；UI 只经 Provider 读，写入统一 `update()` 校验+原子提交 |
| `HeavyTaskUtil` 线程池 | 无统一取消语义 | `TaskScheduler`：isolate 池 + 优先级 + 取消 + 超时；全局长任务由 `OperationCenter` 排队 |
| `AppStartupCoordinator` / `App.initParams` | 启动顺序散落 | `AppKernel` 固定启动阶段与门禁，见 §5.2 |
| 主题五通道反射换肤 | 复杂、易漏、需重启 | 纯数据 token + `InheritedNotifier`，即时切换 |
| Room DAO 直调 / 静态仓储 | UI 越层 | Repository 接口 + drift 实现，feature 只依赖接口 |
| XPopup / BRVAH / SmartRefresh | 第三方视觉不可控 | 自建 Overlay、列表、下拉刷新 |
| Picasso | 缓存策略分散 | 统一 `MImage` + 自定义 CacheManager |
| NanoHTTPD | Android-only | Dart `HttpServer`（双端），Android 前台服务保活 |
| Gradle `generateThemeColors` | 编译期派生 | 运行时派生 + 单测 parity，资源零生成 |
| AutoSize 360dp | 平板放大 | 断点重排 + `MediaQuery.textScaler` |

---

## 5. 分层、中控层与数据流

> 本节从设计视角说明中控层如何被使用；九个中心的职责、端口、接口、启动阶段、备份与操作模型以 [Flutter架构设计.md](Flutter架构设计.md) §6 为准。

### 5.1 分层总览

```
┌──────────────────────────────────────────────────────────────┐
│ features/*  页面 / 页面 Controller（只拥有“这一屏”的状态）        │
└───────────────┬──────────────────────────────┬───────────────┘
                │ 读全局状态、发全局意图          │ 页面内用例
┌───────────────▼──────────────────────────────┐│
│ mbox_control  中控层（Control Plane）          ││
│                                                ││
│  AppKernel        生命周期 / 启动阶段 / 全局锁   ││
│  ConfigCenter     全局配置唯一写入口            ││
│  InfoCenter       全局信息只读投影              ││
│  OperationCenter  全局长任务互斥 / 进度 / 取消   ││
│  BackupCenter     备份/还原/快照/回滚/审计       ││
│  ThemeCenter      主题解析 / 生效 / 背景         ││
│  SessionCenter    启动来源 / 开屏 / 前后台 / 会话 ││
│  DiagnosticsCenter 日志门控 / 崩溃 / 自检        ││
│  UpdateCenter     检查 / 下载 / 安装编排         ││
└───────┬──────────────────────────────┬────────┘│
        │ 调领域契约                     │ 调端口    │
┌───────▼──────────────┐        ┌───────▼────────▼───────┐
│ 领域服务               │        │ 端口适配                │
│ source / playback /    │        │ data(drift)            │
│ download / cast / live │        │ transfer(zip/lan)      │
│                        │        │ platform(channel)      │
└───────┬──────────────┘        └───────┬────────────────┘
        └───────────────┬────────────────┘
┌───────────────────────▼─────────────────────────────────────┐
│ 基础设施：core-network / core-storage / log / platform        │
└──────────────────────────────────────────────────────────────┘
```

**关键点**：中控层是**编排与治理层**，不是业务实现层。它拥有“全局资产”的写入口和“跨域操作”的编排权；页面私有状态仍归 feature Controller，业务规则仍归领域包。

### 5.2 为什么必须有中控层

现有 Android 实现里，这些职责是散的：

| 现有位置 | 职责 | 问题 |
|---|---|---|
| `SystemConfig` / `PlayConfig` / `LiveConfig` / `SubscriptionConfig` | 配置读写 | 各自为政、键散落、UI 可裸读 |
| `AppStartupCoordinator` / `App.initParams` | 启动顺序 | 顺序靠人记，失败无统一门禁 |
| `ThemeRuntime` / `ThemeStore` | 主题生效 | 只管主题，跨域切换要各页自己响应 |
| `BackupDialog` + 各域导入回调 | 备份/还原 | 编排在弹窗里，失败回滚难统一 |
| `HeavyTaskUtil` / 各页 Handler | 长任务 | 无全局互斥，退出页面即失联 |
| `LogStore` / `LogcatCapture` | 日志 | 只有写通道，没有全局诊断视图 |
| 各页 `checkUpdate()` | 更新 | 入口分散，渠道策略不一致 |

Flutter 版把它们收敛成 **一个包、九个中心、各自窄接口**，解决四件事：

1. **唯一归属**：配置、主题、备份、更新、全局信息只有一处能写。
2. **跨域编排**：恢复备份要动配置+主题+订阅+历史+收藏，必须有一个地方按顺序、加锁、可回滚地做。
3. **前台可见**：任何全局长任务都有统一进度模型，页面切走也不丢。
4. **可测试**：每个中心依赖端口，可用 Fake 在 JVM/Dart 单测里跑完整流程。

### 5.3 中控层包结构

```
packages/mbox_control/
├─ control_plane.dart        # 只做聚合导出（Provider 集合），不含业务逻辑
├─ kernel/
│  ├─ app_kernel.dart        # 启动阶段、门禁、前后台、内部重启标记
│  ├─ boot_phase.dart        # P0..P7 阶段枚举与就绪信号
│  └─ global_lock.dart       # 全局互斥（备份/迁移/清库）
├─ config/
│  ├─ config_center.dart     # 唯一写入口
│  ├─ config_key.dart        # 类型化键：ConfigKey<T>
│  ├─ config_schema.dart     # 版本、默认值、校验、范围、备份域
│  └─ migrations/            # v1..vN 迁移链
├─ info/
│  ├─ info_center.dart       # 只读投影 + 变更流
│  ├─ app_info.dart          # 版本/渠道/设备/能力
│  ├─ runtime_status.dart    # 网络/存储/前后台/断点/字号
│  └─ health_summary.dart    # 源/下载/播放/更新/备份健康
├─ operation/
│  ├─ operation_center.dart  # 全局操作队列与互斥
│  ├─ app_operation.dart     # 操作描述、阶段、进度、结果
│  └─ operation_lock.dart
├─ backup/
│  ├─ backup_center.dart     # 导出/导入/回滚编排
│  ├─ backup_domain.dart     # 域契约（export/import/validate）
│  ├─ backup_manifest.dart   # schema 4 清单
│  └─ restore_plan.dart      # 分阶段计划与失败回滚点
├─ theme/
│  └─ theme_center.dart      # 包 mbox_theme，负责生效与背景
├─ session/
│  └─ session_center.dart    # 启动来源、开屏阶段、深链队列、播放会话注册
├─ diagnostics/
│  └─ diagnostics_center.dart
├─ update/
│  └─ update_center.dart
└─ ports/
   ├─ config_store.dart      # 原子读写、文件快照
   ├─ backup_store.dart      # 临时目录、快照目录、空间
   ├─ device_info.dart
   └─ clock.dart
```

### 5.4 九个中心的职责边界

| 中心 | 管什么 | 不管什么 |
|---|---|---|
| `AppKernel` | 启动阶段、就绪门禁、前后台、内部重启标记、全局锁 | 页面导航、业务初始化细节 |
| `ConfigCenter` | 配置 schema、默认值、校验、迁移、原子提交、变更流 | 业务字段计算、UI 展示 |
| `InfoCenter` | 全局信息只读投影与变更流（版本/能力/网络/存储/健康） | 不复制历史/收藏/下载实体 |
| `OperationCenter` | 全局长任务排队、互斥、进度、取消、结果、审计 | 具体领域算法 |
| `BackupCenter` | 备份域注册、导出/导入编排、快照、回滚、保留策略 | ZIP 字节格式（transfer）、表结构（data） |
| `ThemeCenter` | 主题解析、生效、切换、背景、草稿提交 | 组件绘制、颜色派生算法（theme 包） |
| `SessionCenter` | 启动来源判定、开屏阶段、前后台、深链队列、播放会话注册 | 播放控制、页面栈 |
| `DiagnosticsCenter` | 日志门控、崩溃摘要、自检、导出 | 日志页面 UI |
| `UpdateCenter` | 渠道策略、检查、下载、校验、安装编排、说明清洗 | 分片下载实现（download） |

### 5.5 配置中心（ConfigCenter）

**配置域**（每个域一组类型化键，UI 不接触字符串键）：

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

**读写契约**：

```dart
abstract class ConfigCenter {
  ConfigSnapshot get snapshot;                 // 启动首帧同步可用
  T read<T>(ConfigKey<T> key);
  Stream<T> watch<T>(ConfigKey<T> key);
  Future<ConfigResult> update<T>(ConfigKey<T> key, T value);
  Future<ConfigResult> reset(ConfigScope scope); // 单键/域/全部
}
```

**六条保证**：

1. **唯一写入口**：`update()` → 类型校验 → 范围/枚举校验 → 暂存 → 原子提交（tmp + rename）→ 发 diff 事件 → 需要时写审计日志。
2. **首帧不 await**：启动时从本地快照同步加载；校验与迁移异步补跑，失败回退上一份快照。
3. **反应式**：跨页共享同一 `watch`，不轮询、不手工广播。
4. **迁移链**：schema v1→vN 逐级迁移；未知键保留在 `raw`，不静默丢；旧版本读高版本拒绝并提示。
5. **范围重置**：单键/单域/全部三级，全部需确认；重置结果返回“改了哪些键”。
6. **敏感项分离**：LAN 配对令牌、证书例外等走安全存储，**不进备份**、不进日志。

**禁止**：UI 直接读文件/SharedPreferences；同一键多写入口；校验失败静默夹取而不告知（必须返回结果并记日志）。

### 5.6 信息中心（InfoCenter）

InfoCenter 是**只读投影**，不是第二份数据库：

| 投影 | 内容 | 来源 |
|---|---|---|
| `AppInfo` | 版本、构建号、渠道、commit、平台、设备型号、ABI、能力（jar/py/PiP/WebView2） | 编译常量 + 平台端口 |
| `RuntimeStatus` | 在线/网络类型、存储可用、电量/充电、前后台、语言、字号缩放、窗口尺寸/断点 | 系统状态端口 |
| `HealthSummary` | 源总数/正常/异常/最近刷新、下载进行中/失败、播放会话、可更新版本、最近备份 | 领域事件聚合 |
| `ThemeStatus` | 当前主题 id/类型/是否跟随系统/背景模式 | ThemeCenter |

API：

```dart
abstract class InfoCenter {
  InfoSnapshot snapshot();          // 首帧同步读
  Stream<RuntimeStatus> get runtime;
  Stream<HealthSummary> get health;
  Future<void> refreshHealth();     // 主动探测，不自动高频
}
```

- 只做聚合与节流（健康度最多 30s 一次），不持有历史/收藏/下载任务实体。
- 页面需要“共 N 条”这类计数时，优先问各自 Repository；InfoCenter 只给全局健康摘要，避免双份真相。

### 5.7 操作中心（OperationCenter）

所有“用户主动触发、跨域、耗时不可感知”的动作必须注册为 `AppOperation`：

| 操作 | 阶段 | 可取消 | 互斥组 |
|---|---|---|---|
| `restoreBackup` | 预检 → 快照 → 暂存 → 应用 → 校验 → 提交 → 清理 | 部分阶段 | `data` |
| `importBackup` | 解析 → 兼容检查 → 预检 → 快照 → 应用 → 校验 | 部分阶段 | `data` |
| `importSource` | 解析 → 校验 → 落盘 → 切换快照 → 健康刷新 | 是 | `source` |
| `clearData` | 确认 → 清理 → 校验 → 审计 | 否 | `data` |
| `applyTheme` | 解析 → 预加载背景 → 提交 → 通知 | 否 | `theme` |
| `checkUpdate` / `downloadUpdate` | 检查 → 下载 → 校验 → 安装 | 下载可取消 | `update` |
| `migrateData` | 备份旧库 → 映射 → 校验 → 切换 | 否 | `data` |
| `rebuildSourceCache` | 清理 → 重建 → 校验 | 是 | `source` |

**规则**：

1. 同一互斥组同时只允许一个操作；冲突时排队或明确拒绝（给原因），不并发写。
2. 操作是**应用级**的：页面切走、弹窗关闭不取消；UI 按 `operationId` 重新附着进度。
3. 前台必须可见：开始即挂进度（标题+阶段+百分比），结束给结果；禁止静默长任务。
4. 取消只在安全点生效；不可取消的阶段要明确提示“正在写入，请稍候”。
5. 超时（默认 10 分钟，迁移/还原可配 30 分钟）→ 标记失败并回滚，不无限转圈。
6. 每个操作写审计日志（开始/阶段/结果/耗时/错误），失败保留现场（临时目录、清单）。
7. 崩溃中断的操作，下次启动标记“上次未完成”，引导重试或回滚，不假装成功。

### 5.8 备份中心（BackupCenter）

**域注册表**（顺序即依赖顺序）：

| # | 域 | 内容 | 进备份 | 说明 |
|---|---|---|---|---|
| 1 | `config` | 全部配置键（除敏感项） | ✅ | 含主题选择关系 |
| 2 | `subscription` | 订阅地址、批次、本地源包 | ✅ | 指纹保留 |
| 3 | `theme` | 用户主题 JSON + 背景图 | ✅ | 背景图按内容 hash |
| 4 | `favorite` | 收藏、片单 | ✅ | 新 schema |
| 5 | `history` | 观看历史、进度 | ✅ | |
| 6 | `download` | 下载任务元数据 | ✅ | 未完成不自动续传 |
| 7 | `local_progress` | 本地视频进度 | ✅ | |
| 8 | `search_history` | 搜索历史 | ✅ | |
| — | `logs` | 业务日志/错误流 | ❌ | 现有口径：日志独立，不备份 |
| — | `secure` | 配对令牌、证书例外 | ❌ | 本机私有，不跨设备 |

**导出流程**：

```
OperationCenter.start(export)
 → 获取 data 锁
 → 空间预检（复用 StorageSpace 口径）
 → 收集各域到临时目录（逐域进度）
 → 生成 manifest（逐条目 SHA-256 + 归档 SHA-256 + schema/版本/时间）
 → 原子移动到目标位置（用户选择或备份目录）
 → 校验可读
 → 释放锁 → 审计 → 结果
```

**导入/还原流程**：

```
OperationCenter.start(restore)
 → 解析 manifest → 兼容性检查（schema/版本/平台）
 → 空间预检
 → 当前数据系统快照（1 小时租约，失败即停止）
 → 按域依赖顺序暂存并校验（不直接覆盖线上）
 → 全部通过后原子提交（逐域替换 + 失败回滚点）
 → 校验条数/进度/指纹
 → 成功：删除本次系统快照；失败：自动回滚到快照
 → 审计 + 结果（逐域成功/失败）
```

**必须沿用的旧口径**：

- 还原前系统快照；快照按数据内容 SHA-256 去重；系统备份禁止手动删除；成功后删除该项，失败保留。
- 系统回滚要恢复“原键集合与原数据库缺失状态”，不能只覆盖现有键。
- 本机私有/鉴权/证书开关不跨备份迁移。
- 日志库与 `app_logs` 不复制、不覆盖、不删除。
- 备份创建/删除/去重/使用后删除/到期删除都要写业务日志，批量部分成功逐项记录。

### 5.9 生命周期与启动（AppKernel）

| 阶段 | 内容 | 门禁 |
|---|---|---|
| P0 | 错误边界、日志、崩溃摘要 | 必须最先 |
| P1 | 配置快照（同步） | 失败用内置默认并提示 |
| P2 | 主题应用（含背景预加载） | 失败回退默认主题 |
| P3 | 数据库打开 + 迁移（异步） | 迁移失败不阻断首页，进只读/引导 |
| P4 | 设备与能力探测 | 能力缺失降级（如无 WebView2） |
| P5 | 源快照（缓存优先） | 无源进引导 |
| P6 | 路由与 Shell 首帧 | 首页可交互 |
| P7 | 延迟任务：源健康、更新检查、备份清理、统计预热 | 首页首帧后 |

- **内部重启**：切主题/换源/导入触发的重启写一次性标记；只有用户主动启动才触发开屏烟花、自动检查更新、首页“上次看到”。标记消费一次即失效。
- **前后台**：后台时按配置决定是否继续播放/下载；局域网服务保持策略单独配置；回到前台刷新健康摘要与存储状态。
- **全局锁**：备份/迁移/清库共用 `data` 锁；主题切换用 `theme` 锁；锁超时自动释放并记日志。

### 5.10 状态归属（唯一真相）

| 资产 | 唯一所有者 | 页面读取方式 | 写入方式 |
|---|---|---|---|
| 配置键 | `ConfigCenter` | `watch/read` | `ConfigCenter.update()` |
| 主题生效态 | `ThemeCenter` | `watch` | `ThemeCenter.select/commitDraft` |
| 源快照 | `SourceRepository` | 领域 Provider | 导入/切换经 `OperationCenter` |
| 历史 | `HistoryRepository` | 领域 Provider | 播放器/历史页经 Repository |
| 收藏/片单 | `FavoriteRepository` | 领域 Provider | 收藏页/详情经 Repository |
| 下载任务 | `DownloadFacade` | 领域 Provider | 下载页经 Facade |
| 播放会话 | `PlaybackSessions` | 领域 Provider | 播放器 Controller |
| 备份清单/快照 | `BackupCenter` | `watch` | `BackupCenter` |
| 全局健康 | `InfoCenter` | `watch` | 只由领域事件聚合 |
| 日志 | `DiagnosticsCenter` | 查询接口 | `LogStore` 写 |

> 注意：中控层**不接管**历史/收藏/下载实体。它只负责“它们的全局操作入口”和“聚合摘要”，避免出现第二份数据。

### 5.11 典型链路

**A. 恢复备份**

```
设置页 → OperationCenter.start(restore, file)
  → BackupCenter.prepare → 兼容检查 → 系统快照
  → 逐域 import（config→subscription→theme→favorite→history→…）
  → 校验 → 提交 / 回滚
  → InfoCenter.refreshHealth()
  → 结果弹窗（逐域状态）→ 必要时提示重启
```

**B. 切换主题**

```
主题弹窗 → ThemeCenter.select(id)
  → 解析 ThemeSpec/Palette（失败拒绝）
  → ConfigCenter.update(theme)
  → 预加载背景 → 应用 InheritedNotifier → 全树重绘
  → 不需要重启；背景图立即生效
```

**C. 导入订阅**

```
源管理 → OperationCenter.start(importSource)
  → SourceConfigParser 解析（后台 isolate）
  → 校验/去重/批次
  → SourceRepository 原子替换快照
  → InfoCenter 健康刷新 → 首页刷新
```

**D. 清空数据**

```
设置 → 确认 → OperationCenter.start(clearData)
  → data 锁 → 逐域清理 → 保留日志/本机私有
  → 校验 → 审计 → 结果
```

### 5.12 中控层红线（防止变成上帝对象）

1. 不持有页面状态、不做动画、不碰 Widget。
2. 不复制业务实体（历史/收藏/下载任务只在各自仓储）。
3. 不提供 `ControlPlane.get()` 这类全局单例；每个中心独立接口，Riverpod 注入。
4. 不越过端口直接读文件/数据库；不依赖 `mbox_data` 具体实现。
5. 不允许静默长任务；所有跨域写操作必须走 `OperationCenter`。
6. 中心之间禁止环形调用：`ConfigCenter` 不知道 `BackupCenter`；`BackupCenter` 可读配置；`OperationCenter` 只编排不实现领域逻辑。
7. 每个中心必须能用 Fake 端口在纯 Dart 单测里跑通（含失败/回滚分支）。

### 5.13 通用数据流约束

- **单向数据流**：UI 只读 state、只调 `controller.intent()`；Controller 产出不可变 state；副作用经 UseCase/Service。
- **状态建模**：每个页面 `sealed class XxxState { Loading, Empty, Ready, Failure }`，禁止用多个 bool 拼状态。
- **错误**：统一 `Result<T, AppFailure>`；`AppFailure` 分类（网络/解析/源失效/存储/权限/播放/取消），带用户可读文案与可选重试。
- **取消**：页面 dispose / 参数变化 → 取消 token；所有异步结果回写前校验 token。
- **线程**：主 isolate 只做 UI；JSON 大解析、DB、图片解码、JS、下载分片均在后台 isolate。
- **启动**：由 `AppKernel` 阶段化推进，页面不得假设数据库/源已就绪，统一 `await kernel.ready(phase)`。

---

## 6. 组件体系：可复用 UI Kit + MBox 业务组件

> **两层拆开**：`aurora_ui` 是独立可复用的通用设计系统；`mbox_patterns` 是 MBox 业务组件。
> 其他 App 只依赖 `aurora_ui`，不需要 MBox 主题 JSON、资源、业务模型。

### 6.1 边界定义（必须先统一）

| 允许使用 | 禁止使用 |
|---|---|
| `widgets.dart` 的布局/绘制/手势/滚动/焦点/文本原语：`Row` `Column` `Stack` `Flex` `CustomPaint` `RichText` `EditableText` `Scrollable` `ListView` `Sliver*` `Focus` `Listener` `GestureDetector` `Overlay` `Navigator` `Hero` `Animated*` `Semantics` | `material.dart` / `cupertino.dart` 的任何视觉组件：`Scaffold` `AppBar` `Material` `Card` `ElevatedButton` `TextButton` `IconButton` `Switch` `Slider` `Checkbox` `Radio` `TextField` `Dialog` `SnackBar` `BottomSheet` `Drawer` `TabBar` `NavigationBar` `RefreshIndicator` `CircularProgressIndicator` `Theme` `Colors` |
| 平台服务：文件选择器、相机扫码、分享面板、通知、PiP、输入法 | 用平台默认的“应用内”控件外观（如系统 AlertDialog） |
| `dart:ui` 的 `Canvas` `Paragraph` `ImageFilter` | 直接拷贝 Material 的视觉实现（等于绕过自建） |

**门禁**：`custom_lint` + CI 双重检查；`aurora_ui` 是唯一允许实现通用“控件外观”的包，`mbox_patterns` 只能组合，不得重新定义基础控件。

### 6.2 设计系统分层

| 层 | 归属 | 内容 |
|---|---|---|
| Tokens | `aurora_ui` | 颜色角色、字号、字重、行高、间距、圆角、描边、动效、层级 |
| Primitives | `aurora_ui` | `AText`、`AIcon`、`AImage`、`ASurface`、`APressable`、`AFocusable`、`AScrollbar` |
| Components | `aurora_ui` | 按钮、输入、选择、导航、浮层、反馈、表格、窗口标题栏 |
| Patterns | `mbox_patterns` | 海报卡、Hero、统计卡、历史卡、剧集网格、播放 HUD、手势层 |

**`aurora_ui` 复用规则**：

1. 不 import 任何 MBox 包（`mbox_*`）、不读 MBox 配置、不含 MBox 文案/资源。
2. 组件只接收通用类型（`String`/`num`/`ImageProvider`/`Widget`/`VoidCallback`），不接收 `VodInfo`、`SourceSnapshot` 等业务模型。
3. 不负责数据请求、不依赖 Riverpod/路由/平台 channel；状态由调用方传入。
4. 主题只认 `AuroraThemeData`；MBox 通过 `mbox_theme_bridge` 把 12 色 + 圆角映射进去。
5. 图标用通用集合；MBox 可注入自己的 icon set，不改组件实现。
6. 独立示例 App + golden 基准 + SemVer；可单独发布到 pub/私有源，或拆独立仓库。

**`mbox_patterns` 规则**：

- 只做展示与交互组合，不读 Repository/Config、不发网络请求。
- 接收 ViewModel/DTO（如 `PosterCardData`），不接收可变业务对象。
- 颜色/字号/圆角全部来自 `AuroraThemeData`，不写死。

### 6.3 组件清单（通用 45 项 + MBox patterns）

> 状态列：`N` 默认、`H` hover、`F` focus、`P` pressed、`D` disabled、`S` selected。
> 平台列：`A` Android、`W` Windows。所有组件必须支持键盘焦点与语义树。

#### 基础与文本

| 组件 | 基于 | 状态 | 说明 |
|---|---|---|---|
| `MText` | `RichText` | — | 统一字体、字重、行高、禁用色；支持 `textScaler` 与最大行数 |
| `MRichText` | `RichText` | — | 关键词高亮（搜索）、可点击片段 |
| `MIcon` | `vector_graphics` | N/H/F/D/S | 24dp 网格、1.75 描边；颜色只能来自 token |
| `MImage` / `MPoster` | `Image` + 自定义 Provider | 加载/成功/失败/占位 | 3:4 海报、16:9 剧照、圆角裁剪、`cacheWidth` |
| `MDivider` | `CustomPaint` | — | 0.5dp 发丝线，颜色 `brand@12%` |
| `MSpacer` | `SizedBox` | — | 间距 token 化 |

#### 布局与容器

| 组件 | 基于 | 状态 | 说明 |
|---|---|---|---|
| `MPage` | `Stack` + `SafeArea` | — | 背景层（纯色/图/遮罩）+ 内容层 + 浮层宿主 |
| `MSurface` | `DecoratedBox` | — | 页面卡/浮层两种材质，透明度取 `bg_card_alpha`/`bg_float_alpha` |
| `MCard` | `MSurface` | N/H/F/P/S | 可点击卡、焦点描边、按压缩放 0.98 |
| `MSectionHeader` | `Row` | — | 标题 + 计数 + 右侧动作（“全部/换一换”） |
| `MAdaptiveGrid` | `SliverGrid` | — | 列数由断点决定；保留 `padding` 与 `clipToPadding:false` |
| `MSideNav` | `Column` + `MFocusable` | N/H/F/S | 平板/PC 侧边导航，可折叠 72/220dp |
| `MTitleBar` | 自绘 + `window_manager` | N/H/P | PC 无边框标题栏：拖拽区、最小化/最大化/关闭、双击最大化 |
| `MBottomNav` | `Row` | N/H/P/S | 手机底栏，4 项，选中态用 `text_highlight` |
| `MWindowChrome` | `MTitleBar` | — | PC 窗口外壳：标题、返回、面包屑、窗口按钮 |

#### 输入与选择

| 组件 | 基于 | 状态 | 说明 |
|---|---|---|---|
| `MButton` | `MPressable` | N/H/F/P/D | 四种：primary / secondary / ghost / dangerGhost；空心按钮描边=文字色 |
| `MIconButton` | `MPressable` | N/H/F/P/D/S | 34dp 触控区，图标 20dp；播放器按钮统一 34dp+3dp 内边距 |
| `MChip` | `MPressable` | N/H/F/P/S/D | 关键词/筛选/倍速；点击型不得带选中态 |
| `MSegmented` | `Row` 等分 | N/H/F/S | 2–4 项等宽切换，替代会溢出的单选钮 |
| `MSwitch` | `CustomPaint` + 动画 | on/off/H/F/D | 轨道=success@30%，滑块=`switch_thumb` |
| `MCheckbox` | `CustomPaint` | N/H/F/P/D/S | 勾选框，选中填充 `btn_confirm_bg` |
| `MSlider` | `GestureDetector` + `CustomPaint` | N/H/F/P/D | 进度/音量/亮度；支持键盘 ±1%/±10% |
| `MTextField` | `EditableText` | N/H/F/D/error | 自绘光标、选区手柄、右键菜单；0.5dp 底线；无 Material 选择工具栏 |
| `MSearchField` | `MTextField` | 同上 + 清除键 | 首页胶囊与搜索页共用；hint 用 `brand@40%` |
| `MDropdown` | `MOverlay` + 列表 | N/H/F/P | 设置项选择；键盘上下+回车 |
| `MStepper` | `MButton` ×2 + `MText` | — | 数值微调（并发数、缓存容量） |
| `MColorPicker` | `CustomPaint` + 手势 | — | SV 方块 + 色相条 + 透明度 + HEX 输入；固定位置，不随键盘上移 |

#### 导航

| 组件 | 基于 | 状态 | 说明 |
|---|---|---|---|
| `MTabBar` | `Row` + 指示器 | N/H/F/S | 首页分类/详情线路；指示器为短条，颜色 `text_highlight` |
| `MPageDots` | `CustomPaint` | S | Hero 轮播指示器（短条） |
| `MBreadcrumb` | `Row` | H | PC 二级页路径（设置/主题编辑） |
| `MBackButton` | `MIconButton` | — | 统一返回；Android 响应预测性返回 |

#### 反馈与浮层

| 组件 | 基于 | 状态 | 说明 |
|---|---|---|---|
| `MDialog` | 自定义 `PopupRoute` + `Overlay` | 进入/退出 | 居中卡片；焦点陷阱；Esc/返回关闭；遮罩点击策略可配 |
| `MConfirmDialog` | `MDialog` | — | 标题 + 后果说明 + 取消/危险确认；危险键红底仅用于“执行” |
| `MBottomSheet` | 自定义 `PopupRoute` | 拖拽/吸附 | 底部抽屉；上圆角；下拉关闭；高度分档 |
| `MSideSheet` | 同上 | — | PC/横屏右侧抽屉，320dp |
| `MPopover` | `OverlayPortal` | — | 长按气泡/下拉菜单/右键菜单；自动翻转定位 |
| `MContextMenu` | `MPopover` | H | PC 右键菜单；键盘 Shift+F10 |
| `MTooltip` | `MPopover` | H/F | 500ms 延迟；仅 PC hover 或长按 |
| `MToast` | `Overlay` | 进入/退出 | 底部/顶部短提示；不阻断操作；队列去重 |
| `MLoading` | `CustomPaint` + 动画 | — | 品牌加载动画；可切 Lottie；尊重“减少动画” |
| `MSkeleton` | `AnimatedBuilder` | — | 骨架屏，无闪烁；列表/详情/Hero 三种模板 |
| `MProgressBar` | `CustomPaint` | 确定/缓冲/不确定 | 渐变填充（`text_highlight`），缓冲段半透明 |
| `MProgressRing` | `CustomPaint` | — | 继续观看进度环；完成态用 `success` |
| `MBadge` / `MTag` | `DecoratedBox` | — | 源徽标、集数、状态；“源未启用”置灰 |
| `MEmptyState` | 插画 + 文案 + CTA | — | 统一空态结构 |
| `MErrorState` | 同上 | — | 错误文案 + 重试 + 详情（可复制） |

#### 数据展示 & 播放器

| 组件 | 基于 | 状态 | 说明 |
|---|---|---|---|
| `MStatTile` | `MSurface` | H | 观影数据：数值 + 单位 + 环比 + 迷你趋势 |
| `MSparkline` | `CustomPaint` | — | 7/30 天趋势线，无坐标轴 |
| `MHeatmap` | `CustomPaint` | H | 12 周 × 7 天观看热力；tooltip 显示时长 |
| `MTimelineList` | `SliverList` + sticky header | — | 历史按“今天/昨天/本周/更早”分组 |
| `MDataTable` | 自绘 `Row` + `SliverList` | H/S | PC 历史/下载表格；列排序、行 hover 操作 |
| `MPlayerHud` | `Stack` + 自绘 | 显示/隐藏/锁定 | 顶栏/中央/底部/功能条；3.5s 自动隐藏 |
| `MSeekBar` | `MSlider` 扩展 | 拖拽/缓冲 | 章节标记、预览缩略图、双击快进涟漪（白色） |
| `MGestureLayer` | `Listener` + `GestureDetector` | — | 横滑 seek、左亮度、右音量、双击、长按 2x、捏合缩放 |
| `MEpisodeGrid` | `MAdaptiveGrid` | S | 选集网格；当前集实心；倒序 |
| `MTrackMenu` | `MSideSheet` | — | 音轨/字幕/倍速/画面比例 |

**归属划分**：

- `aurora_ui`：上表中除下方 patterns 外的通用组件（按钮/输入/导航/浮层/反馈/进度/骨架/空错态/表格/图表等）。
- `mbox_patterns`：下列 MBox 业务组件，用 aurora 组件拼装，不重新实现基础控件。

| Pattern | 说明 |
|---|---|
| `MPosterCard` | 3:4 海报卡 + 角标 + 进度条 |
| `MHeroBanner` | 首页 Hero：剧照 + 标题 + 操作 |
| `MStatTile` | 观影数据：数值 + 单位 + 环比 |
| `MTimelineList` | 历史时间轴分组（今天/昨天/本周/更早） |
| `MHistoryCard` | 历史卡：集数/剩余时间/源徽标/失效态 |
| `MFavoriteCard` | 收藏卡：状态点/片单/进度 |
| `MEpisodeGrid` | 选集网格 + 当前集 + 倒序 |
| `MPlayerHud` | 播放器顶栏/中央/底部/功能条 |
| `MSeekBar` | 进度条 + 缓冲 + 章节 + 预览 |
| `MGestureLayer` | 横滑 seek/亮度/音量/双击/长按/捏合 |
| `MTrackMenu` | 音轨/字幕/倍速/画面比例 |
| `MSourceBadge` | 源徽标 + 失效态 |

### 6.4 交互与状态规范

- **焦点**：所有可交互组件必须有 `F` 态；焦点环 2dp `text_highlight`，外扩 2dp；D-pad 方向遍历顺序 = 视觉顺序。
- **按压**：缩放 0.98 / 透明度 0.9，120ms；禁止水波纹。
- **hover**：PC 才启用；背景 `brand@6%`；不改变布局尺寸。
- **disabled**：文字 `brand@60%` 或 `text_disable`；不响应 hover/focus/点击。
- **selected**：填充 `btn_confirm_bg`，文字 `btn_confirm_text`；仅“真选中”使用。
- **危险**：入口用红字空心（`#E5484D`），确认键才用红底。
- **文案**：组件自解释，禁止常驻“怎么用”说明；长说明放标题栏“说明”图标。
- **触控区**：最小 44×44dp（Android）/ 32×32（PC 精确指针），视觉尺寸可更小。
- **滚动**：所有列表保留内边距 + `clipToPadding:false`；滚动条仅滚动时出现，700ms 淡出。
- **动效**：120/180/240/320ms 四档；尊重系统“减少动画”；列表滚动期间禁止模糊/透明度动画。

### 6.5 组件验收

1. 画廊页可切换明暗、断点、字号 0.85/1.0/1.3、RTL（预留）。
2. 每个组件 6 态 golden 基准；新增组件必须同时提交基准图。
3. 键盘全流程可操作（Tab/Shift+Tab/方向键/Enter/Space/Esc）。
4. 语义树可读：按钮有 label，开关有 checked 状态，进度有条状值。
5. `aurora_ui` 有独立示例 App，可在不引入 MBox 的情况下构建、跑 golden。
6. `aurora_ui` 依赖检查：0 个 `mbox_*` import、0 个 MBox 资源/文案。

---

## 7. 主题系统

### 7.1 Token 清单（沿用现有语义，不破坏存量主题）

**可配置颜色（12 键）**

| 键 | 语义 | 暗色默认 | 亮色默认 |
|---|---|---|---|
| `bg_body` | 页面最底层 | `#141414` | `#FAF8FF` |
| `bg_surface` | 卡片/浮层共用颜色 | `#1A1A1A` | `#F1F1F9` |
| `bg_card_alpha` | 页面层透明度 0–100 | 72 | 72 |
| `bg_float_alpha` | 浮层透明度 0–100 | 100 | 96 |
| `brand` | 正文/标题/空心按钮文字与描边（必须不透明） | `#F2F2F9` | `#1F2937` |
| `text_highlight` | 链接/高亮/图表主色 | `#4291FF` | `#1890FF` |
| `btn_confirm_bg` | 主按钮/实心选中填充与描边 | `#F2F2F9` | `#1F2937` |
| `btn_confirm_text` | 主按钮/选中文字 | `#222436` | `#FFFFFF` |
| `success` | 完成/开启/进度完成 | `#08CA2C` | `#08CA2C` |
| `switch_thumb` | 开关滑块 | `#F2F2F9` | `#FFFFFF` |
| `download_active` | 下载中 | `#F2F2F9` | `#1890FF` |
| `btn_cancel_bg` | 仅输入框边线/纯描边容器（兼容保留） | `#F2F2F9` | `#661F2937` |

**派生颜色（只算不配）**

| 派生 | 规则 |
|---|---|
| `text_main` | = `brand` |
| `text_sub` / `text_disable` | = `brand` @60% |
| `text_hint` | = `brand` @40% |
| `switch_off` | = `success` @30% |
| `surface_page` | = `bg_surface` @ `bg_card_alpha` |
| `surface_float` | = `bg_surface` @ `bg_float_alpha` |
| `border_subtle` | = `brand` @12% |
| `scrim` | = `#000000` @ 60%（播放器浮层独立固定色，不随主题） |

**圆角组（9 键）**：`radius_background 26` / `radius_dialog 20` / `radius_card 18` / `radius_btn 24` / `radius_widget_btn 26` / `radius_search 26` / `common_corners 26` / `radius_thumb 12` / `stroke_widget_btn 0.5`。

**新增设计 token（非主题可配，固定）**：间距 4/8/12/16/20/24/32/40；字号 10/11/12/14/16/18/20/24/32/40；字重 400/500/600/700；动效四档；层级 0–5。

> **映射方式**：以上 12 色 + 9 圆角 + 字体/间距由 `mbox_theme_bridge` 映射成 `AuroraThemeData`；
> `aurora_ui` 组件只读 `AuroraThemeData`，不读 MBox 主题 JSON、不 import `mbox_theme`。
> MBox 换主题 = 重算 bridge → 更新 `AuroraThemeData`，组件树即时重绘。

> **与设计参考的关系**：`新版设计参考/` 是功能与信息结构的探索稿，**不是视觉基线**；Flutter 视觉沿用当前 App 主题与组件样式。那套纯黑 + 极光如果未来要做，只能作为可选内置主题，需单独确认，不作为默认或 UI 验收依据。

### 7.2 主题文件与兼容

- 目录：`assets/theme/themes/<bright|dark>/<name>.json`；运行时扫描 manifest，不再依赖 Gradle 生成资源。
- 用户主题：`<appSupport>/themes/<id>.json`；背景图 `<appSupport>/theme_bg/<sha256_32>.webp`。
- 保持 schema 6 读取能力；schema ≤5 的圆角继承规则、被移除键（`text_accent`/`text_main`/`text_sub` 等）继续静默兼容或给专门提示。
- 新增 schema 7 仅追加可选键（如 `radius_*` 覆盖），旧 App 读到高版本拒绝并提示，不静默损坏。
- 导入导出：无图=JSON；有图=ZIP（内部路径与私有目录一致）；Zip Slip 防护、条目数与大小上限。

### 7.3 运行时切换（不再重启）

```
ThemeController (Notifier)
  ├─ 解析 ThemeSpec → ThemePalette（含派生）
  ├─ 背景规格 BackgroundSpec（mode/zoom/anchor/alpha/scrim）
  └─ MThemeScope(InheritedNotifier) 通知全树重绘
```

- 所有组件只从 `context.mTheme` 取 token，禁止硬编码颜色；播放器画面浮层例外（固定白/黑）。
- 跟随系统：`WidgetsBindingObserver.didChangePlatformBrightness` 切换亮暗，按“该类型默认主题”解析；不需重建页面。
- 主题编辑：右侧实时预览（首页/详情/设置三张采样卡），保存即生效；支持“恢复默认”。
- 背景图：页面背景层独立于内容层；图片预加载后淡入，避免闪白；列表页自动加 scrim（≥0.4）保证可读。
- 状态栏/导航栏：Android 按背景亮度设置图标明暗；PC 标题栏跟随主题。

### 7.4 必须保住的三条旧口径

1. `brand` 只允许纯色；带透明度会导致正文、按钮、进度条整片发虚。
2. 空心组件描边 = 它自己的文字颜色；危险入口 = 红字 + 红描边。
3. 压在视频画面上的元素一律固定配色（白/半透明黑），不接主题；有主题面板底的浮层跟主题。

---

## 8. 页面与路由

### 8.1 路由表

| 路由 | 页面 | 平台差异 | 主要数据 |
|---|---|---|---|
| `/splash` | 开屏 | 同 | 节日素材、预取结果 |
| `/` | 首页 | 手机底栏；平板/PC 侧栏 | 推荐、继续观看、观影数据 |
| `/live` | 直播 | PC 三栏；手机分组+列表+播放 | 频道、分组、当前节目 |
| `/library` | 片库 | 手机 2 列；PC 多列 | 分类、筛选、分页 |
| `/search` | 搜索输入 | 同 | 热搜、历史、联想 |
| `/search/result` | 多源结果 | PC 左侧源栏常驻 | 按源分组结果、分页 |
| `/detail/:sourceId/:vodId` | 详情 | 手机单列；平板双列；PC 三列 | 详情、选集、收藏、下载 |
| `/play` | 播放器 | 手机竖屏/横屏；PC 窗口/全屏 | 会话、轨道、进度 |
| `/history` | 观看历史 | 手机网格；PC 表格 | 历史、分组、统计 |
| `/favorites` | 收藏 | 手机网格/列表；PC 表格 | 收藏、片单、分组 |
| `/stats` | 观影数据 | 同 | 聚合统计、热力图 |
| `/downloads` | 下载管理 | 同 | 任务、进度、速度 |
| `/local` | 本地视频 | Android MediaStore；PC 目录 | 文件夹、视频、进度 |
| `/sources` | 源管理 | 同 | 订阅、批次、健康度 |
| `/sources/import` | 导入源 | 同 | 文件/URL/扫码/剪贴板 |
| `/settings` | 设置 | PC 限宽 720 居中 | 分组配置 |
| `/settings/playback` | 播放设置 | 同 | 内核、解码、缩放、跳过 |
| `/settings/download` | 下载设置 | 同 | 并发、限速、仅 Wi-Fi |
| `/settings/theme` | 主题与背景 | 同 | 主题列表、背景 |
| `/settings/theme/editor` | 主题编辑 | 同 | 12 色 + 背景 + 实时预览 |
| `/settings/theme/background` | 背景编辑 | 同 | 选图、缩放、位置、透明度、遮罩 |
| `/settings/lan` | 局域网 | Android 服务；PC 服务 | 开关、设备、配对码 |
| `/settings/plugins` | 插件 | 同 | 已安装 / 市场 / 更新 / 开发者 |
| `/settings/plugins/market` | 插件市场 | 同 | 索引、分类、搜索、权限、安装 |
| `/settings/logs` | 日志 | 同 | 业务日志 / 错误流 |
| `/settings/about` | 关于 | 同 | 版本、致谢、免责声明 |
| `/settings/update` | 检查更新 | Android APK；PC 安装包 | 版本、说明、下载 |
| `/onboarding` | 首次引导 | 同 | 免责声明、添加首个源 |
| `/disclaimer` | 免责声明 | 同 | 文本 |

**浮层路由**（不占页面栈，可深链）：`source-switch`、`episode-picker`、`download-picker`、`play-settings`、`confirm`、`color-picker`、`text-input`、`qr-scan`、`pair`。

### 8.2 页面通用结构

- `MPage` = 背景层 + 安全区 + 可选 `MTitleBar` + 内容 + 浮层宿主。
- 列表页：`MSkeleton` → 内容 / `MEmptyState` / `MErrorState`；下拉刷新自绘。
- 二级页：返回统一走 `MBackButton`；Android 支持预测性返回手势；PC 支持 `Alt+←`。
- 详情/播放深链：`mbox://detail?source=...&id=...`；通知与更新入口复用。
- 每次导航只创建一个 Controller；`autoDispose` 释放；播放会话独立于页面生命周期。

---

## 9. 首页重设计（含观影数据）

### 9.1 信息层级（手机）

```
┌ 顶部栏：品牌 / 源状态胶囊 / 搜索 / 主题快捷
├ Hero：继续观看（有历史）或今日推荐（无历史）
│   背景剧照 + 标题 + 评分·年份·类型·集数 + [继续播放 第N集] [详情]
├ 观影数据条（新）：本周时长 · 连续天数 · 本月看完 · [查看报告]
├ 继续观看（横滑，最多 10）
├ 今日热门（横滑）
├ 分类横区（电视剧/电影/综艺/动漫/纪录片）
└ 底部导航：首页 / 直播 / 片库 / 我的
```

- **Hero 优先级**：有未看完历史 → 用最近一条做“继续观看”Hero；否则用今日热门第一条。避免首页顶部永远是同一部推荐。
- **观影数据条**：默认展开 3 个指标 + 一条 7 天迷你趋势；点击整卡进 `/stats`；长按可隐藏；设置里可恢复。新用户无数据时整块不显示，不占位。
- **继续观看**：卡片 16:9 横版，底部渐变遮罩 + 进度条 + “第 N 集 · 剩 12 分钟”；长按移除单条（确认）；右滑“不再显示”（仅隐藏，不删历史）。
- **分类横区**：标题右侧“全部”进入 `/library` 并预选该分类；卡片 3:4。
- **下拉刷新**：保留旧内容，顶部细进度条；完成后 diff 更新，不整页闪白。
- **源状态胶囊**：绿=全部正常，黄=部分异常，红=全部异常；点击进 `/sources`。

### 9.2 观影数据模块规格

| 指标 | 定义 | 展示 |
|---|---|---|
| 本周观看 | 本周一 00:00 起有效观看时长合计 | `3.2 小时` + 环比上周 `+18%`（涨用 `success`，跌用 `text_sub`） |
| 连续天数 | 当天有效观看 ≥10 分钟记为活跃，连续活跃天数 | `连续 5 天` |
| 本月看完 | 进度 ≥95% 的影片数 | `看完 4 部` |
| 今日时长 | 当天有效观看 | 迷你条/趋势端点 |
| 最常类型 | 近 30 天按时长 Top3 | 片库页/报告页展示 |

**布局变体**

- 手机：一行 3 个 `MStatTile` + 7 天 `MSparkline`（高度 72dp）。
- 平板/PC：4 个 tile + 12 周 `MHeatmap` 缩略（点击进报告）。

**数据来源**：完全本地（`play_session` + `watch_daily`），启动即可算，不依赖网络；首页首帧后异步查询，先显示骨架再填入。

### 9.3 观影报告页 `/stats`

- 顶部：本周/本月/全部 三段切换。
- 总览：总时长、日均、看完部数、完成率、连续天数。
- 趋势：近 12 周柱状图（周合计），可点选单周。
- 分布：类型占比（横向条）、来源占比（Top5）、时段热力（7×24）。
- 明细：最近看完列表（海报 + 完成时间）。
- 操作：清空统计数据（独立于历史，需确认）；导出 CSV（P2）。
- 空态：插画 + “看一部影片，开始记录你的观影足迹”。

---

## 10. 收藏重设计

### 10.1 现状与问题

现有 `VodCollect` 只有 `vodId/sourceKey/name/pic/updateTime/subscriptionFingerprint`：
- 无法分组、无法标记状态、无法按进度筛选；
- 收藏后没有任何“接下来看什么”的信息；
- 源失效后只剩一个死卡片。

### 10.2 新模型

| 字段 | 说明 |
|---|---|
| `id` / `vodId` / `sourceId` | 唯一键：`sourceId + vodId` |
| `name` / `pic` / `type` / `year` / `area` / `remarks` | 展示与筛选 |
| `collectionId` | 所属片单（可空=未分组） |
| `status` | `want` 想看 / `watching` 在看 / `done` 看完 |
| `pinned` | 置顶 |
| `progressSnapshot` | 收藏时的集数与进度（用于“继续看”） |
| `note` | 个人备注（P2） |
| `createdAt` / `updatedAt` / `lastWatchedAt` | 排序 |
| `rawJson` | 原始详情快照，防源失效后信息全丢 |

片单表 `favorite_collection`：`id/name/sort/createdAt`，默认片单“我的收藏”。

### 10.3 页面结构

```
收藏
├ 顶部：搜索 / 视图切换（网格|列表）/ 多选
├ 智能分组 chips：全部 · 在看 · 想看 · 看完 · 追剧中 · 源失效
├ 片单横向条：我的收藏 · 自定义片单 + 新建
├ 内容：海报网格（3:4）或列表（海报+标题+进度+来源+更新时间）
└ 底部统计：共 N 部 · M 个片单
```

- **智能分组**（自动计算，不落库）：
  - 追剧中：`status=watching` 或存在播放进度且未完成；
  - 待看：`status=want` 且无进度；
  - 已看完：进度 ≥95%；
  - 源失效：`sourceId` 不在当前启用源中。
- **卡片**：海报 + 左上角状态点（在看=高亮、看完=success）+ 右下角集数/“未看”；列表视图多显示类型、年份、最后观看时间。
- **操作**：点击进详情；长按/右键菜单：加入片单、标记状态、置顶、移除、换源搜索。
- **批量**：全选/取消全选、移入片单、删除、导出（JSON/剪贴板）。
- **空态**：按当前筛选给不同文案（“还没有收藏”“这个片单是空的”“没有源失效的收藏”）。

### 10.4 交互细节

- 收藏/取消收藏：图标弹跳 180ms + toast；详情页与列表状态同步（同一 Provider）。
- 删除：确认框写明数量与不可恢复；取消不改数据。
- 片单管理：新建/重命名/删除；删除片单时影片回到“未分组”，不删收藏。
- 排序：最近添加 / 最近观看 / 名称 / 年份 / 评分（有则用）。
- 搜索：本地标题模糊匹配；结果高亮关键词。
- PC：表格列（海报缩略/片名/类型/状态/进度/来源/收藏时间），表头排序，行 hover 出操作。

---

## 11. 观看历史重设计

### 11.1 目标

一眼看懂：**看的是哪部、看到第几集、还剩多久、来自哪个源、什么时候看的**；并能快速续播或清理。

### 11.2 页面结构

```
观看历史
├ 顶部：返回 / 标题 / 搜索 / 视图切换 / 清空
├ 继续观看（顶部 1 大 + 2 小，或横滑 3 张）
├ 筛选 chips：全部 · 未看完 · 已看完 · 剧集 · 电影 · 源失效
├ 时间轴分组：今天 / 昨天 / 本周 / 更早（sticky header）
├ 列表：网格（默认 3 列）或列表（信息更全）
└ 底部：共 N 条 · 仅保留最近 70 条
```

### 11.3 卡片规格

| 元素 | 说明 |
|---|---|
| 海报 | 3:4，圆角 `radius_card`；底部 48dp 渐变遮罩 |
| 集数徽标 | 右下角“第 12 集”；电影显示“电影” |
| 进度条 | 底部 3dp；未完成=`text_highlight`，完成=`success` |
| 剩余时间 | 卡片下方：“剩 12 分钟” / “已看完 92%” / “刚看完” |
| 源徽标 | 左上角“源A”；源失效时红色“源未启用” |
| 时间 | 列表视图显示“今天 21:40”；网格视图 hover/长按显示 |
| 标题 | 单行省略；长按查看完整名称并复制 |

### 11.4 规则

- **去重**：同一 `sourceId + vodId` 只保留一条，更新 `updatedAt` 与进度。
- **同片多源**：不合并为一条，但同标题记录在列表视图加“同片 N 源”标记，点击可展开（P2）。
- **看完判定**：`position/duration ≥ 95%` 或播放结束；再次点击从 0 开始并 toast“已看完，重新播放”。
- **保留策略**：默认 70 条，可设 50–500；超出淘汰最旧，底部明示。
- **清理**：单条删除、多选删除、清空；均需确认；清空不影响下载任务与收藏。
- **失效源**：卡片置灰 + “源未启用”；点击弹选择：换源搜索 / 删除记录。
- **多选**：长按进入；底栏“删除（危险）/ 加入收藏 / 续播（单选）”；顶栏“全选/完成”。
- **隐私**：无痕模式开启时，播放不写入历史与进度（现有能力保留）。

### 11.5 PC 表格模式

| 列 | 说明 |
|---|---|
| 片名 | 海报缩略 + 标题 |
| 类型 | 剧集/电影 |
| 进度 | 进度条 + “第 N 集 · 剩 12 分钟” |
| 来源 | 源徽标；失效置灰 |
| 最后观看 | 绝对时间，可排序 |
| 操作 | hover 显示“续播 / 收藏 / 删除” |

支持列排序、Ctrl/Shift 多选、右键菜单、Delete 键删除（需确认）。

---

## 12. 观影数据指标与埋点

### 12.1 会话模型

```text
PlaySession
  id, vodId, sourceId, episodeIndex, episodeName
  startedAt, endedAt
  activeMs        // 有效播放毫秒
  positionMs, durationMs
  completed       // position/duration ≥ 0.95 或 ended
  device          // android / windows
```

**有效观看时长**：
- 仅在 `playing` 且（前台 或 画中画 或 后台播放开启）时累加；
- 缓冲、暂停、锁屏且未开后台播放不计；
- 心跳 5s 一次，异常退出最多丢 5s；
- 单次会话封顶 6 小时（防挂机）；同一影片间隔 <10 分钟切集合并为同一会话。

### 12.2 聚合表

```text
watch_daily(day, active_ms, session_count, completed_count)
watch_hourly(day, hour, active_ms)
watch_type_daily(day, type, active_ms)
```

- 写入会话结束时增量更新，不做全表扫描；
- 首页只查 `watch_daily` 最近 7 天与当月汇总；
- 报告页按需查询，结果缓存 60s。

### 12.3 口径

| 指标 | 口径 |
|---|---|
| 本周 | 周一 00:00 至现在（本地时区） |
| 环比 | 与上周同一长度比较；上周为 0 时显示“—”，不显示无穷大 |
| 连续天数 | 当天 ≥10 分钟计活跃；跨时区/改系统时间以本地日期为准 |
| 完成率 | 完成影片数 / 有进度的影片数 |
| 最常类型 | 近 30 天按时长聚合，未知类型归“其他” |
| 时段热力 | 按会话开始小时的时长分摊 |

### 12.4 隐私

- 全部本地存储，不上传；导出 CSV 由用户主动触发；
- “清空统计”只清 `play_session`/`watch_daily`/`watch_hourly`/`watch_type_daily`，不动历史与收藏；
- 无痕模式不产生会话记录。

---

## 13. 播放器方案

### 13.1 契约

```dart
abstract class PlayerKernel {
  Future<void> open(MediaRequest request); // url, headers, startPosition
  Future<void> play(); Future<void> pause(); Future<void> seek(Duration);
  Future<void> setSpeed(double); Future<void> setVolume(double);
  Stream<PlayerEvent> get events; // prepared/position/duration/buffered/ended/error/tracks
  Future<List<TrackInfo>> tracks(); Future<void> selectTrack(TrackType, String? id);
  Future<void> setScale(ScaleMode); Future<void> setSubtitle(SubtitleSource?);
  Future<Uint8List?> snapshot();
  PlayerCapabilities get capabilities;
}
```

- `PlayerSession` 管理“当前媒体 + 代数 + 请求头快照 + 进度键”，页面只订阅状态。
- 换源/切集 = 新 `MediaRequest`，旧会话 `dispose`；进度按 `vodId+sourceId+episode` 取最大。
- 错误分类：网络/解码/地址失效/DRM/未知；重试策略：本机代理失败→直连；401/403→去 Referer 重试；净化清单失败↔原地址互换一次；仍失败→换源。
- 加载看门狗 60s；到点释放会话并提供“重试/换源”。

### 13.2 Android 引擎（Media3，L1 适配）

- Kotlin 插件封装 `ExoPlayer`（Media3 1.11.1），Flutter 侧通过 `Texture` 显示；只实现 `PlayerKernel`，不含会话/换源/重试。
- 保留：FFmpeg 软解扩展、HLS/DASH/RTSP、音轨/字幕轨道、`CueGroup` 字幕回调、缓存数据源、下一集预载。
- 系统集成：`PlayService` 前台服务 + `MediaSession`、通知、音频焦点、PiP、后台播放、锁屏控制。
- 字幕：SRT/ASS/TTML/STL/SCC；ASS 用 libass（Media3 扩展或原生渲染），Flutter 只做样式叠加。
- 缓存：边播边缓存、容量 LRU、管理页统计 + 清理入口（补齐现有缺口）。

### 13.3 PC 引擎（media_kit / libmpv，L1 适配）

- 硬解自动（d3d11va/dxva2/videotoolbox），软解回退。
- libass 字幕、音轨切换、HLS、网络缓存参数。
- 画面比例/裁剪、旋转、色彩调整。
- 快照、逐帧（P2）、缩略图预览（P1）。
- 窗口全屏/无边框全屏；快捷键与鼠标滚轮音量；右键菜单。

### 13.4 自绘 HUD

- 顶栏：返回、标题、“第 N 集 · 源 · 清晰度”、投屏、更多。
- 中央：快退 10s / 播放暂停 / 快进 10s（垂直居中）。
- 底部：当前时间 + 进度条（缓冲/已播/滑块）+ 总时长；功能条：剧集/倍速/字幕/音轨/锁定/全屏。
- 手势：横滑 seek、左半亮度、右半音量、双击快进/快退（白色涟漪）、长按 2x、捏合缩放。
- 锁定：仅解锁键响应；锁定后隐藏其他控件。
- 自动隐藏 3.5s；暂停/打开浮层时不隐藏；鼠标移动重新计时（PC）。
- 所有画面浮层固定配色：背景 `#000000` 50%，内容白色；不接主题。

### 13.5 投屏

- DLNA：SSDP 发现（UDP 1900）+ SOAP 控制；`mbox_cast` 纯 Dart。
- 本机中继：Dart `HttpServer` 提供一次性媒体端点，支持 Range、请求头快照；Android 用前台服务保活，PC 在应用内运行。
- 播放侧只出快照（URL/headers），不复刻播放器内部状态。

---

## 14. 源引擎（最大风险）

### 14.1 现状能力

- JSON/CMS 源（大头）
- JS 源（QuickJS，`jsapi` 注入）
- Jar 源（JVM）
- Python 源（Chaquopy，Android only）
- WebView 嗅探（type 0）
- 广告过滤 + m3u8 净化

### 14.2 目标架构

```
SourceRepository（Dart）
  ├─ SourceConfigParser（JSON/CMS、订阅/批次、指纹）
  ├─ SourceRuntimeRegistry（不可变快照）
  ├─ Drivers
  │   ├─ CmsDriver（Dart，纯 HTTP + JSON）
  │   ├─ JsDriver（Dart FFI + QuickJS）
  │   ├─ HostDriver（Android：IPC → 源宿主）
  │   └─ SniffDriver（平台 WebView）
  ├─ SearchAggregator（并发、按源分组、每源翻页）
  ├─ AdFilter（Dart）
  └─ HlsPurifier（Dart + 本地 HTTP）
```

### 14.3 Android 源宿主（保留 jar/py）

- 独立进程 `:source_host`，复用现有 `:spider` Kotlin 实现（JarLoader/JsLoader/PyLoader/SpiderPY）。
- 崩溃隔离：宿主被 native abort 杀死，主 App 不受影响，标记该源冷却并提示。
- IPC：`MethodChannel` 传小参数；大结果（详情/播放列表）走本地 socket/共享内存文件，避免通道阻塞。
- 生命周期：按需启动，空闲 5 分钟退出；请求带 epoch/超时；宿主内限并发。
- 安全：仅本机回环，随机 token 鉴权；不对外暴露端口。

### 14.4 JS 源（双端）

- `flutter_js`（QuickJS）或自建 FFI；每个源独立 runtime，超时销毁重建。
- 对齐现有 `jsapi`：`req/joinUrl/md5/aes/base64/pdfh/pdfa/local/getProxy` 等；用兼容层适配不同源的写法差异。
- 执行限制：超时 30s（详情/列表）、60s（播放）；内存上限；死循环检测。
- 结果归一：`vod_id` 必须回写为请求 id；绝对地址改写导致的“详情被丢弃”问题在聚合层修正。

### 14.5 嗅探（type 0）

| 平台 | 实现 | 说明 |
|---|---|---|
| Android | 宿主内无头 WebView | 复用现有嗅探规则、20s 超时、广告过滤 |
| Windows | WebView2（隐藏窗口） | 需 WebView2 Runtime；缺失时降级为直接解析并提示 |
| macOS | WKWebView | P2 |

- 嗅探规则（`VideoParseRuler`）外置为 JSON，支持热更新（随订阅下发）。
- 嗅探失败不阻塞：直接走解析地址或换源。

### 14.6 平台能力矩阵

| 能力 | Android | Windows | 说明 |
|---|---|---|---|
| JSON/CMS 源 | ✅ | ✅ | Dart 实现 |
| JS 源 | ✅ | ✅ | QuickJS |
| Jar 源 | ✅ | ❌ | 宿主仅 Android |
| Python 源 | ✅ | ❌ | Chaquopy 仅 Android |
| WebView 嗅探 | ✅ | ✅（需 WebView2） | |
| 广告过滤 / m3u8 净化 | ✅ | ✅ | Dart |
| P2P（荐片） | ✅ | ❌ | 原生 .so 仅 ARM |
| 迅雷/磁力 | ✅ | ❌ | 原生 SDK |
| 投屏 DLNA | ✅ | ✅ | Dart |
| 局域网 | ✅ | ✅ | Dart HttpServer |
| 下载 | ✅ | ✅ | Dart；PC 无前台服务 |
| PiP / 后台播放 | ✅ | ⚠️ 窗口最小化/托盘 | P2 |
| 本地视频 | MediaStore | 目录扫描 | |

> 源管理页对不可用能力显示徽标“仅 Android”，不静默失败。

### 14.7 源兼容回归

- 建立 `tools/source_fixtures`：20–30 个代表性源（CMS/JS/Jar/Py），记录首页/分类/详情/搜索/播放的归一化快照。
- CI 每次改动跑 fixture 对比；差异需人工确认。
- 新增源解析错误分类：配置错误/网络/结构变更/需要嗅探/需要登录/地域限制。

---

## 15. 其他能力

### 15.1 下载

- Dart 引擎：任务队列（并发 1–3）、断点续传、HLS 分片（AES-128/密钥/IV/init 布局）、TS→MP4 重封装、磁盘预检、按来源/剧名分目录。
- Android：前台服务 + 通知；仅 Wi-Fi 策略；1DM+ 外部下载可选。
- PC：应用内下载，关闭前提示；托盘继续（P2）。
- 状态机：排队/下载中/暂停/完成/失败/校验中；进度 450ms 节流落库 2s。
- 安全：路径逃逸防护、文件魔数校验、空间不足提前失败。

### 15.2 局域网与备份

- LAN 协议保持与现有版本兼容：`/api/pair`（6 位码、限流、HttpOnly Cookie）、`/api/lan/*`；默认仅绑 `127.0.0.1`。
- 备份/还原的编排、快照、回滚、审计统一归 `BackupCenter`（§5.8）；`:transfer` 只负责 ZIP 读写与 LAN 传输，不决定备份顺序与提交策略。
- 备份 ZIP 兼容 schema 1/2/3，新增 schema 4（归档级 SHA-256 + 逐条目摘要）；导入前自动系统快照（1 小时租约），失败回滚。
- 日志库与日志文件不参与备份；主题/订阅/历史/收藏/配置按域导出。
- 数据域注册表：`config / subscription / theme / history / favorite / download / local_progress / search_history`。

### 15.3 更新

- Android：GitHub Releases + Gitee 镜像 + gh-proxy 回退；APK 下载、校验、FileProvider 安装；debug 只认 dev 预发布。
- Windows：安装包/便携 ZIP；下载后校验 SHA-256，提示重启；不做静默安装。
- 更新说明清洗：剔除 `<!-- dev -->` 围栏；按版本汇总；无用户可读内容不展示条目。

### 15.4 日志

- 业务日志：SQLite `log_entry`（模块/级别/时间/消息/上下文），批量写入，2 万条上限，按天清理。
- 错误流：Android logcat 采集（平台 channel）；PC 文件日志（8MB 滚动，48MB 总量）。
- 页面：双 Tab + 模块筛选 + 全文搜索高亮 + 导出 + 清空确认。
- 崩溃：全局 `FlutterError.onError` + `PlatformDispatcher.onError` + 隔离区错误；本地保存崩溃摘要，下次启动提示导出。

### 15.5 开屏与节日

- 素材选择：主题自定义 → 节日海报缓存 → 节日目录 → 默认动画。
- 支持图片/视频/Lottie；`splashBackground` 规则与主题一致。
- 烟花：自绘粒子，按“用户主动启动”判定；每日轮数/冷却沿用现有 JSON 规则；节气只显示不烟花。
- 首帧前预取首页；遮罩关闭后再装配首页，避免“先画空壳”。

---

## 16. 数据模型与迁移

### 16.1 新库表（drift）

```sql
source(id TEXT PK, name, url, type, enabled, sort,
       batch_id, batch_name, imported_at, fingerprint, raw_json)

vod_history(id INTEGER PK, vod_id, source_id, name, pic, type, year, area,
            remarks, episode_index, episode_name,
            position_ms, duration_ms, progress, completed,
            playlist_json, config_json, raw_json, updated_at)

vod_favorite(id INTEGER PK, vod_id, source_id, name, pic, type, year, area,
             collection_id, status, pinned, note,
             position_ms, duration_ms, progress,
             raw_json, created_at, updated_at, last_watched_at)

favorite_collection(id TEXT PK, name, sort, created_at)

play_session(id INTEGER PK, vod_id, source_id, episode_index,
             started_at, ended_at, active_ms, position_ms, duration_ms,
             completed, device)

watch_daily(day TEXT PK, active_ms, session_count, completed_count)
watch_hourly(day, hour, active_ms, PK(day,hour))
watch_type_daily(day, type, active_ms, PK(day,type))

play_progress(key TEXT PK, position_ms, duration_ms, updated_at)
download_task(id TEXT PK, ...)
log_entry(id INTEGER PK, module, level, message, detail, created_at)
search_history(keyword TEXT PK, used_at, count)
source_health(source_id TEXT PK, last_ok_at, fail_count, latency_ms)
```

索引：`vod_history(source_id, vod_id)`、`vod_history(updated_at)`、`vod_favorite(source_id, vod_id)`、`vod_favorite(collection_id, updated_at)`、`play_session(started_at)`。

### 16.2 旧数据迁移

1. **应用标识不变**：同一 `applicationId` + 原签名，新版本可直接读旧私有目录。
2. 首启检测 `databases/*`（Room）：
   - 复制旧库到临时文件，只读打开；
   - `vodRecord.dataJson` 解析为 `VodInfo` JSON → 写入 `vod_history`（保留 `raw_json`）；
   - `vodCollect` → `vod_favorite`（`subscriptionFingerprint` 保留）；
   - 旧进度表 → `play_progress`；
   - 旧日志库不迁移（按现有口径日志独立）。
3. 迁移前对旧库、`themes/`、`subscriptions/` 做快照；失败自动回滚并提示，不删旧数据。
4. 迁移完成后写 `migration_v1_done`，保留旧库备份 7 天。
5. **双端**：PC 首次启动无旧库，走空库 + 可选导入备份 ZIP。

### 16.3 兼容格式

| 格式 | 处理 |
|---|---|
| 主题 JSON schema ≤6 | 读取 + 迁移内存；导出写 schema 7 |
| 备份 ZIP schema 1/2/3 | 读取；导出写 schema 4 |
| 订阅 JSON/本地包 | 原样兼容；批次字段保留 |
| 配置键 | 保留旧键名映射表，未知键保留在 `raw_config` |
| 下载任务 | 旧任务列表只读导入，未完成的不自动续传（提示） |

---

## 17. 平台适配

### 17.1 断点

| 宽度 | 布局 |
|---|---|
| <600dp | 手机：底部 4 Tab；单列；详情单列 |
| 600–1023dp | 平板竖屏：侧边 72dp 导航；双列；详情双列 |
| 1024–1439dp | PC 紧凑：侧栏 220dp；内容最大宽 1200；详情三列 |
| ≥1440dp | PC 宽屏：三列 + 右侧信息栏；表格页充分利用宽度 |

- 字号随系统缩放 0.85–1.3；布局不得截断（按钮/标签自适应换行或等分）。
- 横屏手机：播放器全屏；其它页可双列。

### 17.2 Android

- `minSdk 24`、`targetSdk 36`；ABI：`arm64-v8a` 必需，`armeabi-v7a` 可选 flavor。
- 权限：网络、通知、前台服务、媒体读取（按版本）、相机（扫码）；存储走 SAF，不申请全盘权限。
- 系统集成：PiP、后台播放、MediaSession、通知、音频焦点、耳机按键、深链、分享接收（`VIEW` 视频/文本）、预测性返回。
- 刘海/挖孔/手势条：统一 `SafeArea` + `ViewPadding`；播放器沉浸式。
- D-pad/遥控：焦点遍历、选中放大 1.05、长按 OK、Menu 键；不依赖触摸。
- 保活：下载/局域网/播放各自前台服务，通知渠道分级。

### 17.3 Windows

- 窗口：默认 1280×800，最小 960×600；无边框 + 自绘标题栏；记忆位置/大小/最大化。
- 快捷键：

| 键 | 动作 |
|---|---|
| `Space` | 播放/暂停 |
| `←/→` | 快退/快进 10s |
| `↑/↓` | 音量 |
| `F` / `F11` | 全屏 |
| `Esc` | 关闭浮层 / 退出全屏 / 返回 |
| `Ctrl+F` | 搜索 |
| `Ctrl+,` | 设置 |
| `Ctrl+1..4` | 切换 Tab |
| `Alt+←` | 返回 |
| `Delete` | 删除选中（确认） |
| `Shift+F10` | 右键菜单 |

- 鼠标：hover 态、滚轮滚动、横向滚轮横滑、拖拽导入（订阅/备份/主题/视频文件）。
- 多选：Ctrl 点选、Shift 连选；右键菜单；双击全屏。
- 高 DPI：按系统缩放渲染；图标按 1x/1.5x/2x 资源或矢量。
- 文件：原生打开/保存对话框；拖放；最近使用目录。

---

## 18. 交互与视觉规范

### 18.1 状态矩阵

| 状态 | 视觉 | 行为 |
|---|---|---|
| Loading | 骨架屏（不转圈占满屏） | 可取消的显示取消 |
| Empty | 插画 + 主文案 + 次文案 + CTA | CTA 指向解决动作 |
| Error | 错误插画 + 可读原因 + 重试 + 复制详情 | 网络错误自动重试一次 |
| Offline | 顶部细条“网络已断开，展示缓存内容” | 恢复后自动消失 |
| Partial | 源部分失败：黄点 + “N 个源未响应” | 可展开查看 |

### 18.2 文案

- 用户语言，不暴露 `EXTINF`、`epoch`、`CSP` 等内部名词。
- 危险确认必须写清后果与不可恢复；按钮动词明确（“删除 12 条”而非“确定”）。
- 组件自解释：不写常驻说明；长说明收进“说明”图标。
- 标点用全角；数字与单位间加空格（`3.2 小时`）。

### 18.3 动效

- 页面转场：移动端 fade+slide 240ms；PC 淡入 180ms；共享元素用于海报→详情。
- 抽屉：240ms ease-out；弹窗：180ms scale 0.96→1 + fade。
- 按压：120ms；hover：120ms；焦点：0ms（即时，保证键盘可用性）。
- 禁止：滚动中模糊、长列表逐项延迟动画、超过 400ms 的阻塞动画。

---

## 19. 非功能指标

| 指标 | 目标 |
|---|---|
| 冷启动首帧 | Android 中端 ≤1.8s；Windows ≤1.2s |
| 页面切换 | ≤200ms 可交互 |
| 列表滚动 | 旗舰 120fps、中端稳定 60fps；jank <1% |
| 内存 | 浏览 <320MB；播放 <600MB；图片缓存 128MB/300 张 |
| 包体 | Android arm64 ≤45MB（不含源宿主可选模块）；Windows ZIP ≤60MB |
| 崩溃率 | 无崩溃会话 ≥99.5%；ANR <0.1% |
| 首屏数据 | 缓存优先 <300ms 出内容；网络刷新不闪白 |
| 耗电 | 后台播放 1 小时 <6%（1080p 硬解） |
| 可访问性 | 对比度 AA；焦点可见；语义标签完整；字号 1.3 不截断 |

---

## 20. 测试与 CI

### 20.1 测试金字塔

| 层 | 内容 |
|---|---|
| 单元 | 主题派生 parity、进度/完成判定、历史分组、收藏筛选、搜索聚合、配置解析、备份哈希、LAN 地址规则、HLS 净化、订阅批次 |
| Golden | 45 组件 × 明暗 × 3 断点 × 6 态；首页/历史/收藏/详情关键页 |
| Widget | 页面状态机、空/错态、表单校验、多选、键盘导航 |
| 集成 | Android 模拟器（JSON/JS 源）、Windows（本地文件、播放） |
| 兼容 | 旧库迁移、旧主题导入、旧备份还原、新旧版本互导 |

### 20.2 CI

```
analyze → custom_lint（禁 Material/越层）→ unit → golden → build android(apk, split abi)
→ build windows(zip) → 产物归档 → release notes 校验
```

- PR 必须：格式化、静态检查 0 error、新增逻辑有测试、golden 更新有说明。
- 发版：`dev` 出预发布，`main` 出正式；版本号与更新说明分离；APK 签名密钥不入库。

### 20.3 源码门禁

- `features/**` 禁 import：`material.dart`、`cupertino.dart`、`drift`、`dio`、平台 channel 实现。
- `aurora_ui` 禁 import MBox 业务包。
- `mbox_theme` 禁 import Flutter（纯 Dart，便于单测）。
- 禁止 `print`；统一 logger。
- 禁止在 UI 创建 isolate/线程；统一 `TaskScheduler`。

---

## 21. 里程碑

> 周期为单人 + AI 辅助的参考估算，按“可验收产物”推进，不按日期硬压。

| 阶段 | 内容 | 产出 / 退出标准 |
|---|---|---|
| M0 设计系统（2–3 周） | tokens、字体、图标、20 个基础组件、画廊、主题导入 | 画廊可跑；明暗/断点/6 态 golden 通过 |
| M1 骨架与中控（3–4 周） | 路由、Shell、drift、`mbox_control`（Kernel/Config/Info/Operation/Theme）、旧库迁移 | 空库/迁移库均可启动；配置单写入口；迁移回滚演练通过 |
| M2 源与搜索（4–5 周） | CMS/JS 驱动、源管理、聚合搜索、广告过滤、Android 宿主原型 | 20 个 fixture 源通过；宿主崩溃不影响主进程 |
| M3 浏览与详情（3–4 周） | 首页基础、片库、详情、选集、收藏/历史 v1 | 主链路可点通；断点续播正确 |
| M4 播放（4–5 周） | 双内核、HUD、手势、字幕、进度、PiP/后台 | Android/Windows 各 10 部样例片播放通过 |
| M5 进阶能力（4–5 周） | 下载、LAN、`BackupCenter`、投屏、直播、本地视频、插件层（pack/JS/市场；Python 随宿主） | 与旧版本互传/互备通过；还原失败可回滚；插件安装/回滚通过 |
| M6 新体验与打磨（3–4 周） | 首页观影数据、收藏片单、历史时间轴、PC 表格、性能 | 指标达标；可用性走查通过 |
| M7 迁移与发布（2 周） | 灰度、迁移监控、回滚预案、正式包 | 灰度无 P0；可回滚 |

**建议并行**：M0 与 M1 后半段可并行；M2 的宿主原型必须最早启动（风险最高）。

---

## 22. 风险与应对

| # | 风险 | 级别 | 应对 |
|---|---|---|---|
| R1 | Jar/Py 源在 Flutter 不可用 | 高 | Android 宿主进程保留；提前做 IPC + 崩溃隔离原型；PC 明示不支持 |
| R2 | WebView 嗅探跨端差异 | 高 | 平台各自实现 + 失败降级直连；嗅探规则外置 |
| R3 | 播放器能力对齐（HLS/软解/字幕） | 高 | Android 复用 Media3；建立 10 部样例片回归集 |
| R4 | 全自建组件工作量 | 中高 | 先做 20 个高频组件；低频用组合；严格禁 Material 防回退 |
| R5 | 主题兼容/派生漂移 | 中 | 复用旧 JSON + parity 单测；导入导出双向验证 |
| R6 | 旧数据迁移失败 | 中 | 快照 + 回滚 + 只读旧库 + 迁移报告；灰度 |
| R7 | 包体增大（引擎 + libmpv） | 中 | Android 按 ABI 拆分；PC 单独分发；资源压缩 |
| R8 | PC 端下载/保活/更新差异 | 中 | 明确“应用内下载”；更新用安装包；不做静默 |
| R9 | 源站结构变更 | 中 | fixture 回归 + 错误分类 + 快速换源 |
| R10 | 双端交互一致性 | 低中 | 共用组件 + 断点规范 + 双端走查清单 |
| R11 | 插件供应链/权限滥用 | 中高 | 签名+哈希、能力白名单、沙箱、权限确认、市场信任级别、全局禁用 |

---

## 23. 待决策（需拍板）

1. **底栏结构**：是否采用 4 Tab（首页/直播/片库/我的）？现有为 2 Tab（首页/我的）。
2. **Jar/Py 源**：确认 Android 保留、PC 不支持；还是接受 PC 也不支持 jar/py 的降级？
3. **Android 播放内核**：确认 Media3 为主、media_kit 仅作可选兼容内核？
4. **应用标识**：确认保持 `com.github.tvbox.osc.mbox` + 原签名做应用内升级？
5. **首页观影数据**：默认展示还是首次引导后展示？是否允许完全隐藏？
6. **主题默认**：默认继续用现有浅色/深色，还是把“极光”黑底作为默认新主题？
7. **历史保留条数**：保持 70 条默认，还是提高到 200/500？
8. **PC 支持范围**：v1 只做 Windows，还是同时出 macOS？
9. **收藏片单**：是否需要“更新提醒”（本地通知）？源更新信息不稳定，建议 P2。
10. **下载**：PC 是否必须支持关闭应用后继续下载（托盘/服务）？

---

## 24. 设计清单（可勾选）

### 24.1 中控层（Control Plane）

- [ ] `AppKernel`：P0–P7 启动阶段、就绪门禁、前后台、内部重启标记
- [ ] `ConfigCenter`：schema/默认值/校验/迁移链/原子提交/变更流/范围重置
- [ ] `InfoCenter`：AppInfo / RuntimeStatus / HealthSummary 只读投影
- [ ] `OperationCenter`：全局互斥、阶段进度、取消、超时、审计、中断标记
- [ ] `BackupCenter`：8 个备份域、导出/导入、系统快照、回滚、到期清理
- [ ] `ThemeCenter`：草稿/提交、实时生效、背景预加载
- [ ] `SessionCenter`：启动来源判定、开屏阶段、深链队列、播放会话注册
- [ ] `DiagnosticsCenter` / `UpdateCenter`
- [ ] 端口与 Fake：ConfigStore / BackupStore / Clock / DeviceInfo
- [ ] 门禁：features 禁 import `mbox_control/internal`、禁读文件/DB

### 24.2 设计系统

- [ ] 颜色 token（12 可配置 + 8 派生）与明暗基准
- [ ] 字体：Noto Sans SC + Inter，字号/行高/字重表
- [ ] 间距/圆角/描边/层级 token
- [ ] 图标库：现有矢量转 SVG → Dart 常量，24dp 网格
- [ ] 动效规范（4 档时长 + 曲线 + 减少动画）
- [ ] 组件画廊（6 态 × 明暗 × 3 断点）
- [ ] 焦点规范（可见环、遍历顺序、快捷键）
- [ ] 空/错/加载/离线状态模板
- [ ] 文案规范（术语、全角标点、危险确认）

### 24.3 组件（aurora_ui 通用 + mbox_patterns）

- [ ] `aurora_ui` 基础/容器/输入/导航/浮层/反馈/表格/通用图表
- [ ] `aurora_ui` 独立示例 App、6 态 golden、0 个 MBox 依赖
- [ ] `mbox_patterns`：MPosterCard / MHeroBanner / MStatTile / MTimelineList / MHistoryCard / MFavoriteCard / MEpisodeGrid / MPlayerHud / MSeekBar / MGestureLayer / MTrackMenu / MSourceBadge
- [ ] `mbox_theme_bridge`：12 色 + 9 圆角 → AuroraThemeData 映射
- [ ] 业务组件只接收 ViewModel/DTO，不读 Repository/Config

### 24.4 页面

- [ ] 开屏 / 首次引导 / 免责声明
- [ ] 首页（含观影数据）
- [ ] 直播（分组/列表/播放）
- [ ] 片库（分类/筛选/分页）
- [ ] 搜索输入 / 多源结果
- [ ] 详情（信息/选集/换源/收藏/下载）
- [ ] 播放器（竖屏/横屏/PC 全屏）
- [ ] 观看历史（时间轴/筛选/多选/PC 表格）
- [ ] 收藏（智能分组/片单/批量/PC 表格）
- [ ] 观影数据报告
- [ ] 下载管理
- [ ] 本地视频
- [ ] 源管理 / 导入
- [ ] 设置（播放/下载/主题/背景/局域网/插件/日志/关于/更新）
- [ ] 插件（已安装/市场/更新/权限/开发者）
- [ ] 主题编辑器 / 背景编辑器
- [ ] 浮层：换源/选集/下载选集/播放设置/确认/取色/输入/扫码/配对

### 24.5 功能

- [ ] 订阅导入（URL/文件/剪贴板/扫码/本地包/批次分组）
- [ ] 多源聚合搜索（两波并发/按源分组/每源翻页）
- [ ] 详情解析与选集（线路/倒序/快搜）
- [ ] 播放（双内核/字幕/音轨/倍速/缩放/跳过/锁定）
- [ ] 断点续播与看完判定
- [ ] 收藏与片单
- [ ] 历史与统计
- [ ] 下载（HLS/断点/重封装/预检）
- [ ] 局域网（配对/设备/导入导出）
- [ ] 备份/还原（系统快照/回滚）
- [ ] 投屏（DLNA/中继）
- [ ] 直播（分组/换源/密码/收藏频道）
- [ ] 本地视频（扫描/进度/删除）
- [ ] 主题（导入/编辑/背景/实时切换）
- [ ] 插件（安装/启用/更新/卸载/权限/市场）
- [ ] 插件扩展（订阅导入/过滤规则/主题包/字幕源/导出格式）
- [ ] 日志（业务/错误/筛选/导出）
- [ ] 更新（Android APK / Windows 安装包）
- [ ] 节日开屏与烟花
- [ ] 无痕模式
- [ ] 通知入口 / 深链

### 24.6 平台与质量

- [ ] Android 手机 / 平板断点
- [ ] Windows 窗口 / 快捷键 / 拖放 / 高 DPI
- [ ] D-pad / 遥控焦点
- [ ] PiP / 后台播放 / 通知
- [ ] 可访问性（语义/对比度/字号）
- [ ] 旧库迁移 + 回滚
- [ ] 旧主题 / 旧备份兼容
- [ ] 单测 / golden / 集成测试
- [ ] CI 双端构建与门禁
- [ ] 性能与包体达标

---

## 25. 附：与现有实现的“不要带过去”清单

1. 主题五通道反射换肤（InflaterFactory / ThemeResources / ThemeDrawables / ThemeStyles）——Flutter 不需要，且不应模拟。
2. `ThemeSweep` 遍历视图树补色、编译期 `theme_colors.xml` 生成。
3. `PlayFragment` 式上帝对象、`DetailActivity` 四套 epoch 并行。
4. 静态 `get()` 单例、UI 直调 DAO/仓储。
5. EventBus（已移除）与任何全局事件总线。
6. `AutoSize` 等比缩放。
7. XPopup / BRVAH / SmartRefreshLayout / Material 组件。
8. IJK 残留语义（playType=1）。
9. 重复的日志通道与 `println` 调试输出。
10. “主题保存要点两次”“删除正在使用主题先闪一下”这类流程缺陷。
11. 配置键散落在 `SystemConfig/PlayConfig/LiveConfig` 各管一段、页面裸读文件或偏好。
12. 把组合根 `AppCompositionRoot` 当业务中控用——它只允许接线，不允许写规则。
13. 备份/还原、清库、导入这类跨域长任务写在弹窗或页面里，页面一关就失联。
14. “各页各自 checkUpdate / 各自弹加载框”的分散全局操作。

---

> 下一步建议：先拍板 §23 的 10 个决策，再按 M0 产出组件画廊与主题 parity 基准；
> 同时启动 M2 的 Android 源宿主 IPC 原型（R1 是唯一可能推翻整体排期的风险）。

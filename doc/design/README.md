# MBox 页面与组件设计（基于现有主题）

> 状态：设计稿 v1（2026-12-12）
> 基线：**现有 App 的主题与组件形态**，不是 `新版设计参考/` 的黑底极光探索稿。
> 文件：[MBox-UI-Kit.html](MBox-UI-Kit.html)（组件库）、[MBox-Pages.html](MBox-Pages.html)（页面稿）、[mbox-ui.css](mbox-ui.css)（共享样式）。

---

## 0. 怎么看

1. 先开 **MBox-UI-Kit.html**：确认 tokens、按钮、输入、chip、开关、导航、卡片、浮层、播放器控件。
2. 再开 **MBox-Pages.html**：顶部切页面、切设备（手机 / 手机横屏 / 平板 / PC）、切浅色/深色。
3. 页面稿全部由组件库的 class 拼成，不单独写一套视觉；改组件会同步影响页面。

### 预览

![组件库](previews/01-components.png)
![手机首页](previews/02-phone-home.png)
![平板详情](previews/03-tablet-detail.png)
![PC 首页](previews/04-pc-home.png)
![局域网 Web](previews/05-lan-web.png)

> 稿里的海报是 **CSS 渐变占位**，不是内容素材；接入真实封面时只换 `.poster` 的背景层，不动布局。
> 页面稿是**布局与组件规范**，不是最终像素；实现时以 Flutter `aurora_ui` + `mbox_patterns` 为准。

---

## 1. 视觉基线

来源：

- `app/src/main/assets/theme/themes/bright/default.json`
- `app/src/main/assets/theme/themes/dark/default.json`
- `app/src/main/assets/theme/radius/theme_radii.json`
- `app/src/main/res/layout/`（首页搜索条、底部导航、详情、设置、下载等）

### 1.1 颜色

| Token | 浅色 | 深色 | 用途 |
|---|---|---|---|
| `bg_body` | `#faf8ff` | `#141414` | 页面底 |
| `bg_surface` | `#f1f1f9` | `#1a1a1a` | 页面/浮层共用面 |
| `surface_card` | 72% 面 | 72% 面 | 卡片、标题栏、底栏、搜索框 |
| `surface_float` | 96% 面 | 100% 面 | 弹窗、抽屉、气泡、悬浮钮 |
| `brand` | `#1f2937` | `#f2f2f9` | 文字主色 / 主按钮 |
| `text_highlight` | `#1890ff` | `#4291ff` | 链接 / 当前 Tab |
| `success` | `#08ca2c` | `#08ca2c` | 开关 / 完成 |
| `danger` | `#e5484d` | `#e5484d` | 危险操作 |

文字分级：主 `brand` 100%，次 60%，提示 40%，禁用 28–30%。边框：12% / 22%。

### 1.2 圆角

| Token | 值 | 用途 |
|---|---|---|
| `radius_page` | 26 | 页面大卡片、设置分组 |
| `radius_dialog` | 20 | 弹窗、抽屉外框 |
| `radius_card` | 18 | 海报卡、列表条目、信息卡 |
| `radius_btn` | 24 | 常规按钮、输入框 |
| `radius_chip` | 17 | 小标签、筛选 chip |
| `radius_thumb` | 12 | 小封面、缩略图 |

### 1.3 尺寸

- 底部导航 58dp；标题栏 54–58dp；搜索条 36dp；按钮 44/38/34dp；chip 34dp。
- 间距：4/8/12/16/20/24/32/40。
- 字号：10/11/12/14/16/18/20/24/32；字重 400/500/600/700。

---

## 2. 组件层

### 2.1 基础

`AText` `AIcon` `AImage` `ASurface` `ADivider` `ASkeleton` `AProgress` `ABadge` `ATag`

### 2.2 操作

`AButton`（primary/secondary/ghost/danger/danger-line；44/38/34）
`AIconButton` `AChip` `ASegmented` `ASwitch` `ACheckbox` `ARadio` `ASlider` `AStepper` `AColorPicker`

### 2.3 容器 / 数据

`ACard` `AGroupCard` `APoster` `AContinueCard` `AStatTile` `AListRow` `ATable` `AEmpty` `AError`

### 2.4 导航

`ATitleBar` `ABottomNav` `ARail` `ASidebar` `ATabs` `ABreadcrumb` `APageDots`

### 2.5 浮层 / 反馈

`ADialog` `AConfirm` `ABottomSheet` `ASideSheet` `APopover` `AContextMenu` `ATooltip` `AToast` `ALoading` `ASkeleton`

### 2.6 播放器

`MPlayerHud` `MSeekBar` `MGestureLayer` `MEpisodeGrid` `MTrackMenu`

### 2.7 MBox patterns

`MPosterCard` `MHeroBanner` `MStatTile` `MHistoryRow` `MFavoriteCard` `MSourceBadge` `MContinueCard`

> 通用组件进 `aurora_ui`；MBox 业务 pattern 进 `mbox_patterns`。两者都不读 Repository/Config，不发网络请求。

---

## 3. 页面

| 页面 | 关键内容 | 手机 | 平板 | PC |
|---|---|---|---|---|
| 首页 | 搜索、分类 Tab、继续观看、热门海报 | 3 列 | 5 列 | 6 列 |
| 直播 | 播放器、频道信息、分组、频道列表、节目单 | 单列 | 3 栏 | 3 栏 |
| 片库 | 分类/筛选、海报网格、加载更多 | 3 列 | 5 列 | 6 列 |
| 我的 | 本地用户、快捷入口、观看数据、播放/下载设置 | 单列 | 2 列 | 2 列 |
| 详情 | 预览、标题/评分、操作、源、选集、简介、推荐 | 单列 | 双栏 | 双栏 |
| 播放器 | HUD、进度、选集 | 竖屏/横屏 | 横屏 | 全屏 |
| 搜索 | 搜索框、历史、热词、多源结果分组 | 单列 | 2 组 | 2 组 |
| 历史 | 筛选、时间轴、批量管理 | 列表 | 列表 | 表格 |
| 收藏 | 智能分组、海报网格、批量 | 3 列 | 5 列 | 6 列 |
| 下载 | 下载中/已完成、任务卡、进度 | 单列 | 2 列 | 表格 |
| 源管理 | 当前源、订阅健康、直播源 | 单列 | 2 列 | 2 列 |
| 设置 | 播放/下载/主题/局域网/插件/日志/关于 | 单列 | 2 列 | 2 列 |
| 局域网 Web | 文件表、上传、配对、设备列表 | 单列 | 单列 | 双栏 |

---

## 4. 设备适配

| 设备 | 尺寸 | 导航 | 网格 |
|---|---|---|---|
| 手机 | 390 × 844 | 底部 4 Tab，58dp | 3 列 |
| 手机横屏 | 844 × 390 | 无导航，全屏播放器 | — |
| 平板 | 1024 × 768 | 左侧 76px 图标栏 | 5 列 |
| PC | 1440 × 900 | 左侧 216px 侧栏 | 6 列 |

实现用 **容器查询**（`container-type: inline-size`），不是按设备名写死；同一份页面结构在 390 / 768 / 1024 / 1440 下自动切换。

---

## 5. Web / LAN 复用

`mbox-ui.css` 的组件只依赖：

- CSS 变量（颜色/圆角/字号）
- 语义 HTML：`button` / `input` / `select` / `table`
- 容器查询 / flex / grid
- 不依赖 Android channel、Haptics、PiP、系统字体

所以 LAN Web 页面可以直接复用：

- `.search` / `.input` / `.btn` / `.chip`
- `.table` / `.card` / `.group-card`
- `.dialog` / `.sheet` / `.toast`

Flutter 侧映射：

| Web / CSS | Flutter |
|---|---|
| `--bg-body` / `--brand` / `--radius-*` | `AuroraThemeData` |
| `.btn-primary` | `AButton.primary` |
| `.chip` | `AChip` |
| `.poster` | `MPosterCard` |
| `.table` | `ADataTable` |
| `.dialog` / `.sheet` | `ADialog` / `ABottomSheet` |
| `.player-hud` | `MPlayerHud` |

---

## 6. 与架构的对应

```
aurora_ui        通用组件（按钮/输入/导航/浮层/表格/播放器控件）
mbox_theme_bridge 现有 12 色 + 9 圆角 → AuroraThemeData
mbox_patterns    MBox 业务组件（海报卡/Hero/统计/历史/剧集/播放 HUD）
features/*       页面，只用上面两层
```

`aurora_ui` 不 import 任何 `mbox_*`；`mbox_patterns` 不读数据/中控/网络；页面不直接写颜色。

---

## 7. 还没做

- 当前 App 的真机截图（仓库里没有成套当前视觉截图；需要连设备后补）。
- 真实海报/剧照素材（当前用 CSS 渐变占位）。
- 主题编辑器、日志、插件市场、观影数据报告的独立页面稿。
- 对比度审计（浅色/深色、6 态、键盘焦点、语义树）。
- Flutter 组件实现与 golden 基准。

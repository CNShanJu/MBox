# MBox Flutter 插件系统设计（L2-X 插件层）

> 状态：设计稿 v1（2026-12-12）
> 定位：非核心、可安装、可卸载、可扩展的能力层。插件不进入核心域，不直接碰数据库/文件/UI；
> 只通过**扩展点契约 + 能力代理**接入应用。
> 配套：[Flutter架构设计.md](Flutter架构设计.md)（分层/中控/数据层）、[Flutter重构设计清单.md](Flutter重构设计清单.md)（页面与功能）。

---

## 0. 结论先说

1. **插件是一层，不是一堆 if**：新增 `mbox_plugin`（L2-X），与领域服务并列；扩展点契约放 `mbox_extension_api`（L1），核心域只认契约，不认插件实现。
2. **插件分三类 + 一类预留**：`pack`（纯数据/资源）、`script`（runtime=js 双端沙箱 / runtime=python 仅 Android 宿主）、`native`（P2，默认禁用）。
3. **能力白名单**：安装时列权限、运行时逐次校验；默认拒绝，新增权限要重新确认。
4. **插件不渲染任意 UI**：只能提交声明式表单/动作，由 `mbox_ui` 渲染，避免“插件即任意代码 UI”。
5. **市场只做分发**：签名索引 + 包签名 + SHA-256；不静默安装、不静默更新、不允许降级（除非显式确认）。
6. **插件失败不拖垮主应用**：JS 独立 isolate、Python 在源宿主进程、崩溃 3 次自动禁用、启动安全模式。

---

## 1. 目标与非目标

### 1.1 目标

- 让“非核心但可扩展”的能力可以后装：订阅导入、过滤规则、主题包、开屏包、字幕源、导出格式。
- 用户可以自己开发插件：固定 manifest、固定扩展点、固定权限、固定 SDK。
- 插件与宿主版本解耦：`apiVersion` + `engines.mbox`，不兼容直接拒绝并说明。
- 插件可审计：安装、启用、调用、崩溃都有日志；权限可查、可撤销。
- 双端一致：`pack` 与 JS 插件双端可用；Python/原生插件明确标注平台限制。

### 1.2 非目标

- 不允许插件修改核心播放器/下载器/数据库实现。
- 不允许插件直接绘制任意 Flutter Widget。
- 不允许插件后台常驻、自启动、静默联网。
- 不在 v1 支持原生插件市场分发（仅手动安装，P2）。
- 不把插件作为“绕过审核的内容源分发通道”。

---

## 2. 插件类型

| 类型 | 运行时 | 平台 | 能做什么 | 风险 | 安装方式 |
|---|---|---|---|---|---|
| `pack` | 无代码，声明式 | Android / Windows | 主题包、过滤规则、开屏包、源模板、设置表单 | 低 | 市场 / 文件 |
| `script`（runtime=js） | QuickJS 独立 isolate | Android / Windows | 订阅导入、规则生成、字幕源、导出格式 | 中 | 市场 / 文件 |
| `script`（runtime=python） | Python（Android 源宿主进程） | Android | Python 订阅脚本、复杂解析 | 中高 | 市场 / 文件 |
| `native` | AAR / DLL / .so | 按平台 | 特殊解码/协议 | 高 | 仅手动 + 签名（P2） |

**判定口径**：

- 能用 JSON/资源表达 → `pack`，不给代码。
- 需要逻辑但可沙箱 → `script` + `runtime=js`。
- 存量 Python 脚本迁移 → `script` + `runtime=python`，仅 Android。
- 必须原生 → `native`，单独进程 + 严格签名，不进常规市场。

---

## 3. 扩展点清单（v1）

| 扩展点 | 契约 | 允许类型 | 典型用途 |
|---|---|---|---|
| `subscription.importer` | `SubscriptionImporter` | pack / js / py | 导入 `.py` 订阅、私有格式订阅 |
| `filter.rules` | `FilterRuleProvider` | pack / js | 本地广告过滤、域名/分片规则 |
| `theme.pack` | `ThemePackProvider` | pack | 主题包（11 色 + 圆角 + 背景） |
| `splash.pack` | `SplashPackProvider` | pack | 节日/节气开屏素材包 |
| `source.template` | `SourceTemplateProvider` | pack | 源配置模板、订阅模板 |
| `subtitle.provider` | `SubtitleProvider` | js | 字幕搜索/下载 |
| `export.format` | `ExportFormatProvider` | js | 自定义备份/导出格式 |
| `settings.panel` | `SettingsContribution` | pack | 声明式设置表单（不写 UI 代码） |

**v1 不做**：`home.section`（首页任意模块）、`player.overlay`（播放器 UI 注入）、`download.hook`（下载链路钩子）。这些会破坏核心稳定性，后续单独评估。

### 3.1 扩展点契约（Dart）

```dart
abstract interface class SubscriptionImporter {
  String get id;
  bool canHandle(ImportInput input);
  Future<Result<ImportPlan>> parse(ImportInput input, PluginContext ctx);
}

abstract interface class FilterRuleProvider {
  Future<Result<FilterRuleSet>> rules(FilterContext ctx);
}

abstract interface class ThemePackProvider {
  Future<Result<ThemePack>> load(PluginContext ctx);
}

abstract interface class SplashPackProvider {
  Future<Result<SplashPack>> load(PluginContext ctx);
}

abstract interface class SourceTemplateProvider {
  Future<Result<List<SourceTemplate>>> templates(PluginContext ctx);
}

abstract interface class SubtitleProvider {
  Future<Result<List<SubtitleItem>>> search(SubtitleQuery query, PluginContext ctx);
  Future<Result<SubtitlePayload>> resolve(String id, PluginContext ctx);
}

abstract interface class ExportFormatProvider {
  Future<Result<Uint8List>> export(ExportPayload payload, PluginContext ctx);
}
```

- 输入输出全部是 DTO；不允许把 Repository、Player、Widget 传给插件。
- 返回值必须可序列化/可校验；宿主先 validate 再落库/展示。
- 每次调用带 `timeout` 与 `CancellationToken`。

### 3.2 扩展注册表

```dart
abstract interface class ExtensionRegistry {
  void register<T>(String point, PluginExtension<T> ext);
  void unregisterPlugin(String pluginId);
  List<PluginExtension<T>> lookup<T>(String point);
  Stream<void> get changes;
}
```

- 实现在 `mbox_plugin`，接口在 `mbox_extension_api`。
- 核心域（source/theme/player/transfer）只查注册表，不 import 插件包。
- 插件卸载/禁用时按 `pluginId` 反注册；调用方每次 lookup 都拿最新列表。

---

## 4. Manifest 规范

插件包根目录必须有 `plugin.json`，UTF-8，字段固定：

```json
{
  "schemaVersion": 1,
  "id": "com.mbox.plugin.py-sub",
  "name": "Python 订阅导入",
  "version": "1.0.0",
  "apiVersion": "1.0",
  "type": "script",
  "runtime": "python",
  "entry": "main.py",
  "publisher": {
    "id": "com.example.dev",
    "name": "Example",
    "publicKey": "ed25519:..."
  },
  "engines": { "mbox": ">=4.0.0 <5.0.0" },
  "platforms": ["android"],
  "permissions": [
    "net:https://*.example.com",
    "source:read",
    "storage:plugin"
  ],
  "contributes": {
    "subscription.importer": {
      "label": "导入 Python 订阅",
      "extensions": [".py"],
      "priority": 100
    }
  },
  "settings": { "schema": "settings.schema.json" },
  "checksum": "sha256:...",
  "signature": "ed25519:..."
}
```

### 4.1 字段约束

| 字段 | 约束 |
|---|---|
| `id` | 反向域名，全局唯一；卸载后重装保持同一 id |
| `version` | SemVer；降级需用户显式确认 |
| `apiVersion` | 宿主扩展 API 版本；不匹配直接拒绝 |
| `type` | `pack` / `script` / `native` |
| `runtime` | `none` / `js` / `python` / `native` |
| `entry` | 相对路径，必须在包内；禁止 `..` |
| `engines.mbox` | 宿主版本范围；不满足显示“不兼容” |
| `platforms` | `android` / `windows` / `macos`；缺省=全部 |
| `permissions` | 能力白名单，见 §5 |
| `contributes` | 扩展点 → 配置（文件后缀、优先级、入口） |
| `settings.schema` | JSON Schema 子集，见 §9 |
| `checksum` | 包内容 SHA-256（不含 signature 字段） |
| `signature` | 发布者私钥签名；市场包必须有 |

### 4.2 包格式

`.mboxplugin` = ZIP：

```
plugin.json
main.py / main.js / assets...
settings.schema.json
LICENSE
```

- 大小上限：`pack` 30MB、`script` 20MB、`native` 50MB（P2）。
- 条目名只用于识别，**绝不当落盘路径**；解压到临时目录后按白名单复制。
- 构建可复现：固定时间戳、排序条目、排除系统文件。

---

## 5. 权限模型（默认拒绝）

| 权限 | 含义 | 执行方式 |
|---|---|---|
| `net:<host-pattern>` | 只能访问指定域名 | 宿主代理；禁止 localhost/私网/任意 IP；响应大小上限 |
| `storage:plugin` | 自己的数据目录 | 路径锁定 `<plugins>/<id>/data`；配额 50MB |
| `config:read:<scope>` | 读指定配置域 | 只读、脱敏；不含密钥 |
| `config:write:<scope>` | 写指定配置域 | 仅少数场景；写入仍走 ConfigCenter |
| `source:read` | 读当前源配置（脱敏） | 不含 Cookie/Token/密码 |
| `history:read` / `favorite:read` | 读历史/收藏 | 仅只读 DTO；不提供写 |
| `clipboard:read` / `clipboard:write` | 剪贴板 | 用户可见提示 |
| `notify` | 发通知 | 走系统通知渠道；限频 |
| `ui:toast` | 轻提示 | 由宿主渲染 |
| `ui:form` | 声明式设置表单 | JSON Schema；不允许自定义 Widget |
| `background` | 后台执行 | **v1 不开放** |
| `native` | 原生代码 | **P2，仅手动安装** |

规则：

1. 安装时逐条展示权限；用户可拒绝安装。
2. 更新时若新增权限，必须重新确认；权限减少自动通过。
3. 运行时每次调用都校验；插件拿不到宿主对象，只能调代理 API。
4. 权限与插件 id 绑定；卸载即撤销；禁用不删除授权记录（重新启用不再询问，除非权限变化）。
5. 所有网络请求经宿主代理，带插件 id、超时、大小上限、域名白名单；禁止 SSRF。

---

## 6. 运行时与沙箱

### 6.1 Pack

- 无代码；只读 JSON/图片/字体。
- 校验 schema、大小、路径；不执行任何脚本。
- 主题包必须通过 `ThemeCodec` 校验；过滤规则必须通过规则 schema。

### 6.2 JS

- 每个插件独立 QuickJS isolate；插件之间不共享全局。
- 内存上限 32MB；单次调用 5s，启动 10s；超时销毁重建。
- 只注入 `PluginContext`：`log`、`http`、`storage`、`config`、`clipboard`、`notify`、`toast`。
- 不注入 `dart:io`、`dart:ui`、Flutter、数据库、文件系统。
- 网络只能走 `ctx.http`（代理 + 白名单）；不允许 `fetch` 直连。
- 输出必须通过 DTO 校验；非法输出按失败处理，不落库。

### 6.3 Python

- 仅 Android；运行在 `android_source_host` 独立进程，不在主进程。
- 受限 builtins：禁用 `os`、`subprocess`、`socket`、`ctypes`、`importlib` 任意加载；只允许白名单模块（`json`、`re`、`base64`、`hashlib`、`urllib` 经代理）。
- 入口固定：`def parse(input: dict, ctx) -> dict`（订阅导入）；其他扩展点按契约。
- 超时 60s；内存上限 128MB；崩溃只影响宿主进程，主应用降级并提示。
- PC 无 Python 运行时；源管理/插件页标注“仅 Android”。

### 6.4 Native（P2）

- 独立进程加载；签名 + 手动安装；不进常规市场。
- 能力仍经代理；不允许直接访问主进程内存/数据库。
- v1 不实现，只预留 manifest 与拒绝逻辑。

---

## 7. 生命周期与状态机

```
discovered
  → downloading
  → verifying（签名/哈希/兼容）
  → staged（临时目录）
  → installed（原子移入 plugins/<id>/<version>）
  → enabled（注册扩展点）
  → active（首次调用时懒加载运行时）
  → disabled（反注册，保留数据）
  → updateAvailable（市场有新版本）
  → crashed（隔离/禁用）
  → blocked（签名/权限/兼容失败）
  → uninstalled（删代码，数据可选保留）
```

规则：

- 安装/更新/卸载走 `OperationCenter`，互斥组 `plugin`，有阶段进度。
- 更新先下载到 staging，校验通过再原子切换；失败回滚旧版本。
- 崩溃：24 小时内 3 次 → 自动禁用并通知；启动时若上次在插件加载阶段崩溃 → 安全模式（禁用所有脚本插件，保留 pack）。
- 禁用不等于卸载：扩展点反注册，数据与授权保留。
- 卸载默认保留 `data/`，用户可勾选“同时删除数据”；代码与缓存必删。

---

## 8. 插件市场

### 8.1 索引

`index.json`（签名）：

```json
{
  "schemaVersion": 1,
  "generatedAt": "2026-12-12T00:00:00Z",
  "name": "MBox 官方插件市场",
  "plugins": [
    {
      "id": "com.mbox.plugin.py-sub",
      "name": "Python 订阅导入",
      "publisher": { "id": "com.mbox", "name": "MBox" },
      "category": "source",
      "tags": ["python", "subscription"],
      "description": "导入 .py 订阅脚本",
      "icon": "https://.../icon.png",
      "screenshots": ["https://.../1.png"],
      "platforms": ["android"],
      "permissions": ["net:...", "source:read"],
      "versions": [
        {
          "version": "1.0.0",
          "apiVersion": "1.0",
          "engines": { "mbox": ">=4.0.0 <5.0.0" },
          "download": "https://.../py-sub-1.0.0.mboxplugin",
          "sha256": "...",
          "size": 123456,
          "changelog": "首个版本"
        }
      ]
    }
  ],
  "signature": "ed25519:..."
}
```

### 8.2 规则

- 支持多个索引：官方、社区、自定义 URL；按 id + publisher 去重，优先级可调。
- 索引签名验证失败 → 整个源标记不可信，不展示安装按钮。
- 安装必须展示：发布者、版本、权限、大小、兼容性、信任级别。
- 不静默安装、不静默更新；更新展示 changelog 与新增权限。
- 降级：默认禁止；用户显式确认 + 版本存在安全修复除外。
- 离线：从文件安装 `.mboxplugin`；可导出已安装插件（含配置，不含密钥）。
- 信任级别：`official`（官方密钥）/ `verified`（发布者验证）/ `community`（有签名）/ `unverified`（无签名，仅 pack 可装，强提示）。

### 8.3 市场页面

`/settings/plugins`：

```
插件
├ 已安装（启用/禁用/更新/卸载/权限/日志）
├ 市场（搜索/分类/平台筛选/排序）
├ 更新（可更新列表）
└ 开发者（本地加载，仅 debug；导入/导出包）
```

---

## 9. 配置 Schema 与设置界面

插件设置用 JSON Schema 子集，宿主渲染，不写 UI 代码：

```json
{
  "type": "object",
  "properties": {
    "apiBase": { "type": "string", "title": "接口地址", "default": "" },
    "timeout": { "type": "integer", "title": "超时（秒）", "minimum": 5, "maximum": 60, "default": 20 },
    "token": { "type": "string", "title": "令牌", "secret": true },
    "mode": { "type": "string", "title": "模式", "enum": ["fast", "full"], "default": "fast" }
  },
  "required": ["apiBase"]
}
```

- 支持：`string` / `number` / `integer` / `boolean` / `enum` / `array` / `object`。
- 宿主用 `mbox_ui` 的 `MTextField` / `MSwitch` / `MSelect` / `MStepper` 渲染。
- `secret: true` 存 `SecureStore`，不进备份、不进日志、不导出。
- schema 版本与迁移由插件提供 `settings.migrations`；宿主按版本升级，失败回退默认值并提示。
- 插件只能读自己的配置；写配置走宿主代理，校验后再落盘。

---

## 10. 目录与存储

```
<appSupport>/plugins/
├─ <plugin-id>/
│  ├─ <version>/            # 代码/资源，只读
│  ├─ data/                 # 插件数据，配额 50MB
│  ├─ cache/                # 可清理
│  └─ plugin.json           # 当前生效清单副本
├─ .staging/                # 下载/解压临时目录
├─ .index-cache/            # 市场索引缓存
└─ .state.json              # 启用状态/授权/崩溃计数
```

- 路径全部由宿主拼接；插件拿不到真实路径，只能通过 `ctx.storage`。
- 插件 id 做文件名安全化；禁止 `..`、绝对路径、符号链接。
- 卸载清理 `<version>` 与 `cache`；`data` 按用户选择保留。
- 备份：默认不备份插件代码；可选导出插件包 + 配置（不含密钥）。

---

## 11. 调用链（以订阅导入为例）

```
源管理页 → 选择 .py 文件
 → OperationCenter.start(importSource)
 → SourceImportService：
     1) 内置 importer 尝试
     2) ExtensionRegistry.lookup("subscription.importer")
     3) 按 priority 依次 canHandle
     4) 命中插件 → PluginRuntime.invoke(pluginId, "parse", input)
     5) 插件经 ctx.http/storage 读取，返回 ImportPlan
     6) 宿主校验 ImportPlan（站点/解析/直播/标志）
     7) SourceRepository 原子替换快照
 → InfoCenter 健康刷新 → 结果
```

关键点：

- 插件只返回 `ImportPlan`，不直接写配置/数据库。
- 导入仍由 `OperationCenter` 统一进度、互斥、回滚、审计。
- 插件失败不改变现有源；错误信息带插件 id 与失败阶段。

**本地过滤规则**：

```
FilterRuleService.rules()
 = 内置规则
 + pack 插件（rules.json，按 priority 合并）
 + script 插件（返回 FilterRuleSet，带超时）
 → 去重/校验 → 缓存 → AdBlocker 使用
```

**主题包**：

```
设置 → 主题 → 从插件导入
 → ThemePackProvider.load()
 → ThemeCodec 校验（schema/色值/圆角/背景）
 → ThemeCenter.importDraft()
 → 用户确认保存
```

---

## 12. 安全红线

1. 插件不得直接 import `drift`、`core_storage`、`dart:io`、Flutter、平台 channel。
2. 插件只能通过 `PluginContext` 访问能力；代理逐次校验权限。
3. 网络禁止 localhost/私网/任意 IP；域名白名单；响应大小与超时限制。
4. 文件只能写自己的 `data/`；禁止路径穿越、符号链接、可执行文件落盘。
5. 不允许插件动态加载原生库；native 插件单独进程 + 手动安装（P2）。
6. 不允许插件自定义 UI；只接受声明式 schema。
7. 签名/哈希校验失败、权限超限、兼容失败 → `blocked`，不执行。
8. 所有安装/更新/启用/崩溃/权限变更写审计日志；日志不含密钥。
9. 提供全局“禁用所有插件”和单插件“安全模式”入口。
10. 插件市场索引与包都必须签名；无签名仅允许 pack，且强提示。

---

## 13. 开发者 SDK

| 工具 | 内容 |
|---|---|
| `plugin.schema.json` | Manifest JSON Schema，编辑器补全 |
| `mbox-plugin` CLI | `create` / `validate` / `pack` / `sign` / `test` |
| JS 类型 | `mbox.d.ts`：`ctx`、扩展点入参/出参 |
| Python 类型 | `mbox_plugin.py`：`parse(input, ctx)` 与 DTO |
| 示例 | `examples/py-sub`、`examples/filter-pack`、`examples/theme-pack`、`examples/subtitle-js` |
| 本地调试 | debug 包支持从目录加载；release 禁止 |
| 测试台 | 模拟权限、超时、非法输出、崩溃 |

### 13.1 最小示例：Python 订阅导入

```python
# main.py
import json

def parse(input: dict, ctx) -> dict:
    text = input["text"]
    # 只做解析，不写文件、不直连网络
    sites = []
    for line in text.splitlines():
        if line.startswith("py://"):
            sites.append({"key": line[5:], "name": line[5:], "type": 3, "api": line[5:]})
    if not sites:
        return {"ok": False, "error": "没有找到 py:// 站点"}
    return {"ok": True, "sites": sites, "parses": [], "lives": [], "flags": []}
```

对应 `plugin.json` 的 `contributes.subscription.importer.extensions` 包含 `.py`。

### 13.2 最小示例：过滤规则包

```json
{
  "schemaVersion": 1,
  "id": "com.example.filter.local",
  "name": "本地过滤规则",
  "version": "1.0.0",
  "apiVersion": "1.0",
  "type": "pack",
  "runtime": "none",
  "contributes": {
    "filter.rules": { "file": "rules.json", "priority": 50 }
  },
  "permissions": ["storage:plugin"]
}
```

`rules.json` 使用现有过滤片段格式（关键词 / 域名 / 分片），导入时复用 `CustomFilter` 校验。

---

## 14. 版本与兼容

- `apiVersion` 主版本不兼容即拒绝；次版本向后兼容。
- `engines.mbox` 用 SemVer range；安装页显示“需要 MBox >= 4.1.0”。
- 插件配置 schema 有版本；升级时按 migrations 迁移，失败回退默认并提示。
- 宿主废弃扩展点时：先标记 deprecated（仍可用），至少跨一个大版本再移除。
- 市场索引可同时提供多个版本；用户可停留在旧版，但安全修复版本强制提示。

---

## 15. 失败与降级

| 场景 | 行为 |
|---|---|
| 插件崩溃 | 标记 crashed；3 次/24h 自动禁用；主应用继续 |
| 插件超时 | 取消调用；返回“插件无响应”；不重试超过 1 次 |
| 输出非法 | 拒绝结果；记录样本（脱敏）；提示插件错误 |
| 权限不足 | 拒绝调用；提示缺少权限；不弹系统授权 |
| 版本不兼容 | 不安装/不启用；显示所需版本 |
| 市场索引失败 | 用缓存索引；标记“可能过期”；不阻止已安装插件 |
| Python 宿主崩溃 | 主应用降级为 JSON/JS 源；提示“Python 源暂不可用” |
| 签名失败 | blocked；不允许启用；可手动删除 |

---

## 16. 里程碑

| 阶段 | 内容 | 退出标准 |
|---|---|---|
| P1 | Manifest/权限/目录/注册表 | 能安装 pack、启用/禁用、卸载 |
| P2 | JS 运行时 + 订阅导入扩展点 | 示例 JS 导入器通过；超时/非法输出被拦 |
| P3 | 市场索引 + 安装/更新/回滚 | 签名校验、权限确认、失败回滚通过 |
| P4 | Python 运行时（Android 宿主） | `.py` 订阅导入通过；崩溃隔离 |
| P5 | 过滤规则/主题包/字幕源扩展点 | 三个示例插件通过 |
| P6 | 开发者 CLI/SDK/本地调试 | 第三方可按文档产出可安装包 |
| P7 | 安全审计与灰度 | 权限/SSRF/路径/签名用例全绿 |

---

## 17. 验收清单

- [ ] 插件安装/更新/卸载有进度、可取消（安全点）、失败回滚
- [ ] 权限逐条展示；新增权限重新确认；卸载撤销
- [ ] pack 不执行代码；JS 无直连网络/文件；Python 仅在宿主进程
- [ ] 插件不能 import 宿主内部包；只能拿 `PluginContext`
- [ ] 网络白名单、私网拦截、响应大小/超时生效
- [ ] 路径穿越/符号链接/可执行文件落盘被拒
- [ ] 插件输出经 schema 校验后才落库/展示
- [ ] 崩溃/超时/非法输出不影响主应用
- [ ] 市场索引与包签名校验；无签名仅 pack 且强提示
- [ ] 主题包/过滤包/订阅导入/字幕源四个示例通过
- [ ] 开发者 CLI 可创建、校验、打包、签名、测试
- [ ] 全局禁用插件/安全模式可用
- [ ] 安装/更新/崩溃/权限变更都有审计日志

---

> 一句话：**核心域不认识插件，只认识扩展点；插件不认识应用，只认识能力代理。**

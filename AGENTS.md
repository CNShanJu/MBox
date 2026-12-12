# MBox 项目规则(AGENTS)

> 项目名:MBox(仓库 `CNShanJu/MBox`,原名 TVBoxOS-Mobile / 工程名 TVBoxMobile,更名已落地于代码与文档)。

> 本文件将仓库根目录《改进.txt》的限制与要求固化为**项目级规则**,所有代码改动(人工与 AI)必须遵守;
> 并沉淀安全审计中的**持续约束型**红线(见「七、安全与工程红线」,一次性修复明细不入本文件)。
> 原始文档见仓库根 `改进.txt`(经确认已纳入版本库跟踪,不再豁免提交);本文件是其在版本库中的权威落地,随 git 一起跟踪与演进。两份文件需保持一致,改规则/改要求时同步更新。

---

## 一、目标架构(依赖方向,强制)

目标按以下方向分层,依赖只允许自上而下,**禁止反向**:

```
app / feature
    ↓
业务 API:PlayerApi、SpiderService、DownloadFacade
    ↓
业务实现:player、spider、download
    ↓
基础设施:network、storage、state、log
    ↓
纯模型:model
```

- 业务模块只通过公开契约协作(接口/门面),具体实现放 internal 包。
- 禁止基础模块反向依赖业务或 UI。
- 同一领域模型只定义一次;跨模块不共享可变对象。
- 所有后台任务必须由模块级执行器管理,**页面/UI 不得自行创建线程池**。
- UI 组件不得读取全局配置(Hawk/ApiConfig 等)或访问业务单例;状态与事件经属性、接口或 ViewModel 传入。

## 二、模块边界(现状模块与残留治理)

现状:**10 个模块** —— `:app`、`:common`、`:core-network`、`:core-storage`、`:log`、`:player`、`:spider`、`:download`、`:share`、`:thirdparty`。
合模块已落地(契约与实现同模块后,靠**源码层门禁**守边界,不再靠 Gradle 拆模块):`:core-model`/`:core-utils`/`:state` → `:common`;`:spider-api` → `:spider`;`:player-api` → `:player`;`:crash`/`:TabLayout`/`:ViewPager1Delegate`/`:quickjs` → `:thirdparty`;`:ui-common` → `:app`(主题 JSON 在 `app/src/main/assets/theme/`,`generateThemeColors` 任务在 `app/build.gradle`)。

| 模块 | 边界要求 |
|---|---|
| `:common` | 全局共用:纯模型(`com.github.tvbox.osc.bean.*`,不依赖 Android/Hawk/Room/ApiConfig)+ 算法工具(AES/MD5/AdBlocker)+ 系统状态(`.state.*`);由原 `:core-model`/`:core-utils`/`:state` 三模块合并,包名不变 |
| `:core-network` | 收敛网络客户端(OkGoHelper/HttpClient/各 OkHttp 创建),业务不得自行 `new OkHttpClient.Builder()` |
| `:core-storage` | Room/缓存/配置收口,对外只暴露 Repository/类型安全 Config,不暴露 DAO;storage 不得依赖 spider/download/player |
| `:spider` | 爬虫**契约 + 实现同模块**(原 `:spider-api` 已并入):契约(SourcePage/Category/Detail/Search/Play 与 SourceConfigProviders/ParseConfigProviders/LiveChannelConfigApi/SourceLoaderApi/PlayUrlResolverProviders/SpiderFaultProviders)、QuickJS/JarLoader/ApiConfig/具体 Spider;**app/UI 一律经契约,禁止直连 `ApiConfig`/`JsLoader`/`PlayUrlResolver`**(`checkModuleDependencies` 已加该红线,白名单只剩组合根/启动注入点)。**py 源**:内嵌 CPython(Chaquopy 17.2,Python 3.13,仅 arm64-v8a,`spider/src/main/python`)执行 `.py` 源,入口 `PyLoader`(装载/缓存/冷却)+ `SpiderPY`(契约转发)+ `base.spider`(drpy 兼容基类)+ `requests`(标准库兼容层,不联网装 pip 包);`api` 以 `.py` 结尾的站点由 `ApiConfig.getCSP` 分流,`/proxy?do=py` 转 `SpiderPY.localProxy`;`SpiderPY` 负责把详情返回的 `vod_id` 归一成请求 id(页面按 id 相等判"是否当前详情",源改写成绝对地址会被整条丢弃)、超时按源自重试放宽(详情/列表 45s、播放 60s)且超时实例作废重建。Chaquopy 只能挂在一个模块上,**禁止再加第二个 Python 运行时模块**;py 源导入见订阅导入(`ORIGIN_PY`,列表徽标「py源」) |
| `:player` | 播放**契约 + 实现同模块**(原 `:player-api` 已并入):契约(PlayerSession/PlayerState/PlayerOptions/PlayerEvent/PlayerFactory)与 MyVideoView/Media3 同模块;UI 不得直接依赖具体内核 |
| `:thirdparty` | 纯第三方归堆,不依赖任何本仓模块:TabLayout(`com.angcyo.tablayout`)、CustomActivityOnCrash(`cat.ereza.customactivityoncrash`,原 `:crash`)、QuickJS(`com.whl.quickjs.*` + `src/main/jniLibs`,原 `:quickjs`) |
| `:download` | 只公开 DownloadFacade(enqueue/pause/resume/delete/observe 与 pauseAll/startAll/moveToFront/setPriority 等门面转发方法);Manager/Scheduler/Executor/Archive 等为模块内部实现 |
| `:share` | 分享/导入导出(传输层):契约(`ShareFacade`/`ShareTransport`/`ShareCapability`/`ShareLink`/`SharePackage`/`ShareManifest` 等)+ 实现(`online`=storage.to、`transport.lan`=局域网、`local`=本地文件)同模块;平台**可插拔**(注册顺序即优先级,`availablePlatforms/firstAvailable` 自动选可用平台),在线平台不可用时换实现而不改调用方。局域网 HTTP 服务在 `:app`,经 `transport.lan.LanShareHost` 桥接注入,故本模块**不得依赖 `:app`**;`internal`/`online`/`local` 为内部实现,**app 禁止 import**(门禁已加) |
| `:log` | 日志(LogStore + 落盘/Logcat 采集),不依赖任何业务模块 |
| `:app` 的 ui-kit/ui-common | 主题资源(原 `:ui-common`)与通用组件已全部收在 app 内(app 的 `res` + `ui/kit` package);组件成熟后再考虑拆模块 |

现状残留(持续治理,新代码勿新增同类):
- app 仍直用 `MyVideoView`/Media3、`PlayerTrackHelper` 经内核能力接口分发(播放器收口长线)。
- **旧 ExoPlayer 已迁至 Media3 1.11.1**(匹配 compileSdk 36):类型 2 沿用旧配置,`EXOmPlayer`/`xyz.doikki.videoplayer.exo` 为兼容类名,实现只用 `androidx.media3`。禁止重新引入 `com.google.android.exoplayer` 依赖或旧包 import;Media3 各组件必须同版本,UI 不得 import `androidx.media3`。取流复用组合根注入的客户端,每个媒体源独立持有请求头快照;音轨/字幕选择用 `Tracks`/`TrackSelectionOverride`,字幕回调用 `CueGroup`。真机行为待用户人工回归。
- **IJK 播放内核已移除**(2026-10 体积优化,参照 AVBox):原 IJK(内置 FFmpeg ~12MB,`libijkffmpeg.so`/`libavcodec`/`libavutil`/`libswresample`/`libijksdl`/`libplayer`/`libffmpeg_jni`/`librtmp-jni`)删除,播放器收敛到 **Media3 + 系统内核**;软解能力改由 Media3 FFmpeg decoder 提供(`org.jellyfin.media3:media3-ffmpeg-decoder`)。禁止重新引入 IJK(`tv.danmaku.ijk.*`/`xyz.doikki.videoplayer.ijk.*`/`libijkffmpeg.so`)或旧 ExoPlayer。playType 语义:0 系统、2 Media3(原 1=IJK 作废,存量 1 回落到 Media3)。
- `:core-network` 已只剩网络职责(OkGoHelper/HttpClient/HttpUrls/FCallBack/HCallBack/SSLCompat/urlhttp 的 brotli 拦截器);AES/MD5/AdBlocker/AppLog/LOG 已迁出。残留:网络客户端装配与通用工具仍同包,后续可按职责再分目录。
- **日志只有一条写通道**:业务日志一律 `LogStore`(`:log` 模块,结构化落 Room),错误流由 `LogcatCapture` 落 `filesDir/app_logs/logcat-*.log`;旧 `AppLog` 按天文件通道**已删除**(它与 LogStore 共用 `"app_log"` 开关,一开日志就双写且 `app-*.log` 永不清理、界面不可见;调用点已全部迁移)。新代码**不得再新增文件级日志通道**。
- `:spider` 字符串通道(SpiderContentApi)为过渡兼容层,新功能不得新增字符串协议依赖。
- 订阅启动的文本解码、Gson 建树、站点/解析/直播/解码配置装配、缓存与偏好落盘、Jar 校验/加载均由 `:spider` 模块共享执行器处理;完整配置快照、嗅探规则与广告名单就绪后在主线程整体替换引用并派发回调,禁止后台原地修改已发布集合。配置与 Jar 请求须保留过期自检;Jar 下载按请求隔离,加载成功后才提交缓存和候选加载器,加载失败或请求过期须恢复旧缓存,进程中断后的备份也须在下次校验前恢复。首页分类/列表解析继续使用共享执行器。
- app 已无直连 `:spider` 实现的代码:批量下载解析经 `PlayUrlResolverProviders`(spiderapi 契约,组合根注入 `SpiderUrlResolverImpl`),JS 源运行态(取消在跑任务/清空源实例)经 `SourceLoaderProviders.stopAllSourceTasks/resetSources`。门禁 `spiderImplAllow` 白名单已收净,只剩组合根 `di/AppCompositionRoot`、启动 `base/App`、`server/ControlManager` 三个装配/注入点。
- 未建 `:playback` / feature-* 模块(第三/四阶段,需真机回归环境再动)。

## 三、大页面拆分目标(§三)

- **PlayFragment**:应拆为 PlayFragment(只绑 View/生命周期)+ PlayViewModel(页面状态)+ PlayCoordinator(换源/解析/重试)+ PlayerSession(播放控制)+ SubtitleCoordinator + PlayHistoryRepository。
  - Fragment 不应直接持有 Spider、ExoPlayer 或 DAO;解析/嗅探引擎已抽 `util/player/PlayParseCoordinator`。
  - 已抽:`PlayRequest`/`PlaySessionKeys`/`PlayedVodKey`/`SubtitleCoordinator`/`PlayHistoryRepository`/`PlayParseCoordinator`;剩余大块(startPlayUrl 等)仍与控制器耦合,拆分需真机回归。
- **DetailActivity**:应拆 DetailViewModel/DetailRepository/EpisodeSelectionState/DetailDownloadCoordinator/QuickSearchCoordinator;Activity 只处理导航、弹窗、视图事件。
- **SourceViewModel**:只依赖 SpiderService 等契约(可 FakeSpiderService 做 JVM 单测),不得直调 `ApiConfig.get().getCSP()` 之类具体爬虫。

## 四、依赖注入(§四)

- 不强制全面引入 Hilt;先建 app 层组合根 `AppCompositionRoot`(network/storage/spider/download/players 等)。
- 静态 get() 保留为兼容入口;新代码一律构造注入接口;ViewModel 经 Factory 取依赖;旧调用逐个迁移后静态入口清零。
- 依赖注入的目的是可替换实现与便于测试,不是为框架而框架。

## 五、状态与事件(§五)

- 页面状态:ViewModel + LiveData(逐步 Kotlin 化后 StateFlow);一次性页面事件用明确 Event 类型。
- 跨页状态(下载/播放):由 Facade 提供订阅接口(如 `DownloadFacade.DownloadStatusListener/TaskProgressListener`、`PlaybackSessions`)。
- 系统状态(电量/网络):统一 SystemStateMonitor。
- **EventBus 已全仓移除(app + download,依赖已从 classpath 删除),禁止再引入**;跨页/模块事件一律用直调、Facade 订阅接口或明确监听器(如 `DownloadFacade` 内部经 `DownloadManager.EventSink` 直调扇出、播放通知经 `PlayService.onPlaybackNotify` 直调)。`checkModuleDependencies` 已加 app 层 EventBus 红线;移除依赖后任何模块新增 EventBus 均编译不过。

## 六、验收红线(新代码不得触碰)

1. app 内基本搜索不到 `getCSP()`、`DownloadManager.get()` 与具体播放器内核直调(见 `checkModuleDependencies` 门禁)。
2. UI/页面层禁止裸读 Hawk 或具体配置单例(一律经业务 Config 门面读写,如 SystemConfig/LiveConfig/PlayConfig/SubscriptionConfig;底层为 core-storage `PrefsDataStore`/DataStore)。
3. UI 禁止自建线程池;禁止 `(Activity) context` 强转具体 Activity 依赖弹窗/组件(依赖经构造注入窄宿主接口)。
4. 禁止引入/使用 EventBus(已全仓移除,依赖不在 classpath);跨页/模块事件一律直调或经 Facade 订阅接口。
5. 模块依赖只增公开契约接口;Gradle 依赖默认 `implementation`,谨慎 `api`。
6. 业务/后台任务必须用模块级共享执行器(如 `HeavyTaskUtil`),且带取消/过期自检语义(epoch),不得每轮 new 线程池后 shutdown 了事。
7. **后台动作必须有前台可见反馈**:任何「用户主动触发、后台耗时不可感知」的动作(退出登录/清理/导入导出/扫描/校验等),在前台必须挂可见的状态窗口(如 `DialogCoordinator.loading` 的 `LoadingDialog.setHint(...)`、进度条或结果提示),**禁止让用户干等、界面毫无动静**。示例(2026-10-25 教训):清凭据后调各源 `action("logout")` 后台要十几秒,原实现直接丢后台线程不弹框,用户只见页面无反应、logcat 也因 `System.exit` 提前杀进程而打不出日志;正确做法是「先弹加载框(hint 写明在做什么)→ 后台跑完(带超时)→ 收起加载框 → 弹结果/确认框」。长耗时后台动作若可取消,加载框应挂 `setOnCancel` 给用户退路。
8. 所有可滚动组件(RecyclerView/ScrollView/GridView/横向列表等)必须保留**内边距**并配合
   `clipToPadding=false` 让首/末内容不贴到屏幕或容器边缘滚动;禁止内容贴边滚动影响视觉效果。
9. 用户主动触发的删除、清除、清空操作必须先弹确认框;取消后不得改动数据。批量操作应说明影响范围,
   删除正在使用的直播源等会改变当前选择的操作应说明后续行为;输入框清字和页面临时状态重置不属于此类。
10. **新增源码一律用 Kotlin(`.kt`),禁止新建 `.java` 文件**(类/接口/数据类/对象/扩展等全部 .kt)。
   修改既有 `.java` 文件时,优先就地转为 `.kt`(可用 IDE 转换,转换后须保持公共契约与行为不变,
   不得借转换顺带改逻辑);确需保留 Java 的场景(如必须保持 Java 签名的既有代码、第三方 Jar 反编译产物)
   属例外,须在提交说明中写明原因。转换遵循现有包结构与依赖方向,不改变对外接口与调用方代码。
11. **组件自解释,不得堆砌说明文本(2026-12-04 用户口径,强制)**:卡片/弹窗/列表项上**禁止**常驻一段段的「怎么用」提示、示例讲解和注意事项。交互要靠设计让人一眼看懂,而不是写一段话去解释:控件选型与命名直接表意(选项用等宽的选择键,不用挤在一行会溢出的单选钮;术语用用户听得懂的话,不暴露 `EXTINF` 这类内部名词;示例放进输入框占位)。确需说明的长内容收进标题栏「说明」图标或独立说明页;校验与结果反馈用 toast,或只在出错时出现的就地文案。单选项横排必须等分可用宽度(或换行),任何字号缩放下都不得被挤出可视区或截断。参照:`CustomFilterEditDialog` 原先「三个单选钮 + 一行模式说明 + 一行注意事项」在 260dp 内溢出,现为「匹配方式三等分选择键 + 输入框占位示例」,零说明文本。

## 七、安全与工程红线(持续约束)

**网络与 TLS**
- **忽略证书错误由用户自行控制(2026-10-05 用户口径)**:HTTPS/TLS 默认校验证书与主机名,WebView 默认拒绝(cancel)。设置页保留“忽略证书错误”开关(默认关闭),开启后对所有网站统一生效,无需逐个输入域名;WebView 立即生效,统一网络客户端重启应用后生效。不得绕过该开关无条件放行,分享/备份还原不得自动启用该本机设置。
- 局域网/回环服务(RemoteServer 等)按需启动、用毕即停;对外暴露最小化,敏感操作必须带鉴权/令牌,禁止无鉴权读写。用户确认关闭局域网服务后,须立即停止对外监听、清除已配对设备并恢复仅本机回环;若异常残留对外监听,状态提示必须如实显示。
- **局域网配置扫码与导入(2026-10-05 用户口径)**:扫描有效连接二维码后直接使用链接与配对码连接,不回填输入框要求再点“连接”;取消或无效二维码不得自动连接。配置导入成功并完成落盘后自动重启 App,发起前显式标记内部重启,不得触发烟花、自动检查更新与首页“上次看到”等用户启动动作;导入失败须恢复本轮写入前的记录和配置(含主题、背景图与本地订阅文件),不自动重启。只有完整恢复才可提示已恢复;恢复异常须明确提示并保留文件快照。发起重启失败时撤销来源标记并提示。

- **本地备份还原前的系统保护(2026-10-05 用户口径)**:使用本地 ZIP 或旧版目录备份前,先为当前设置/订阅与播放历史/收藏创建系统临时备份;保护备份失败则停止还原。系统备份存于应用私有目录,名称使用真实本地时间 `yyyy-MM-dd-HH-mm-临时备份数据`,按数据内容 SHA-256 去重(不把 ZIP 时间、条目顺序与清单元数据计入),同数据复用并更新保护时间,另以归档 SHA-256 校验完整性。列表删除入口改为由 `D:\Code\Video\LiteIcon\说明2.svg` 转换的说明图标,点击说明自动备份及回滚用途;系统备份禁止手动删除。用户主动使用系统备份还原成功后删除该项,失败保留;其余系统备份在距最近保护时间满一小时后的下一次 App 启动清理,清理在首页首帧后交共享后台执行器,不得删除正在使用的备份或普通手动备份。还原失败自动尝试回滚,只有完整恢复才能提示已恢复;系统回滚须恢复原设置键集合与原数据库缺失状态,本机私有/鉴权与证书开关不跨备份迁移。成功还原显式标记内部重启后重启 App。

- **日志独立与备份操作留痕(2026-10-05 用户口径)**:手动备份、系统临时备份及其还原/回滚均不得复制、覆盖或删除独立日志数据库与 `app_logs` 文件;日志开关、级别和保留天数(`app_log/log_level/log_retention`)不参与备份/配置转移,旧包中的这些键忽略,系统精确回滚也保留本机日志配置。手动备份创建/删除、系统备份创建/去重复用/使用后删除/到期删除均须经 `LogStore` 记录业务日志,包含备份名、删除原因与成功/失败状态,批量部分成功必须逐项如实记录。沿用本机日志门控,备份操作不强制开启日志;还原自动重启前须在共享后台执行器限时冲刷并等待已接收业务日志写入,不得在主线程等待,日志写入异常不得把已提交的还原改报失败。

**输入与文件安全**
- 本地路径一律防目录穿越:拼接前校验并规范化,拒绝 `..`/绝对路径逃逸出目标目录。
- 解压(压缩包/归档)防 Zip Slip:每个条目的最终落盘路径必须位于目标目录内,解压前校验。
- HLS/代理分片等高频落盘必须节流/限频,禁止无界写盘。

**数据、并发与性能**
- Room/DB 查询禁止主线程执行;需即异步(协程/执行器)或缓存预热。
- Gson 等解析器复用实例并建索引/缓存,禁止热路径重复构建;UA 等常量数组化,避免每请求新建数组。
- 启动阶段不做阻塞式删缓存/重 IO;大资源懒加载,页面销毁即释放。
- 开屏只并行预取首页数据,为较长的数据加载提供动画缓冲。开屏可见期间不得装配或绘制首页 Fragment/组件:首页壳(ViewPager、底栏)也须延迟 inflate,不能只设 `GONE` 掩盖已创建的组件;遮罩关闭后才创建首页 Fragment、装配子页面并绘制首帧,让用户看到组件出现。
- 开屏数据先就绪时可提前撤下动画;动画先播完时停留最后帧 **300ms** 后直接进入首页,不继续等数据,也不设 20 秒内容兜底(素材解析或播放异常的兜底仍保留)。`MainActivity#maybeDismissStartupSplash` 保持该时序;开屏动画只播一次。数据请求尚未结束就入场时,首页须接收同一轮结果,不得重复发起首屏请求。
- 开屏预取默认首页热播、订阅分类及“关闭主页推荐”时首个分类的数据;大块 XML/JSON 解析不得占用动画所在的主线程。气泡、提示及自动检查等可见窗口在首页首帧之后再派发;节日素材选择继续集中在 `SplashContentSelector`,按需扩展图片/视频类型。
- **启动来源统一判定(强制;2026-10-04 用户口径)**:只有用户主动从桌面/启动器重新打开 App 的真正启动,才触发开屏烟花、自动检查更新与首页“上次看到”;这些动作仍须遵守各自的首帧及展示时序。更换主题、订阅源、开启本地服务等配置生效流程发起的进程/任务重启属于**内部重启**:发起方须显式传递一次性启动来源标记,新主页创建时消费,不得仅以启动页进入 `MainActivity`、进程冷启动或 Activity 重建推断用户主动启动。后台返回、Activity 重建/系统恢复与内部重启均不得触发上述用户启动动作,也不得消耗烟花次数;内部重启仍须正常完成开屏、配置装配与首页初始化。
- **“我的”页节日与启动烟花(强制;2026-10-04 用户口径)**:“我的”页顶部左侧沿用当前应用名,大字**单行**显示(含 Debug 后缀也不得换行);右侧仅在节日当天显示节日名(12sp),与应用名底部对齐,平日留空,不显示公历日期与农历日期;不要放到首页。节日名当天有节日时可点击,进入节日海报大图页:与开屏同一套铺满 + 按图锚点裁切(标题不能被裁),同日命中多个节日时一页一张、上下滑动切换,支持保存到相册(`Pictures/MBox`);平日不可点、也不显示提示。节日烟花仅在符合上述用户主动启动判定且开屏关闭、底栏完成首帧后播放;从后台切回 App、应用内页面返回、Activity 重建/系统恢复及内部重启均**不触发、不占次数**。每组烟花都重复原有手指长按的 **3 朵错峰发射动作**,组与组也须错开,禁止同时齐射:普通宽度的底栏在两个图标中心及其中点各放一组,共 **3 组 9 朵**;底栏宽度达到 **600dp** 的大屏再加入左边缘与左图标中心的中点、右图标中心与右边缘的中点,共 **5 组 15 朵**。元旦、除夕、农历正月初二至初十:每个本地自然日最多 3 轮,第 2/3 轮各须距上一轮实际发射**至少 2 小时**(满 2 小时可触发);农历正月初一:每次真正启动都发射,**不限次数、不受冷却约束**。记录按本地日期持久化,次日启动时若存在旧日记录则删除,无记录时直接跳过;动画未启动不得消耗次数。清理、准入/拒绝、发射及撤销都走 `LogStore` 业务日志。**Debug 与 Release 均使用设备真实本地日期和时间**,节日显示、烟花准入与跨日清理共用真实时钟,禁止固定节日预览日期。
- 节日启动烟花每次先**随机打乱 3/5 个发射点的播放顺序**,不能固定从左到右,每个点仍恰好播放一组。各组不必等前组结束:第一组立即启动,后续每组相对前一组**随机延后 100～500ms**(逐组累加),允许动画交叠;每组内部继续沿用原长按三朵的错峰节奏。此时“3/5 组”指一次 App 启动中的动画组数,与“每日最多 3 轮启动动作”是两种计数,不得混淆。
- **节日规则以单独 JSON 为准(强制;2026-10-04)**:现有节日和**二十四节气**的名称、简介、显示与否、是否播放启动烟花、每日轮数、下一轮冷却小时数统一在一份节日 JSON 中维护,二十四节气须能在“我的”页顶部节日位置显示,但**节气不得触发烟花,即使 JSON 将其烟花开关设为 true 也忽略**;公历 10 月 1 日国庆节应播放烟花。公历/农历条目使用相同日期字段与配置字段,只由 `type` 决定日期换算;农历闰月不得重复命中普通节日,同一天多个节日撞日时分别匹配显示与烟花,不能因显示优先级漏播。受限节日沿用每天最多 3 轮、相邻实际发射至少 2 小时;春节初一用配置表达不限次数和冷却。冷却小时数须为整数且仅接受 1～23,缺失、非整数或越界统一按 1 小时处理。节日开屏的**网络海报**按 `id` 关联单独素材表 `app/src/main/assets/splash/holiday_media.json`(只有 `id/name/图片直链`,不含任何日期规则);素材缺失、非法或未缓存时保持现有开屏动画,节日日期规则仍只在节日 JSON 维护,不得在代码里复制第二份。
- 节日文件固定在 `app/src/main/assets/calendar/holidays.json`:最上面的根级 `desc` 对象说明各字段意义,每条节日另保留字符串 `desc` 简介。各条都有 `id/name/desc/type/month/day/endDay/dateRule/term/includeLeapMonth/display/displayPriority/fireworks/splash`,公历/农历同构。`fixed` 按日期或日期段、`last_day` 按月末、`solar_term` 按节气计算(二十四节气均在 JSON 中显式列出);农历正月初二至初十只参与烟花,不显示节日名。同一天跨历法的多个可显示名称须全部显示,用 `·` 分隔,按 `displayPriority` 从高到低排列;**同一历法的可显示条目若重复配置同日/重叠固定区间、重复月末或同名节气,构建直接报错**,跨历法真实撞日允许。烟花独立取 JSON 顺序第一条启用的非节气规则,每次启动仍只发一轮。`fireworks.maxLaunchesPerDay=0` 才是不限制,其他负数/非整数视为无效配置;`splash` 保留 `none/lottie/image/video` 类型的 assets 素材元数据,网络海报走 `splash/holiday_media.json`,两处都未配置的节日继续现有开屏效果。
- **节日图片开屏(2026-11-22 接入,强制)**:冷启动先立即播默认开屏动画,节日目录与海报缓存都只读本地,**不得为图片发起任何阻塞开屏的等待**。首页从缓存秒开时开屏往往不到 1 秒、来不及等目录,因此预取成功当天会把「今日海报的本地路径 + 锚点」记进 `holiday_splash_media` 偏好,下次冷启动第一帧直接命中(快速路径),不得为了"等目录"把开屏时长拉长。海报**铺满整屏**(cover 语义),按素材表里每张图自己的 `anchorX`(0 标题在左 / 1 标题在右,默认 0.5)与 `anchorY`(默认 0,贴顶)决定裁哪条边:竖屏只裁左右、横屏只裁上下,而海报标题固定在顶部某一侧且每张不同,**禁止为了"完整显示"改用 fitCenter 留边**,也不得在界面上另叠节日名称(名称由海报自身承载)。**暗色主题只压一层很淡的黑(`#1A000000`),浅色主题不压**,不要再用整屏重遮罩或重影底图。海报由后台预取(未来 30 天窗口,单个进程一次)写入 `filesDir/splash_media`,文件名 = `id + 素材版本 + 链接哈希`,下载落盘前按文件头校验 jpg/png/webp;**换图床链接会自动重下**(哈希变),若图床是同一链接覆盖内容则把素材表的 `version` 加 1 强制刷新;旧文件在下次预取结束时清理。该目录必须出现在「缓存管理」页(可清理,清理后由下次预取补回当天需要的图),不允许做成用户看不见也清不掉的隐形缓存。下载失败、解码失败、文件损坏或加载超时一律回落默认 Lottie。当天未缓存时首次启动显示默认动画,缓存完成后下次启动生效(下次启动必然命中快速路径)。`calendar/holidays.json` 的 `splash.enabled` 仍全为 false(网络海报只认素材表),视频渲染器仍未接入,不能只改 JSON 开关就宣称视频开屏可用。
- 列表更新用 DiffUtil 时保证差量正确(LocalVideoAdapter/下载列表等禁止 O(n²)/整表 notify);页面/Adapter 不得把视图/Activity 持有到生命周期外(视图泄漏)。

**Android 暴露面**
- Manifest 权限最小化:只声明实际使用权限;组件(Activity/Service/Receiver/Provider)按需 `exported`,不对外暴露者一律 `android:exported="false"`,敏感暴露组件配权限保护。

**依赖、构建与资源**
- 依赖升级与版本对齐走显式批次(Room/Media3 等跨模块依赖版本一致),禁止引入冗余/重复依赖;同步清理死源码与无效 import。
- Gradle 开启/维护缓存与并行构建,避免本地与 CI 行为漂移。
- 图片加载统一单一图片库,不复用多套;网络状态/电量等系统状态统一经 SystemStateMonitor 单点订阅。
- **全局复用同一个图片占位符**:全 App 图片(海报/封面/缩略图等)占位与加载失败统一用
  `placeholder_poster`(灰底+居中图标,主题感知)。**占位图标当前用 `ic_placeholder_cat`**
  (由 `D:\Code\Video\icon\drawing (1).svg` 导出;位图按 96dp 各密度置于 drawable-<dpi>,灰底+透明黑猫撕纸);
  原矢量 `ic_image_placeholder.xml`(`D:\Code\Video\icon\图片加载失败.svg` 转)保留为回退,不再被引用。
  禁止各页面/适配器自行引入第二套占位图
  (如 iv_load_fail / img_loading_placeholder / ic_img_placeholder / ic_poster_placeholder 等),发现即收敛到统一占位。
  **占位只有一套实现**:`util/PosterPlaceholderDrawable`(加载态 `loading` / 失败态 `failed`,色值圆角图标与
  XML `placeholder_poster` 同源)+ 统一加载入口 `util/PicassoLoad`(URL 走 `into`、本地文件走 `intoFile`);
  XML `placeholder_poster` 只作**布局里的静态形态**(首帧),运行时占位一律经 `PicassoLoad` 铺。
  **占位必须放 ImageView 的背景层,禁止塞进 src / `.placeholder()`**:占位是"灰底+居中图标",
  塞 src 会被 scaleType(centerCrop)当普通图片等比放大再裁剪,小卡片上会**超出显示范围**
  (下载页 56×74dp 封面曾经的故障)。**图标尺寸必须随宿主自适应**:位图各密度都是 96dp 且几乎撑满画布,
  宿主小于 96dp 时按比例缩(只缩不放),否则一样会溢出。
  **失败态文案位置有硬约束**:海报卡底部有一条渐变黑底信息条(`view_search_poster_card.xml` 的
  `llNoteBar`、`item_grid.xml` 的底部覆盖条),它绘制在 ImageView 背景之上,故"图片加载失败"文字与图标
  必须排在**该条上方**的可用区内。实现见 `util/PosterPlaceholderDrawable#failed`:**整组在卡片里垂直居中**,
  覆盖条高度由宿主视图自动量(排在图片之后、可见、贴住图片底边、只占下半部分、非 TextView/ImageView 的兄弟),
  居中放不下就等比缩小图标(下限 40dp)、再放不下才整体上移、最后只留文字;宿主没有覆盖条时纯居中,
  **不要再固定预留一段高度**(固定预留会让整组贴到卡片顶部,观感上"整体往上飘")。
  新增海报卡布局时按上述形态摆覆盖条即可被自动识别,无需改绘制代码。
  不要再把失败文字贴底绘制,否则通栏/宫格等带信息条的形态会被整条盖住。
- 多语言资源按需裁剪(`resConfigs`),禁止无界塞入语言包。
- **主题文字色只配主色与高亮色**:`brand` 管正文、标题与普通选中文字;
  `text_accent` 保留为同值派生资源,不再是主题文件/编辑器的独立配置项。
  `text_highlight` 单独控制链接、搜索来源与“我的”页节日文字;
  旧主题文件里的 `text_accent` 值读取与导入时静默忽略,旧版对调过的高亮值仍需正确迁移;
  自动升级键名本身不提示,确实丢失其他配置时仍需提示。
- **内置亮/暗主题也必须由运行时调色板供色,禁止让 `-night` 决定界面颜色**(强制;2026-10-02 定):
  编译期颜色资源带 `-night` 限定符,系统/OEM 可以把进程 `uiMode` 翻成夜间(魅族 Flyme 会强翻)。
  取色/取底通道的门槛必须是"运行时调色板装配好没有"(`ThemeRuntime.runtimePalette()`),
  **不能是"是不是自定义主题"**(`ThemeRuntime.active()` / `palette()` 只留给兼容扫描与诊断):
  - `ThemeResources`(代码取色/状态色/图标着色)、`ThemeContextWrapper`(换肤 Context/Resources 包装,
    Activity 侧与 **Application 侧都要包**:气泡/Toast/通知/应用上下文 inflate 的弹窗走应用上下文)、
    `ThemeDrawables`(旧资源兼容重建、状态色 selector、图标 tint)三处都不得再用 `active()` 当门槛;
  - `ThemeResources(base, normalizeNight)`:Activity/弹窗一侧 `true`(把包装内 `uiMode` 归一到我们自己的
    明暗类型,连 native 解析的 `@color`/`?attr` 都不被强翻),**Application 一侧必须 `false`** ——
    "跟随系统"是读应用级 `Configuration.uiMode` 判系统明暗的(`ThemeStore.systemNight()` /
    `BaseActivity.systemNightNow()`),归一了它会自锁,再也翻不动;
  - 内置主题也走重建后,**圆角一律以编译期那份 drawable 为准**(`ThemeDrawables#keepCompiledCorners`),
    这条从"自定义主题的修补"升级为内置主题的保命线,别删;
  - 排障:启动/系统明暗变化/主题生效各留一行 `明暗(...)` 日志(系统配置 + 系统偏好 + 生效主题 +
    运行时供色 + 跟随系统),被强翻的机型先看这一行。
  - 反例(2026-10-02 用户口径):内置浅色主题 + Flyme 深色模式 → **"只有弹窗/浮层/气泡/通知这类新窗口变深,
    页面主体还是浅色"**,就是这条通道只在自定义主题下被接管造成的。
- **播放器画面上的样式不随主题**(强制;2026-10-01 定):播放器底恒为黑,压在**视频画面**上的元素
  (控制条/OSD、暂停与滑动进度浮层、字幕与 seek 进度图标、播放器菜单浮层)一律用**固定配色**
  (白 / 半透明黑 / 固定字面量),**禁止**把 `text_foreground`/`text_sub`/`btn_select_*`/`bg_float` 等主题色接进去 ——
  浅色主题下主题色压黑画面必然看不清。涉及 `player_vod_control_view.xml`、`dkplayer_layout_live_side.xml`、
  `dkplayer_layout_live_normal.xml`、`player_live_control_view.xml`、`dkplayer_layout_menu_view.xml` 等。
  - **画面浮层背景统一为黑色**(2026-12 用户口径;2026-12-07 调淡):双击快进快退、拖动进度、暂停/播放、音量亮度手势、
    直播暂停与滑动提示,所有压在画面上的浮层底统一取 `player_overlay_bg`(`#80000000`,50% 黑 —— 原 70% 被用户判"太黑",
    只保留能压住亮画面的程度),
    内容(图标/文字/进度条)取纯白;双击浮层的扩散涟漪也用白色(`DoubleTapSeekFeedbackView.pulsePaint`),
    黑底上禁用黑色涟漪。手势音量/亮度提示为**单行胶囊**(图标 + 细进度条 + 百分比,
    实现见 `player/controller/GestureSlideHudView`),不要再拆成"文字一行、进度条另起一行"。
  反之,**带主题面板底的浮层与页面元素照旧走主题**:直播页 EPG 信息条(`bg_large_round_float`)与频道/分组卡片、
  直播设置与线路抽屉(`bg_float`)、播放设置面板里的小组件按钮(`selector_widget_btn`/`WidgetBtn`)等。
  判断口径一句话:**它画在黑画面/视频上 → 固定配色;它有自己的(主题)面板底 → 跟主题。**
  新增播放器控件时按此写死配色,不要"顺手接主题";也不要把这条当成"整页不跟主题"的理由 —— 页面卡片照旧走主题。
- **空心组件的边框线 = 它自己的文字颜色**(强制;2026-10-02 更新):凡"无填充、只有描边"的组件
  —— 空心按钮 `BtnSecondary`、小组件键 `WidgetBtn`/`PageBgChip`(搜索页历史/热词/联想、日志分类、背景预设、
  播放器设置键)、危险入口红字键 `BtnDangerGhost`、`bg_r_*_stroke_primary` 描边小件 ——
  描边色必须与该组件**自己的文字色同源**:普通键 = 文字主色(`btn_plain_text` / `text_foreground`),
  危险入口 = 危险红 `#E5484D`,禁用态 = `text_disable`。
  **禁止**再让它们各自去挂"空心按钮边框线颜色"`btn_cancel_bg`:描边和文字各配一个键,自定义主题下必然出现
  "文字跟了主题、边框没跟"(用户口径"小组件的边框线还是写死的")。`btn_cancel_bg` 此后只服务
  **没有自带文字**的纯描边容器与输入框(`bg_theme_field`/`bg_theme_input_underline` 未聚焦态/
  `bg_r_*_stroke_primary` 之外的描边容器)。
  主按钮与实心选中态的填充、描边同取独立配置且不透明的 `btn_confirm_bg`(派生为 `btn_select_bg` / `btn_select_stroke`),
  底上的文字取 `btn_confirm_text`(派生为 `btn_select_text`);文字主色 `brand` 仍控制正文与空心按钮的文字/描边。
  兼容迁移仅针对 schema ≤ 3 的旧主题:缺 `btn_confirm_bg` 或该值带透明度时静默沿用该主题的 `brand`,
  旧不透明值保留;用户保存时按 schema 4 落盘。当前读取只迁移内存,存量文件不会自动改写;
  后续移除旧格式分支前,必须先在后台原子升级尚未保存的旧主题文件并验证重读结果,迁移失败的文件继续兼容;
  分享/备份中的旧主题包也仍会经过导入解析,须继续迁移或明确提示该旧格式不再支持,不能只凭本机文件已升级就删分支。
  schema 4 缺键按同类型内置主题补齐,
  显式透明值视为无效并按同类型内置主题补齐;
  真正的空心操作统一用 `BtnSecondary`,描边与文字同色。日志筛选、背景预设与直播选中条共用实心选中规则;输入框底线的聚焦态仍换 `text_foreground`
  做反馈(未聚焦用 `btn_cancel_bg`,故意与文字区分)。
- **空心按钮按下仍为空心**(强制;2026-10-01 定):`BtnSecondary`、`BtnDangerGhost` 与未选中的 `WidgetBtn` 在
  `state_pressed` 下保持透明填充,描边与文字继续同色;点击反馈不能把空心键临时刷成实心。
  `BtnPrimary` 按下/短时禁用时保留原来的填充与文字对比,不得切到浅色半透明底导致白字难辨;
  只有真正的选中件才允许持续显示实心选中态。
- **点击型组件不得带"选中外观"**(强制;2026-10-01 定):`FlowTagLayout` 的 `app:max_select` 只给
  **真·可选件**(确实要在多个选项里选一个的标签);只做"点一下就触发动作"的 chip
  (搜索页历史/热词/相关搜索)一律**不写** `max_select` —— 写了以后点击会 `setSelected(true)`,
  而 chip 的底 `selector_widget_btn` 恰好带"选中 = 实心填充"状态,点过的词就变成一块选中色
  (用户口径"点击之后会给选中色背景……它只是点击组件,而不是当可选组件")。
  同理:新增点击型 chip 时用无状态底(只有描边/无底),别挂带 `state_selected` 的选择器。

- **纯文字按钮点击时不显示背景**(强制;2026-10-05 用户口径):`TextButton`、`BtnGhost`、`SubtitleTextButton`、
  多选操作栏与独立文字动作入口的默认/按下背景均保持透明;不得添加圆形无边界波纹或按下填色。
  保留可点击、可聚焦及原有触摸尺寸;文字色继续按各页面的主题/固定配色规则处理。
- **崩溃页必须跟随当前生效主题**(2026-10-16 用户口径;强制):崩溃兜底页(第三方 CustomActivityOnCrash,
  `DefaultErrorActivity`)跑在独立进程 `:error_activity`,而 `App.onCreate` 对它是**刻意最小化启动**的
  (不装 ThemeRuntime/Room/爬虫)——所以它的配色不能靠该进程自己解析主题,也**禁止**为配色把业务初始化
  搬进错误页进程。口径:由**主进程**在主题生效时(启动装配、系统翻明暗、切主题后重启)把当前生效调色板的
  语义色投影到独立 SharedPreferences(`mbox_crash_page_theme`:背景 `bg_body`、文案 `text_main`、
  主按钮 `btn_confirm_bg`/`btn_confirm_text`、次要按钮文字 `text_accent`);
  契约与着色在 `thirdparty/.../cat/ereza/customactivityoncrash/CrashPageTheme`,写方为 app 的
  `theme/CrashPageThemeSync`(幂等,值没变不落盘),调用点是 `App.initParams` 与
  `BaseActivity.attachBaseContext` 的主题刷新处。没有投影值时保持静态 `AppTheme` 外观,不得报错或崩溃
  (着色全程吞异常:这页是崩溃后的最后一道界面)。崩溃页的 Activity 在 app 的 manifest 里显式声明
  `theme="@style/AppTheme"`(不依赖继承)。该 SP 是派生数据,不写入应用配置键体系、不参与备份/还原,
  也不得借此把日志或其他重初始化接进错误页进程。

## 八、推荐推进顺序(供排期参考)

1. **播放器与大页收口**:在具备真机回归条件时,逐步拆 PlayFragment/DetailActivity;播放器控制、字幕和换源流程经 PlayerSession/Coordinator 协作,再评估 playback shell。
2. **按需模块化**:现有依赖边界稳定后才考虑 feature-*;不要为搬目录先拆模块。
3. **渐进现代化**:按收益推进 Java→Kotlin(新增源码一律 .kt,见 §六.9)、LiveData→StateFlow 与 Hilt(按需)。维持 Media3 版本一致、DataStore 配置门面、EventBus 禁令及现有构建门禁。

## 九、开发与提交纪律

- 全量门禁:改动后必须跑 `:app:assembleDebug :app:assembleRelease :app:testDebugUnitTest checkModuleDependencies` 全绿再提交。
- 提交信息遵循 `doc/guides/Git提交规范.md`(type[scope]: 描述 ≤50 字;一次提交一件事;提交前 git status 确认无多余文件)。
- 文件级提交:按范围 `git add`,不混入无关改动;本规则文件(AGENTS.md)与各 doc/ 状态文档随对应批次同步更新并提交。
- 改进.txt(已纳入版本库跟踪)与 AGENTS.md 保持一致,改动同步更新;release-notes-v3.0.1.md 不入库,其要求以上方章节为准。

### 文档存放纪律(强制)

- **分类存放,不再平铺**:`doc/` 根只保留索引 `doc/README.md`,文档一律进 `architecture/`(架构与设计)、`status/`(现状基线与审计)、`features/`(单功能机制与排查)、`release/`(更新说明与对外文稿)、`guides/`(规范与回归清单)之一。新增分类先在 `doc/README.md` 登记。
- **不按时间/版本建目录**:单版本说明不新建文件,统一写进 `doc/release/release-notes.md` 的 `## v<版本号>` 一节。
- **路径引用写仓库根相对路径**(如 `doc/status/项目状态速查.md`)。移动/改名文档必须同步 `README.md` 文档导航、`AGENTS.md`、`改进.txt`、`scripts/`(release-notes 解析)与 `.github/workflows/build-apk.yml`,否则发版脚本与 CI 会断。
- **历史快照标注不删档**:已落地或作废的设计/审计文档,在开头标注「历史快照 + 截止日期 + 当前口径以 `doc/status/项目状态速查.md` 为准」,只做标注与路径修正,不重写结论。

### 代码托管与镜像同步(强制)

0. **分支与发包流程(强制;dev 出预发布包,main 出正式包,合到 main 才发版)**:日常开发**只提交并推送到 `dev`**,
   不在 dev 上打 tag;等确认 `dev` 的改动没问题后,再**用合并提交(merge)合到 `main`**,
   最后**在 `main` 的最新提交上打 `vX.Y.Z` tag**,由 CI 用该 tag 发版。流程固定为:
   `dev 提交/推送 → 验证无问题 → merge 合到 main → 在 main 上打 tag → CI 用 tag 发版`。
   - **分支即通道(2026-12 起,CI 强制)**:`.github/workflows/build-apk.yml` 按触发分支决定产物 ——
     `dev` 分支 push/手动触发 → **debug 包 = 预发布版本**(debug 变体、包名 `.debug` 后缀、版本名 `X.Y.Z-dev`,
     产物名 `MBox_v<版本>-dev_debug.apk`,artifact 名 `MBox-dev-apk`);除上传 Actions Artifact 外,还会把该包
     挂到 **tag `dev` 的预发布 Release**(prerelease、滚动更新、只保留最新一份 APK 附件),作为调试版 App
     检查更新的唯一来源。`main`/`master` push → **release 包 = 正式版本**(正式签名,artifact 名 `MBox-release-apk`,
     不建 Release);`v*` tag → **正式发布**(release 包 + GitHub Release + Gitee 镜像附件)。
     两条通道都注入正式签名密钥:debug 包虽为调试变体,但与正式包不同包名(`.debug` 后缀),同源签名让
     CI dev 包、本机 AS debug 包、后续 dev 包之间可直接覆盖升级;密钥缺失时退回 debug keystore(dev 通道缓存)。
   - **调试版与正式版的更新通道分开(2026-12)**:`GithubReleaseUpdater` 按已装包名判定 —— 正式版读 release
     列表(跳过 draft/prerelease、只取正式资产);调试版(`.debug`)只读 tag `dev` 的预发布并只取 debug 包,
     版本号从附件名解析。`UpdateArchivePolicy` 要求待装 APK 与已装包名完全一致,禁止调试版被正式包顶替
     (那会装成另一个应用而非升级)。
   - **为什么发版必须走 main**:只有 `v*` tag 才建 GitHub Release 与 Gitee 附件;
     直接在 dev 的提交上打 tag 等于绕过 main,会让 `main` 长期落后于 `dev`,失去"已确认待发布"这层把关。
   - **日常不发版时**:只 `git push origin dev`(GitHub 权威,Gitee 经 Pull 镜像自动跟上),
     **不升版本、不打 tag、不动 main**;dev 的预发布包由 CI 自动产出,不需要人工作版本。
   - **决定发版时**:先确认 dev 已是最新且验证通过,再 `git checkout main && git merge dev`(生成合并提交),
     然后按 `app/app_config.properties` 的 versionName 打 tag(如 `v3.6.9`),推 main + tag 触发 CI。
   - **合并方式固定为 merge(合并提交)**,不用 rebase/squash/fast-forward,保留"这次合入 dev"的可追溯节点。
   - 例外:用户明确说"这次只提 dev、不合 main"或"直接发 dev 的包"时,以用户当次指令为准,但默认走上面流程。
   - PR 校验走 `.github/workflows/verify.yml`(单测 + 模块门禁 + assembleDebug),只对 PR 生效;
     push 构建不再重复跑该工作流,避免同一分支两次出包。

1. **GitHub 是唯一权威,Gitee 只是镜像**:`origin` = `https://github.com/CNShanJu/MBox.git`(权威:CI、Release 都在这边);
   `gitee` = `https://gitee.com/CnAyo/MBox.git`(国内镜像:**代码** + 发行版附件)。
   另一远端 `legacy` 指向更名前的旧仓库 `CNShanJu/TVBoxOS-Mobile`,只作历史留档,**不要往它推新提交**。
2. **代码同步走 Gitee 的 Pull 镜像(2026-10-02 已配置并实测)**:Gitee 仓库「管理 → 仓库镜像管理」已添加
   **Pull 方向**镜像(源 = `CNShanJu/MBox`),由 **Gitee 自己从 GitHub 拉**分支/标签/提交 ——
   Gitee 对"拉 GitHub"有专门优化。**所以日常只需 `git push origin`(GitHub),Gitee 会自己跟上**,
   不必再手工推第二个远端。
   依据:[Gitee 帮助中心 · 仓库镜像管理](https://help.gitee.com/repository/settings/sync-between-gitee-github)。
   该文档写明镜像**只同步 分支/标签/提交,不含 Releases 与附件** —— 附件另走第 5 条。
   最短同步间隔 5 分钟;连续 5 次失败会被强制停止;镜像操作会**覆盖**目标仓库的分支/标签,勿两端同时提交。
   **该配置只能手工在网页做,没有开放 API**(2026-10-02 实测:同令牌下 `POST /releases` 返回 400 说明接口可用,
   而 `GET/POST /repos/{o}/{r}/remote_mirrors` 恒为 404/405);`scripts/setup-gitee-mirror.ps1` 只做身份确认
   并打印配置步骤,不能代配。
   脚本降为**兜底**(镜像未配/临时失效/需要立刻同步时用):

   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/sync-release.ps1 -DryRun   # 先看会推什么
   powershell -NoProfile -ExecutionPolicy Bypass -File scripts/sync-release.ps1            # 推 main + 当前版本 tag
   ```

   脚本职责与边界:推分支与 tag 到两端;**不代为升版本**(版本提升在调用前完成,脚本只在推 tag 时校验
   「要推的 tag == `app/app_config.properties` 的 versionName」);**GitHub 失败即整体失败,Gitee 失败只告警**
   (镜像掉队不该阻断发版),掉队后补推用 `-GiteeOnly`。
   脚本默认**只推当前版本 tag**:Gitee 缺的历史 tag 推上去补不出旧发行版,反而会让 CI 对每个 `v*` tag 各跑一次构建;
   确需全量对齐历史才加 `-AllTags`。
   `scripts/sync-release.ps1` **必须存为 UTF-8 with BOM**(PS 5.1 按系统代码页读无 BOM 的 .ps1,中文会全乱并报语法错);
   `scripts/verify-gitee-mirror.ps1` 同理。
3. **Gitee 发行版附件的创建顺序**:`.github/workflows/build-apk.yml` 的 `Sync release APK to Gitee mirror` 步要先按 tag
   在镜像仓库找到发行版,镜像没有该 tag 时它只告警跳过。**代码与 tag 先进 Gitee,这一步才有意义**。
   **改了 workflow 后重跑旧 tag 是无效的**(2026-10-02 实测):`Re-run all jobs` 用的是**该次运行所属提交里**的
   工作流文件,不是 `main` 上的最新版 —— 日志里会看到它仍在回显旧脚本(如旧的 `::notice`、旧变量名)。
   要验证工作流改动,只能**发新 tag**(新提交 → 新工作流)。
4. **镜像掉队要能发现**:任一端的 `main` 或 `v*` tag 明显落后时用 `-GiteeOnly` 补推。
5. **APK 附件:CI 那条路上传不可靠,以"本机补传"为准(2026-10-02 实测定论)**
   令牌 Secret 名固定 **`GITEE_MBOX_TOKEN`**(工作流里映射成环境变量 `GITEE_TOKEN` 供 shell 使用;
   **不要再引入第二个名字或回退分支**);可选 `GITEE_OWNER`/`GITEE_REPO` 覆盖默认坐标 `CnAyo/MBox`。
   - 取值:登录 https://gitee.com → 头像「设置」→「私人令牌」→ 新建,勾选 **projects**(仓库读写)权限;
     私人令牌**会过期**,到期后镜像会再次静默停摆,记下到期日;
   - 写入:https://github.com/CNShanJu/MBox/settings/secrets/actions → New repository secret,名 `GITEE_MBOX_TOKEN`;
   - **实测结论(不要再花力气修 CI 上传)**:GitHub 的 Azure runner 直连 Gitee **建发行版能成,传 40MB 附件必失败**,
     表现为 `curl: (35) Connection reset by peer` 或 `curl: (52) Empty reply from server`(服务端连响应都不给)。
     已试过 `Expect:` 头、`Connection: close`、`--connect-timeout`、失败重试两次,全部无效 —— 是链路层,不是脚本。
     因此该步只做**尽力而为**:**任何失败都只告警,绝不 `exit` 非零**(`curl` 的错误码冒泡会把整条发版流程拖成
     failure,2026-10-02 踩过),步骤末尾显式 `exit 0`。
   - **正式流程:发版后在本机补传**(国内链路秒级稳定),用 `scripts/sync-gitee-release.ps1`:
     `-VerifyOnly` 只验令牌与作用域(不写任何东西),或 `-Tag vX.Y.Z -ApkPath <apk>` 建发行版 + 传附件,
     脚本末尾自动调验收脚本复核。**令牌不要写在命令行参数里**(会进 PowerShell 历史),用 `-TokenFile` 或交互式输入,用完删掉。
   - **日常免手工:挂守护脚本**(2026-10-04 起,已实测):`scripts/watch-gitee-releases.ps1` 轮询最近几个 tag,发现 Gitee 缺 `.apk` 附件就自动从 GitHub 下载正式包 → 补传 → 复核(幂等,可重复执行)。推荐挂成 30 分钟一次的计划任务(仅当前用户登录时运行,令牌用 `-TokenFile` 指定):`schtasks /create /tn "MBox-Gitee-Release-Watch" /sc minute /mo 30 /tr "powershell -NoProfile -ExecutionPolicy Bypass -File <仓库>\scripts\watch-gitee-releases.ps1 -TokenFile <令牌文件> -Count 3" /f`。`-DryRun` 只报告"要做什么"(不下载、不写 Gitee);日志默认 `%TEMP%\MBox-gitee-watch.log`;退出码 0=全部齐备 / 1=有版本待补。**它只省掉手工补传,不等于免验收** —— 发版后仍要跑下面的验收脚本。
   - **Gitee 接口的两个编码坑(2026-10-04 亲历,别再误判)**:①发行版正文本身是好的,但 Gitee 的 JSON 响应**不带 charset**,Windows PowerShell 里用 `Invoke-RestMethod`/`Get-Content` 读会按本机代码页或 Latin-1 解码,显示出"乱码" **是解码假象** —— 抽查正文请显式按 UTF-8 读(`[System.IO.File]::ReadAllText($f, [System.Text.UTF8Encoding]::new($false))`)再比对;②修改发行版(`PATCH /releases/{id}`)**只认表单参数**,发 JSON body 会回 `tag_name is missing / body is invalid`,要传 `body` 时用 `--data-urlencode "body@<md文件>"`。
   - **每次发版后的验收动作(强制,一条命令)**:不要只看 GitHub Actions 是绿的 —— 缺令牌/上传失败时那步照样 success。

     ```powershell
     powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gitee-mirror.ps1
     ```

     它逐条验「发行版在不在 → 有没有 .apk 附件 → 体积对不对(取 Content-Length)→ 与 GitHub 正式包是否同体积 →
     匿名能不能下(顺带实测 Gitee 是否忽略 Range)」,任一不过即非零退出。批量排查用 `-Last 5`;
     不想发下载请求就加 `-NoDownload`(体积与对账会标"未测")。脚本只读,不写仓库、不改远端。
     **两个 Gitee 接口坑(脚本里已规避,别再踩)**:`/releases/tags/<tag>` 返回空壳对象(HTTP 200 但字段全空),
     必须用 `/releases` 列表再按 `tag_name` 过滤;附件对象没有 `size` 字段,体积只能从 HTTP `Content-Length` 拿;
     另外 `Invoke-RestMethod` 取该列表时**不能**再套一层 `@(...)`(会变成"只含该数组的数组",字段全变数组、拿错版本)。
   - **如何判断某版本是 CI 传的还是手工传的**:Gitee 给每个发行版自动生成 `vX.Y.Z.zip`/`vX.Y.Z.tar.gz` 源码包。
     只带这两个 = 附件没传成功(或没传);另有 `MBox_vX.Y.Z_release_<日期>.apk` 才算真同步到位。
   - **Gitee 附件文件名必须与 GitHub 资产名完全一致(强制,2026-10-26 血泪教训)**:App 更新链路拼 Gitee 镜像直链时,
     **直接用 GitHub 资产名**(`mirrorDownloadUrl(tag, apkName)` 里的 `apkName` 来自 GitHub release 的 `browser_download_url`),
     不做文件名归一化。若 Gitee 附件名与 GitHub 资产名**差一个字**(例如 GitHub 是 `MBox_v3.6.9_release_20261025.apk`
     带日期后缀、Gitee 上传的是 `MBox_v3.6.9_release.apk` 无日期),拼出的镜像直链就是 **404**,下载器会**静默 fallback**
     到候选列表第二条 `gh-proxy.com` 代理 —— 用户看到"更新直接走 proxy 而不是 gitee",实为 Gitee 那条静默失败。
     故:①补传/守护脚本(`sync-gitee-release.ps1` / `watch-gitee-releases.ps1`)上传附件时,**附件名一律取 GitHub 同 tag
     的真实资产名**(已实现:上传前先查 GitHub API 拿 `browser_download_url` 的文件名,拿不到才退回本地文件名),
     **绝不透传本地 APK 文件名**(本地构建产物名带当天日期,常与 GitHub 资产名不一致);②验收脚本 `verify-gitee-mirror.ps1`
     的"与 GitHub 正式包是否同体积"只能发现"体积/内容"差异,**发现不了文件名不一致**,故文件名对齐必须靠上传脚本自身保证;
     ③排查"更新没走 Gitee"时,先 `curl -I` Gitee 那条镜像直链看是否 404,再比对两端 `browser_download_url` 的文件名。

### 构建内存纪律(强制)

1. **Gradle 堆固定,不因单次构建临时改动**:`gradle.properties` 的 `org.gradle.jvmargs` 固定为
   `-Xmx2g -XX:MaxMetaspaceSize=512m -Djdk.tls.client.protocols=TLSv1.2`。禁止为了单次打包临时调大/调小 `-Xmx`
   构建后还原——不同 `-Xmx` 会让 Gradle 各起一个常驻 Daemon(4g/2g/1g daemon 并存)互抢内存,
   这正是"每次打包都内存不足/`mmap failed`/`hs_err_pid*.log`"的根因。
2. **打包内存不足时的标准处理**:先 `gradlew --stop` 停 Daemon,仍不足再结束残留 jdk17 java 进程
   (`Get-Process java` 排查含 `GradleDaemon`/`KotlinCompileDaemon` 的进程),然后以固定配置重新构建。
   不要靠改堆绕行。
3. 若确需为 CI/极端机器调堆,走显式批次讨论,完成后回写固定值,不得留下多个历史堆配置常驻进程。

### 验证纪律(强制)

1. **未经用户明确要求,禁止用机器在真机上验证结果**(adb/自动化脚本一律算):不装包、不启动/点击/滑动界面、
   不抓 logcat、不读设备文件、不改设备数据;UI 树抓取、截图识读等同样属于机器调试。
   真机结果一律**由用户人工验证**。
2. 允许(且应当)做的机器验证只限**本机开发侧**:JVM 单测、纯逻辑/解析校验、`scripts/` 下的离线校验脚本、
   编译与门禁全绿。这些不属于"真机验证"。
3. 交付说明必须把「已机器验证(单测/构建/离线脚本)」与「待人工验证(真机行为)」分开写,
   不得把未经人工验证的真机行为说成"已修复/已可用"。
4. 确需真机验证时(例如"只有真机才能暴露的问题"),先向用户提出请求并等其同意;用户在对话中明确
   "可以验证/去验证"即视为当次同意,不得默认继承到下一位需求。

### 发布与版本纪律(强制)

1. **Release 文案一律归纳,禁止照搬 commit**(强制):发布 Release/发版说明(以及任何给用户看的版本更新说明)时,
   **禁止直接把 git commit 列表原文照搬贴出**,必须**基于 commit 记录自行总结**为**用户可读的更新说明**。做法:
   - 先取本次发版的 commit 区间(上一发布 tag.. 当前 tag,如 `git log <prev>..<curr> --no-merges`),
     逐个读懂每条 commit 的**意图与影响**,不能只扫标题;
   - 按**用户视角**归并分类(通常「新增功能 / 修复 / 改进 / 其他」),每类下用口语化、面向用户的要点概括
     「改了什么 + 对用户有何影响」,而非罗列 commit 标题;
   - 剔除对用户无意义的内部细节(依赖重构、代码结构调整、占位符实现、安全审计等),避免照抄;
   - 按「大.中.小」版本号写出与版本定位相符的总结,**重要变更置顶**,开头标注版本号;措辞克制准确,不夸大新增/修复;
   - 同一条 commit 跨多类时归入最相关的一类,避免重复。
   - **给开发者看的内容用注释围栏标出**(强制):App「检查更新」弹窗只展示用户可读内容,约定 Release 正文里
     内部信息(commit 号、依赖重构、构建/脚本细节)包在 `<!-- dev --> … <!-- /dev -->` 之间
     (`dev-only`/`internal`/`内部`/`开发者` 同义,大小写不敏感),客户端会自动剔除(实现见
     `update/github/ReleaseNotes`);GitHub 网页本身不渲染 HTML 注释,网页正文依旧完整。
     只写了起始围栏视为"以下全是内部内容",一并隐藏。
     **围栏必须独占一行**(允许行首空白):只在正文里"提到"围栏写法(如说明这个约定本身)不会被当成围栏,
     否则会把它之后所有用户可见内容一起吞掉;同一行内成对写出(`<!-- dev -->x<!-- /dev -->`)仍整段剔除。
   - **不必为跨版本升级补历史**:App 取 releases 列表,把"比当前新、且不高于可下载最新版"的各版本说明
     按新→旧拼成一个弹窗(最多 5 个版本),每条 Release 只写自己的改动即可;
     正文顶部的版本标题(`## v3.5.5`)与「相比 vX 的更新:」引言会被去重,不重复出现。
   - **更新说明汇总到一个文件**(2026-11-20):用户可读说明统一写在 `doc/release/release-notes.md`,
     每个版本一节,标题固定为 `## v<版本号>`(独占一行,新版本加在最前面,节与节之间不插 `---`)。
     **不再新建逐版本的 `doc/release/release-notes-v<版本号>.md`**;仓库里只保留 `doc/release/release-notes-v3.6.11.md`
     作为老流程的兼容兜底(仅当汇总文件缺该版本时才读,内容不再维护)。CI 与本地脚本统一经
     `node scripts/release-notes.js get <tag>` 取正文,不要再按文件名各写一套逻辑。
   - **版本标题与跨版本提示不得重复/误报**(2026-10-03):某一版顶部至多写一个本版标题(`## v<版本号>` 即该标题);
     CI 生成 Release 正文时只原样贴该版本那一节,**不得再自动补 `## <tag>`**。
     正文缺失或全在 `<!-- dev -->` 围栏内时,不得留下用户可见的孤立版本标题。
     App 汇总时先清理连续重复的本版标题与旧版对比引言,再判断该版是否有实际用户可读内容;
     只有标题/只有开发者内容的版本不占说明条目。只展示一个版本时不得称「跨 2 个版本」;
     如写「从 vX 到 vY」,起点必须是实际已安装版本,不能用最早一条展示说明的版本冒充。
     发布前检查**最终生成的** Release 正文与 App 清洗结果;已发布版本要修正展示时需编辑线上 Release 正文,
     修改仓库文档或重跑旧 tag 不会让旧工作流改用新逻辑。
   - **发版流水线不得自动搬运 commit**(强制):`.github/workflows/build-apk.yml` 打 tag 时的 Release 正文,
     只取 `doc/release/release-notes.md` 里该 tag 对应的一节(UTF-8,经 `scripts/release-notes.js` 解析);
     取不到时正文只留 `<!-- dev -->` 围栏里的提交记录并在 Actions 输出警告,
     **绝不把 commit 标题当作给用户的更新说明**。发版前用
     `node scripts/check-release-notes.js --tag <tag>` 自检(直接喂汇总文件会被拒绝)。
   - **更新阻断字段 `update-block`(强制,2026-10-26)**:当某版本存在问题、需要**阻止用户升级到它**时,
     在该版 Release 正文里写一行注释字段(HTML 注释形式,网页端自动隐藏,用户看不到):
     `<!-- update-block: 这里写阻断原因 -->`(有原因时,原因即用户点「立即更新」时看到的提示文案),
     或只写 `<!-- update-block -->`(无原因时用默认文案「当前版本存在风险，暂不可更新」)。
     客户端在用户点「立即更新」、真正发起下载**之前**检查该字段:命中即弹提示并中止下载,否则正常下载安装。
     检查走 `Updater.updateBlockReason(UpdateInfo)` 这一**固定接口方法**(返回 null=允许更新、非空=阻断原因),
     由各更新源在实现里解析自己的文档格式(见 `update/github/GithubReleaseUpdater.parseBlockReason`),
     上层只认这一个方法,后续切换更新源无需改动调用方。**正常版本不要写该字段**(不写=可更新)。
2. **只写用户关注的内容,开发者事项一律不进用户可见正文**(强制;已发生过"把 AGENTS 规则文件改动写进 Release"的
   事故——某版本用户更新说明首条是 `docs(AGENTS): 发布含中文必须显式UTF-8防乱码`,用户看不懂也不需要知道):
   - **属于用户的内容**(这些才写,每类挑重要的 1~5 条):
     1) **新增功能**:用户能用到的新能力(如"设置里新增「自动检查更新」开关");
     2) **功能变更**:原有行为怎么变了、入口挪到哪了(如"订阅支持长按编辑地址,不必删了重加");
     3) **移除/停用**:砍掉或下线的功能、不再支持的用法(如"移除毛玻璃效果,底栏改纯色遮罩");
     4) **问题修复**:用户会遇到的故障修好了(如"修复导入的订阅在升级后消失");
     5) **体验与性能**:更快、更省电、更少打扰、界面更顺手;
     6) **兼容性与注意事项**:系统要求变化、数据迁移、需要用户手动做一步的事(如"需重新授权存储权限")。
   - **不属于用户的内容**(绝不写进用户可见部分;确要留档就包进 `<!-- dev -->` 围栏):
     - 规则/流程/文档类改动:`AGENTS.md`、`改进.txt`、`doc/**`、README、`doc/guides/Git提交规范.md` 等纯文档提交;
     - 构建与发布体系:Gradle/AGP/依赖版本升级、依赖重构、CI/工作流、签名与打包脚本、版本号提升(`chore(版本)`);
     - 代码结构类:模块拆分与分层、接口抽取、命名与目录调整、死代码清理、EventBus→直调这类内部机制替换
       (除非用户能感知到差异,如"更省内存/启动更快",那按第 5 类写"效果"而不是写"机制");
     - 测试与门禁:单测、离线校验脚本、依赖门禁任务;
     - 纯内部实现细节(占位符实现方式、日志埋点、注释、性能埋点等);
     - **判断标准**:这条改动,普通用户看完能不能一句话说出"对我有什么用"。说不出 → 不写。
   - **阈值豁免无效**:哪怕某次发版里"内部改动"占了绝大多数(例如 6 条提交里 5 条是规则/依赖/构建),
     也只写那 1 条用户可感知的;Release 说明少而准,好过多而杂。
   - **措辞**:不要写 commit 前缀、文件名、类名、issue 号、构建/脚本细节;用"用户做了什么 → 会有什么变化"的句式;
     重要变更置顶;不夸大(不把"内部调整"包装成"重大升级")。
   - **一句话说清,砍掉解释尾巴**(强制,2026-10-26):每条只写「新增/改了什么」,不堆「导入即可用」「更省事」
     「便于区分」这类解释性后缀;用户没耐心读长句,能短则短。
   - **UI 细节类改动合并,不逐条列**(2026-10-26):弹窗按钮尺寸、间距、字号等零碎视觉调整,若影响不大,
     合并成一句「部分 UI 调整」即可,不必每条单列。
   - **新旧判断口径**(2026-10-26):上一版就有的功能,本版只是改开关/默认值/加配套页,**不写成「新增」**,
     归入「功能变更」或干脆不提;只有上一版代码里不存在、本版才出现的才算「新增」(可用
     `git grep <功能名> <上一版tag>` 核实)。
   - **范围口径**:只写「上一版 tag..本版 tag」区间内的改动;本版 tag 之后的提交(尚未发布)一律不写。
   - **发布前最后一道自检(强制,逐条过)**:把要发的正文从头到尾读一遍,回答"用户看得懂吗、这跟他有关吗",
     并确认正文里**不含**下列字样:`AGENTS`、`改进.txt`、`doc/`、`chore(`、`refactor(`、`docs(`、`ci(`、
     `test(`、`依赖`、`模块`、`重构`、`门禁`、`单测`、`Gradle`、`versionCode`、commit 短号。
     命中任意一个 → 挪进 `<!-- dev -->` 围栏或直接删掉。
3. **debug 包严禁进 git**:永远不要提交/推送 debug 构建产物(如 *_debug.apk、build 产物);
   除非用户**明确要求**,且即便如此也须先与用户**二次确认**后方可提交。
4. **push 前自动升版本(用户未另行说明时)**:
   - 每次 push 若用户没有指定版本,先按 **大版本号·中版本号·小版本号** 提升**小版本号**一次
     (改 `app/app_config.properties` 的 `versionName` 末段 +1,并同步 `versionCode` 单调递增),再提交代码。
   - 同时把 `debugVersionName` 设为**上一版实际发布的版本号**;不能由新版末段减 1 推算,因为发布版本可能跳号。
   - 用户让**打 tag** 时:一律基于**最新的 versionName** 打(如 `v3.4.5`)。
   - 用户让**发布 app(出正式包)**时:一律基于**最新 tag 对应的版本**构建。
   - 用户有主动说明(指定版本号/tag/发布方式)时,以用户说明为准。
5. **发布/脚本写入含中文(非 ASCII)内容必须显式 UTF-8,发布后抽查乱码**(强制;血泪教训:曾两次发版正文中文全部变成
   `?`,起因是脚本上传编码被破坏):
   - 向 GitHub Release 等网页/接口上传含中文的文本时,**禁止**依赖 Windows PowerShell 5.1
     `Invoke-WebRequest`/`Invoke-RestMethod` 字符串 body 的默认编码——其按 ASCII 发送,会把每个中文字符替换成 `?`;
   - 正确做法:显式带 charset 并以 UTF-8 字节发送(body 先 `[Text.Encoding]::UTF8.GetBytes(...)`,
     `ContentType 'application/json; charset=utf-8'`),或直接用 `curl.exe --data-binary @<utf8文件>`;
   - 含中文的脚本/数据文件(如 .ps1/.md)一律以 **UTF-8** 落盘,避免 GBK/ANSI 读取错乱;
   - **发布后必须抽查** GitHub 上正文/标题/资产名是否乱码(连续 `?` 即编码被破坏),发现后立即以 UTF-8 方式修正
     正文再让用户/客户端验证,不得把乱码留到用户测试环节。

## 十、常用基础设施速查

- 配置:core-storage `config.PrefsDataStore`(DataStore,运行权威;历史 Hawk 一次性迁移通道 `KeyValueStore` 已随 hawk 退役下线);各业务 Config 门面见 `com.github.tvbox.osc.config`(SystemConfig)与各模块 config 包。
- 契约 Providers(在 `:spider` 模块的契约包内,原 `:spider-api`):`SourceConfigProviders`/`ParseConfigProviders`/`LiveChannelConfigApi`(含 `getSubscribeLiveSources()`:订阅自带的直播源清单(名字+地址),订阅管理「直播源」页据此列出「来自:&lt;订阅名&gt;」条目;与 `getFallbackChannelGroupList()` 的区别是**始终保留**解析结果,不受"未配用户直播源时兜底列表被清空"影响)/`SourceLoaderProviders`(含 `stopAllSourceTasks`/`resetSources` 源运行态)/`PlayUrlResolverProviders`(批量下载解析)/`SpiderFaultProviders`(某源因插件缺类或初始化失败而不可用时的原因;页面据此给出说法,而不是只显示"暂无数据") 等,业务/UI 一律经它们取源元信息,禁止直触 ApiConfig。`checkModuleDependencies` 已把"app 直连 `ApiConfig`/`JsLoader`/`PlayUrlResolver`"设为红线,白名单只剩组合根 `di/AppCompositionRoot`、启动 `base/App`、`server/ControlManager` 三个装配/注入点。
- 弹窗:统一 `ui/dialog/DialogCoordinator`(center/right/bottom/loading/confirm);同构内容层合并用共享 Panel(如 LiveSettingPanel/DownloadSeriesPanel/PlayingControlPanel),Bottom/Right 收敛为薄壳。
- 流式标签(搜索页历史/热词 chip、联想弹窗 chip):统一 `ui/kit/FlowTagLayout` + `ui/kit/FlowLineBreaker`(**自研**,2026-09-27 起替代第三方 `com.hyman:flowlayout-lib` —— 那条库行高漏算子视图外边距,标签最后一行会被裁掉下半截;排版算术是纯函数并有 `FlowLineBreakerTest` 钉住)。间距只认条目自己的 `layout_margin`,别再引入第二套 spacing 属性,也别再引第三方流式布局库。
- 共享执行器:`util/HeavyTaskUtil`(getBigTaskExecutorService 并行 / getSerialExecutorService 串行);配合 epoch/过期自检做取消语义。
- 播放上下文:`util/player/{PlayRequest,PlaySessionKeys,PlayedVodKey,PlayHistoryRepository,SubtitleCoordinator,PlayParseCoordinator,PlaybackSessions}`。

## 下载鉴权与存储的持续约束（2026-10-01）

- 下载权限必须按实际保存路径判断；Android 11+ 的应用私有目录不得要求“所有文件访问”权限。仅 Wi-Fi 等待属于排队状态。
- URL、Cookie、Referer、UA 与自定义请求头通过公开契约刷新并原子替换；下载模块不得直接访问 WebView、ApiConfig 或具体登录实现，暂停/过期任务不得回写结果。
- HLS 续传必须核对媒体序列、分片路径与顺序、字节范围、密钥/IV、init 布局；不能仅凭数组下标复用，也不能仅因短时鉴权参数变化清空进度。无法安全确认时暂停或清理后重下。
- 401/403 先有限续期，404/410 先有限短重试并刷新清单，再确认永久缺片；登录失效必须可恢复暂停，不得高频循环请求旧地址。分片 URL 不整表持久化。

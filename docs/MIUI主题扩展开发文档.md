# MIUI 主题扩展 · 开发文档

## 1. 项目概览

MIUI 主题扩展是一个面向 MIUI 12–14 及更新 MIUI 版本的 Xposed 增强模块，覆盖付费主题资源、大图标与小组件解锁（详见第 7 节），支持正常应用本地导入的第三方 mtz 主题，并隐藏付费标识与商店广告。模块自带 Material Design 3 配置界面，与 Hook 逻辑打包为单一 APK（单模块 `:app`，包名 `me.purainity.miuithemeextension`，纯 Kotlin，`minSdk 28` / `targetSdk 37`）。

Xposed 入口为 `me.purainity.miuithemeextension.hook.XposedEntry`，仅实现 `IXposedHookLoadPackage`，不使用 zygote 入口。运行诊断写入 Xposed 日志，统一使用 `[MIUIThemeExtension][I/W/E][宿主包名]` 前缀与英文正文，异常在进程内去重防刷屏。

manifest 通过 `xposedscope` 静态声明四个推荐宿主进程：
- **`android`（`system_server`）**：承载配置中心桥接、框架层 DRM 瞬时窗口与广告开关（6.2、8.3、8.6）。
- **`com.android.thememanager`（主题壁纸）**：处理购买态、价格、应用层 DRM、大图标、商店广告与超级壁纸入口（6.1）。
- **`com.miui.personalassistant`（智能助理）**：处理小组件详情页付费判定与卡片角标（6.3）。
- **`com.miui.home`（系统桌面）**：处理 MAML 小组件自动下载许可（6.4）。

---

## 2. 技术选型与硬性约束

### 2.1 技术栈与选型依据

项目基于纯 Kotlin 与单模块 `:app`，UI 采用 XML Views + ViewBinding + Material Design 3，`minSdk 28`（覆盖 MIUI 12 与 LSPosed / Vector 最低要求 Android 9），`targetSdk 37`。几项关键架构决策的依据如下：

- **业务 Hook 仅用 legacy Xposed API（`de.robv.android.xposed.*`，compileOnly）**：legacy（rovo89 `XposedBridge`）是目前唯一在 LSPosed 官方 1.x（止于 1.9.2）、2.x（2.0.0+）和 Vector 分支全线可用的模块 API，官方 2.0.1 移除 libxposed API 100 时亦明确 legacy 模块不受影响。libxposed Modern API 存在 100 → 101 → 102 断裂，且 2.0.3 起禁止 legacy 与 Modern 交叉调用，单 APK 无法靠 Modern 覆盖全线框架。此外，不得硬编码调用栈深度或借调用栈探测框架实现（2.x 责任链模式下调用栈更深），运行时框架版本只读 `XposedBridge.getXposedVersion()`。
- **跨进程配置走 `system_server` 配置桥（替代模块侧 `ContentProvider` 与 `XSharedPreferences`）**：
  - *模块侧 `ContentProvider` 的问题*：宿主在开机与前台切换时查询模块自身 Provider，会导致模块开机自启并反复被后台拉起。当模块被 HMA-OSS 等工具隐藏时，Duck Detector 等环境检测器会通过内核 `syscall(SYS_getpriority, PRIO_USER, uid)` 扫描存活 UID，并与被过滤的 `PackageManager.getPackagesForUid` 交叉比对而报警告；模块无存活进程时 `getpriority` 返回 `ESRCH`，不会告警。
  - *`XSharedPreferences` / NSP 的问题*：New XSharedPreferences（由 `xposedminversion >= 93` 或 `xposedsharedprefs` 启用）已在 LSPosed 2.2.0 标记废弃警告并计划于 2.3.0 移除，因此 manifest 锁定 `xposedminversion=82` 且不声明 `xposedsharedprefs`。无 NSP 模式下经典 `XSharedPreferences` 经 `DirectAccessService` 直读 `/data/data/<pkg>/shared_prefs/`，在 Android 9+ `0700` 与 SELinux `app_data_file` MCS 隔离下无法被应用宿主跨沙盒读取。
  - *`system_server` 配置桥方案*：`android`（`system_server`）本就是 DRM 窗口的必需作用域。配置由 `system_server` 持久化在 `/data/system/` 私有目录，并 Hook 同进程内的 `SettingsProvider.call(String, String, Bundle)` 向模块自身与三个应用宿主提供受鉴权的读写及 `IBinder` 实时推送。模块自身不再导出 `ContentProvider`、也不声明 `directBootAware`，实现**零开机自启、零后台拉起**；同时不向 `ServiceManager` 注册系统服务、不碰 `activity`/`serial` Binder，Direct Boot 阶段立即可同步读盘，全程仅依赖公开 SDK `ContentResolver.call`。
- **混淆对抗采用纯 Kotlin 只读 DEX 解析（`DexIndex` + `HostDiscovery`）**：主题壁纸的 DRM 业务方法与大图标任务已被混淆且随版本改名，按方法签名与 `const-string` 特征扫描定位即可稳定命中，无需打包 native so 检索库。

### 2.2 硬性红线

- 禁止引入 `libxposed`（任何形式，含 100/101/102 Hook API 与 Service Provider）。
- 禁止经典 `XSharedPreferences`、New XSharedPreferences（NSP），以及在模块自身导出 `ContentProvider` 或引入会导致模块开机自启、后台被拉起的组件。
- UI 仅使用 XML Views + ViewBinding + Material Design 3，不使用 DataBinding。
- 禁止引入携带 so 原生库的依赖。
- 禁止任何需要申请 root 权限的功能。
- 文案禁止出现“HyperOS”，一律表述为 MIUI。

### 2.3 代码分层与 Release 构建

代码按职责与宿主分包组织：`config/` 负责开关模型、配置桥协议与存储；`dex/` 拆分为纯 DEX 二进制解析（`DexIndex`）与宿主特征发现（`HostDiscovery`）；`hook/core/` 提供通用基础设施（日志、装配、宿主配置客户端、瞬时窗口、回滚日志、身份弱映射）；`hook/system/`、`hook/theme/`、`hook/widget/` 各自承载对应宿主进程。

Release 签名通过 Gradle 属性（`ANDROID_RELEASE_KEYSTORE_*` 四项）按需开启 v2 + v3 签名（Debug 复用），仓库内不存 keystore。Release 启用 R8 代码与资源优化，自定义规则位于 `app/src/main/keepRules/rules.keep`：保留 `XposedEntry`（构造与 `handleLoadPackage`）、`ModuleStatus`（`markActive`、`reportXposedApi`），并暂留 `kotlin.**` / `kotlinx.**` 的 `-keepnames` 兼容防护（未使用的类仍会被裁剪，待完整 release 实机验证后评估收窄）。每次调整优化范围或保留规则后，须构建 release 并在真机验证启动、激活、配置桥与核心 Hook。

---

## 3. 功能开关

### 3.1 开关清单

| 键名 | 默认值 | 界面名称 | 开启后的效果 |
| --- | --- | --- | --- |
| `master_enabled` | `false` | 总开关 | 全部功能生效的前提；关闭后一切 Hook 放行原逻辑 |
| `allow_third_party_themes` | `true` | 允许使用第三方主题 | 本地导入的 mtz 主题可正常应用且不被系统还原；不改写价格与购买态。控制框架层普通资源 DRM 窗口（6.2 #3–#4）及应用层无 `productId` 普通资源的 DRM 兜底（6.1 #14）；`unlock_paid_resources` 从属于本开关 |
| `unlock_paid_resources` | `false` | 解锁付费主题资源 | 普通资源类（主题、字体、锁屏样式、息屏、铃声等，全集见第 7 节）的购买态、授权态与价格视为免费可用（含 DRM 授权层）；主题与字体共用底层购买对象，不拆分；从属于 `allow_third_party_themes` |
| `hide_paid_badges` | `true` | 隐藏主题付费标识 | 主题与字体卡片的价格/折扣控件归零显示（纯 UI 层；该控件实测仅用于主题与字体卡片，故只从属于 `unlock_paid_resources`） |
| `unlock_large_icons` | `false` | 解锁付费大图标 | 付费大图标可下载应用，商店推荐流（feed）卡片价格归零显示，并准备空授权占位文件（8.5） |
| `unlock_paid_widgets` | `false` | 解锁付费小组件 | 智能助理、系统桌面与商店中的付费 MAML 小组件可下载、可添加；超级壁纸按 MAML 链路归入本开关 |
| `hide_widget_pay_badges` | `true` | 隐藏小组件付费标识 | 智能助理套装卡片与普通小组件卡片不再显示付费角标（纯 UI 层，覆盖精选、分类、趣味等页面） |
| `hide_theme_ads` | `true` | 隐藏主题商店广告 | 广告判定失效、视频广告失效、广告卡片宽高归零并隐藏 |
| `hide_launcher_icon` | `false` | 隐藏模块桌面图标 | 隐藏桌面启动图标（默认显示）；与 Hook 激活状态无关 |

### 3.2 联动规则

从属关系：`unlock_paid_resources` → `allow_third_party_themes`；`hide_paid_badges` → `unlock_paid_resources`；`hide_widget_pay_badges` → `unlock_paid_widgets`。

- 总开关关闭时，下方全部开关禁用；依赖的上级开关关闭时，子开关原生禁用且整行不可点击，标题与说明文字保持原色，不追加额外说明。
- 关闭父开关只禁用子开关并保留存储值；重新开启父开关时不自动改写子开关。
- 大图标**不设**独立角标开关：主题/字体与小组件角标属于纯展示层 Hook，而大图标 feed 卡片价格直接读取 `UIProduct` / `LargeIconElement` 模型字段（同时参与购买判定），由 `unlock_large_icons` 在数据层统一处理。

### 3.3 生效判定与 Hook 映射

回调内的生效公式：
- `hide_paid_badges`：`master_enabled && allow_third_party_themes && unlock_paid_resources && hide_paid_badges`
- `hide_widget_pay_badges`：`master_enabled && unlock_paid_widgets && hide_widget_pay_badges`
- `unlock_paid_resources`：`master_enabled && allow_third_party_themes && unlock_paid_resources`
- `allow_third_party_themes`、`unlock_large_icons`、`unlock_paid_widgets`、`hide_theme_ads`：`master_enabled` 与自身均开启
- **DRM 层**（框架窗口 6.2 #3–#4、应用层 6.1 #14 中无 `productId` 的本地资源）按资源类别分开关：普通资源 → `allow_third_party_themes`，大图标 → `unlock_large_icons`，MAML → `unlock_paid_widgets`。
- **数据层**（6.1 #1–#5）按资源类别分开关：普通资源 → `unlock_paid_resources`，大图标 → `unlock_large_icons`，MAML → `unlock_paid_widgets`；无有效 `productId` 的对象一律放行原逻辑（探测保护，8.2）。
- 常驻 Hook 在开关关闭时直接放行，无需动态卸载；瞬时 Hook 退出时无条件清理（8.3）。

| 开关 | 覆盖的 Hook（编号见第 6 节） |
| --- | --- |
| `master_enabled` | 全部业务 Hook 的总门控 |
| `allow_third_party_themes` | 6.2 #3–#4（普通资源路径）；6.1 #14（无 `productId` 的本地导入普通资源） |
| `unlock_paid_resources` | 6.1 #1–#5、#14（有 `productId` 的普通资源）；经从属关系联动 6.2 #3–#4 |
| `unlock_large_icons` | 6.1 #15、#18–#19；6.1 #1–#5、#14（大图标）；6.2 #3–#4（`large_icons` 路径） |
| `unlock_paid_widgets` | 6.1 #13、#17；6.1 #1–#5、#14（MAML）；6.2 #3–#4（MAML 路径）；6.3 #1–#11；6.4 全部 |
| `hide_paid_badges` | 6.1 #6 |
| `hide_widget_pay_badges` | 6.3 #12–#13 |
| `hide_theme_ads` | 6.1 #7–#12；6.2 #5–#6 |
| `hide_launcher_icon` | 无 Hook，仅控制 `activity-alias` 启停 |

---

## 4. 配置界面

主界面为单 Activity + 独立关于页，遵循 Material Design 3 与 edge-to-edge（自动适配系统栏 inset）。主界面由 TopAppBar（仅标题“MIUI 主题扩展”，无菜单按钮）和纵向滚动内容组成；每个分组使用一张 Filled 卡片（`surfaceContainer`），上方为 `TitleSmall`（`primary` 色）分组标题；设置行为双行列表（24dp 线性图标 + 标题 + 说明 + `MaterialSwitch`），整行可点击。

```
┌────────────────────────────────────────┐
│ TopAppBar：MIUI 主题扩展                │
├────────────────────────────────────────┤
│ 〔激活状态卡〕图标 + 状态 + 提示         │
│ ┌────────────────────────────────────┐ │
│ │ 版本信息卡（8 项信息行，可长按复制）  │ │
│ └────────────────────────────────────┘ │
│ ┌────────────────────────────────────┐ │
│ │ ▸ 总开关                 [Switch]   │ │
│ └────────────────────────────────────┘ │
│ 主题资源                                │
│ ┌────────────────────────────────────┐ │
│ │ ▸ 允许使用第三方主题      [Switch]   │ │
│ │ ▸ 解锁付费主题资源        [Switch]   │ │
│ │ ▸ 隐藏主题付费标识        [Switch]   │ │
│ └────────────────────────────────────┘ │
│ 大图标                                  │
│ ┌────────────────────────────────────┐ │
│ │ ▸ 解锁付费大图标          [Switch]   │ │
│ └────────────────────────────────────┘ │
│ 小组件                                  │
│ ┌────────────────────────────────────┐ │
│ │ ▸ 解锁付费小组件          [Switch]   │ │
│ │ ▸ 隐藏小组件付费标识      [Switch]   │ │
│ └────────────────────────────────────┘ │
│ 广告                                    │
│ ┌────────────────────────────────────┐ │
│ │ ▸ 隐藏主题商店广告        [Switch]   │ │
│ └────────────────────────────────────┘ │
│ 其他设置                                │
│ ┌────────────────────────────────────┐ │
│ │ ▸ 隐藏模块桌面图标        [Switch]   │ │
│ └────────────────────────────────────┘ │
│ ┌────────────────────────────────────┐ │
│ │ ▸ 关于                           ›  │ │
│ └────────────────────────────────────┘ │
└────────────────────────────────────────┘
```

### 4.1 激活状态卡（三态）

结合模块自身激活标志（`ModuleStatus.isActive()`）与 `ConfigStore.syncOnOpen().bridgeReady`（`system_server` 配置桥连通性）展示三种状态，状态图标无障碍描述与标题同步：

| 状态 | 判定 | 配色 | 标题与提示 |
| --- | --- | --- | --- |
| 未激活 | `!isActive()` | `errorContainer` / `onErrorContainer` | 模块未激活 / 请先在 LSPosed 中启用模块并勾选作用域，再重启手机 |
| 系统框架未就绪 | `isActive() && !bridgeReady` | `errorContainer` / `onErrorContainer` | 系统框架未就绪 / 请确认已在 LSPosed 中勾选“系统框架 (android)”作用域并重启手机 |
| 已激活 | `isActive() && bridgeReady` | `primaryContainer` / `onPrimaryContainer` | 模块已激活 / 首次启用需重启手机，此后开关修改即时生效 |

### 4.2 版本信息卡

共 8 项双行条目（内容可长按选中复制）：模块版本（`versionName (versionCode)`）、设备型号（`ro.product.marketname` 回退 `Build.MODEL`，附 `Build.DEVICE`）、系统版本（`Android {RELEASE} (API {SDK_INT})`）、MIUI 版本（`Build.VERSION.INCREMENTAL`）、Xposed API 版本（由 `XposedEntry` 记入 `ModuleStatus`，未加载显示“未检测到”）、以及主题壁纸 / 智能助理 / 系统桌面三个宿主版本（未安装显示“未安装”，查询异常或 `versionName` 为空显示“无法读取”）。

### 4.3 图标来源、设置分组与图标隐藏

**图标来源规范**：界面线性图标统一取自 Google 官方 [Material Symbols](https://github.com/google/material-design-icons) 的现成 Android VectorDrawable（路径 `symbols/android/<图标名>/materialsymbolsoutlined/<图标名>_24px.xml`，原样复制为 `res/drawable/ic_<图标名>.xml`），不手绘或改写 `pathData`。

各功能分组与行首图标：
- 独立卡片：总开关（`power_settings_new`）
- 主题资源：允许使用第三方主题（`palette`）、解锁付费主题资源（`lock_open`）、隐藏主题付费标识（`money_off`）
- 大图标：解锁付费大图标（`apps`）
- 小组件：解锁付费小组件（`widgets`）、隐藏小组件付费标识（`money_off`）
- 广告：隐藏主题商店广告（`ad_off`）
- 其他设置：隐藏模块桌面图标（`visibility_off`）

图标隐藏通过启停指向 `MainActivity` 的 `activity-alias`（`.Launcher`，标志 `DONT_KILL_APP`）实现：设置失败时回滚存储值并提示；每次 `onResume` 按组件实际状态自愈回写配置；说明文案提醒在 LSPosed 中关闭“强制显示桌面图标”。

### 4.4 关于页（`AboutActivity`）

由主界面底部独立卡片进入（`info` + `chevron`），顶栏带返回按钮：
- **页头卡**：应用图标（正方形，高度随名称与版本两行文字整体高度自适应）+ 应用名 + `版本 {versionName}（{longVersionCode}）`
- **项目信息卡**：本项目 GitHub（`code`）与作者主页（`person`），点击打开系统浏览器
- **致谢卡**：Miui 主题破解（yuk、YuKongA、linqiqi）、PersonalizeHyperTheme / FuckMiuiThemeManager（tangjin）、MIUI 扩展（`com.miui.android.t`）
- **开源许可卡**：列出直接依赖、传递依赖与随包资源（Material Symbols、AndroidX、View Binding、Material Components、Kotlin、kotlinx.coroutines、kotlinx.serialization、JetBrains Annotations、Guava、Error Prone、JSpecify、Xposed API），每项三行（名称 / 作者 · 协议 / 主页根地址），点击打开链接

界面文案统一使用“主题壁纸 / 智能助理 / 系统桌面 / MIUI 版本”，禁止出现“HyperOS”。

---

## 5. Hook 总体设计

### 5.1 进程分发

`XposedEntry.handleLoadPackage` 按 `param.packageName` 分发：
- `me.purainity.miuithemeextension`：执行激活自检与 Xposed API 版本记录（8.8）；
- `android`：安装 `SystemConfigBridge`（同步读盘 + 挂载 `SettingsProvider` 桥）与框架层 DRM / 广告 Hook（6.2）；
- `com.android.thememanager`、`com.miui.personalassistant`、`com.miui.home`：Hook `Application.attach(Context)` 连接 `HostConfigClient`（向 `system_server` 拉取快照并订阅实时推送），Hook `Activity.onResume` 做前台轻查兜底，并装配对应业务 Hook；主题壁纸同时传入主 APK 与 split APK 路径用于 DEX 扫描（8.4）。

### 5.2 公共约定

- **容错与异常隔离**：目标类或方法缺失时静默跳过；每个 Hook 安装与回调独立隔离，普通异常仅记日志、不影响宿主原方法与其他 Hook，`VirtualMachineError` 与 `ThreadDeath` 原样上抛。
- **诊断日志**：统一前缀 `[MIUIThemeExtension][I/W/E][完整宿主包名]`，英文正文。各宿主启动时输出版本、进程名与功能组挂载摘要（必需组挂载为 0 时输出警告，可选组缺失不警告）；异常按 `(host, point, phase, exceptionType)` 进程内去重，不输出异常消息、商品 ID 或文件路径；不逐次打印业务 Hook 命中日志。
- **精确匹配**：按名匹配时同时核验参数与返回类型；混淆目标一律经特征扫描或参数结构匹配定位，不写硬编码混淆名。
- **after 回调纪律**：原方法抛异常时框架仍触发 `afterHookedMethod`（`param.hasThrowable() == true`），且写入 `param.result` 会清除异常。所有改写结果的 after 回调必须先判 `!param.hasThrowable()`；异常路径只做清理（弹栈、退出窗口），不掩盖宿主异常。
- **版本适配策略**：按类、签名、特征逐级判定，不按宿主版本号一刀切。

---

## 6. 各进程 Hook 明细

### 6.1 `com.android.thememanager`（主题壁纸）

由 `hook/theme/` 分文件承载：`ThemeResourceHooks`（#1–#6、#16–#17）、`ThemeAdHooks`（#7–#12）、`LargeIconFeedHooks`（#18–#19）、`ThemeDrmHooks`（#14–#15），并复用 `WidgetHooks.maml`（#13）。

| # | 目标 | 匹配方式 | 时机 | 行为 | 开关 |
| --- | --- | --- | --- | --- | --- |
| 1 | `basemodule.resource.model.Resource`、`ResourceOnlineProperties` → `isAuthorizedResource()`、`isProductBought()` | 按名，无参返回 `boolean`（后者无 `isAuthorizedResource`，自动跳过） | before | `result = true` | 按类别 |
| 2 | 同上 → `setProductBought(boolean)` | 按名，`(Z)V` | before | `args[0] = true` | 按类别 |
| 3 | 同上 → `getProductPrice()` | 按名，`()I` | before | `result = 0` | 按类别 |
| 4 | 同上 → `setProductPrice(int)` | 按名，`(I)V` | before | `args[0] = 0` | 按类别 |
| 5 | `detail.theme.model.OnlineResourceDetail` → `toResource()` | 按名，返回 `Resource`，全重载 | after | 登记详情与返回对象类别标签；原值入回滚日志（8.7）；详情对象写 `bought=true`、`productPrice=0`、`originPrice=0`（逐字段容错）；返回对象调 `setProductBought(true)`、`setProductPrice(0)` | 按类别 |
| 6 | `basemodule.views.DiscountPriceView` → `public (II)V` 价格入口 | 仅匹配 `public void (int, int)`，不依赖方法名 | before | `args[0] = 0`、`args[1] = 0`，交由宿主自身渲染免费态，不硬编码文案 | `hide_paid_badges` |
| 7 | `basemodule.ad.model.AdInfoResponse` → `isAdValid(AdInfo)` | 按名，单参 `AdInfo` | before | `result = false` | `hide_theme_ads` |
| 8 | `basemodule.ad.model.AdInfo` → `isVideoAd()` | 按名，`()Z` | before | `result = false` | `hide_theme_ads` |
| 9–11 | `PureAdBannerViewHolder`、`SelfFontItemAdViewHolder`、`SelfRingtoneItemAdViewHolder` 构造器 | `(View, RecommendListViewAdapter[, int])` | after | `args[0]` 非空时：已有 `LayoutParams` 宽高置 0，否则按父容器（Frame/Linear/RelativeLayout）新建 `(0, 0)`；随后 `visibility = GONE` | `hide_theme_ads` |
| 12 | `BaseAdViewHolder` 构造器 `(View, RecommendListViewAdapter)` | 仅在 #9–#11 全部未挂上时兜底安装；回调内校验 `thisObject` 属于上述三类 | after | 同 #9–#11 | `hide_theme_ads` |
| 13 | `com.miui.maml.widget.edit.MamlutilKt` → `themeManagerSupportPaidWidget(Context)` | 按名，`(Context)Z`，存在才挂（可选组） | before | `result = false`，令 MAML 授权工具按无付费机制处理（主题壁纸进程内实测无外部调用方，作跨版本保险） | `unlock_paid_widgets` |
| 14 | 应用层 DRM 业务方法（DEX 扫描，8.4）：`controller.online` 包下返回 `DrmResult`、单参 `Resource` 的实例方法 | DEX 特征定位 | after | 无异常且返回非 null 时两条放行路径：① 有 `productId` 且按类别允许（探测保护见 8.2）→ 注入真实 `DRM_SUCCESS`；② 无 `productId` 的普通资源（本地导入主题）且 `allow_third_party_themes` 开启 → 注入 `DRM_SUCCESS`（不触碰价格与购买态） | ① 按类别；② `allow_third_party_themes` |
| 15 | 大图标应用任务（DEX 扫描，8.4）：参数 `[Void[]]`、任务类持有 `Resource` 实例字段 | DEX 特征定位 + 字段确认 | before + after | before：任务持有的 `Resource` 压入线程任务栈；`productId` 安全且 `unlock_large_icons` 开启时准备空 `.mra` 占位文件（8.5）。after：无条件出栈 | 栈服务类别判定；占位文件 = `unlock_large_icons` |
| 16 | `Resource` → `clone()` | 按名，`()Resource`（排除返回 `Object` 的 bridge 方法） | after | 将原对象类别标签传播到克隆对象（DRM 校验内部会克隆资源） | 标签机制 |
| 17 | `superwallpaper.activity.MamlSuperWallpaperDetailActivity`（挂 `Activity.onCreate`，回调内校验类型） | 类存在才挂（可选组） | before | 修正 `extra_bundle` 的 `classLoader`，读取 `extra_superwallpaper_info` 并为该 `Resource` 登记 `MAML` 标签 | 标签机制 |
| 18 | `com.android.thememanager.model.LargeIconElement` → `create(UIProduct, int)` | 精确静态工厂签名（首参 `UIProduct`、次参 `int`、返回 `LargeIconElement`） | after | `unlock_large_icons` 开启、返回非 null 且 `productId` 非空时：原值入回滚日志，写 `currentPriceInCent=0`、`originPriceInCent=0`、`hasBought=true` | `unlock_large_icons` |
| 19 | `LargeIconHomeCardViewHolder`、`LargeIconTwoItemCardViewHolder`、`LargeIconItemViewHolder`（含内部类）→ 绑定方法 | 参数结构匹配（`FeedBinding`）：非静态、非桥接、返回 `void`，参数为单个 `UIProduct` 或单个声明 `UIProduct` 实例字段的包装对象，其余参数限 `int`/`Integer` | before | `unlock_large_icons` 开启且 `productUuid` 非空时：原值入回滚日志，写 `currentPriceInCent=0`、`originPriceInCent=0`、`isPurchased=true`（价格 ≤0 时宿主格式化函数自带“免费”分支） | `unlock_large_icons` |

### 6.2 `android`（`system_server`，配置桥与 DRM 框架层）

由 `hook/system/` 承载（`SystemConfigBridge` 与 `SystemHooks`）。窗口租借的类别 → 开关映射：普通资源 → `allow_third_party_themes`（`unlock_paid_resources` 从属于前者，框架层无需单列），大图标 → `unlock_large_icons`，MAML → `unlock_paid_widgets`。

| # | 目标 | 匹配方式 | 时机 | 行为 | 开关 |
| --- | --- | --- | --- | --- | --- |
| 1 | `android.content.ContentProvider` → `attachInfo(Context, ProviderInfo)` | 按名，精确两参签名 | after | 发现 `ProviderInfo.authority` 包含 `"settings"` 时，一次性为该 `SettingsProvider` 具体类挂载 #2 | 基础设施 |
| 2 | `SettingsProvider` 具体类 → `call(String, String, Bundle)` | 按名，精确三参签名 `(String, String, Bundle) -> Bundle` | before | 仅处理本模块私有 `method`；经 `Binder.getCallingUid()` 鉴权后响应 `get` / `set` / `subscribe`（8.6）；未授权调用方与无关方法直接放行原逻辑 | 基础设施 |
| 3 | `miui.drm.ThemeReceiver` → `validateTheme` | 精确双版本签名：四参 `(Context, String, String, Map) -> void` 或三参 `(Context, String, String) -> boolean` | before + after | before：读取 `SystemConfigBridge` 当前内存配置，按 `args[1]`（主题目录路径）判定类别（8.1），进入瞬时 DRM 窗口。after：无条件退出窗口 | 按类别 |
| 4 | `miui.drm.DrmManager` → `isLegal`（全部返回 `DrmResult` 重载）、`isPermanentRights`、`isRightsFileLegal`（返回 `boolean` 重载） | 按名 + 返回类型；仅在窗口存续期间动态挂载 | before（窗口内） | 当前线程存在已租借帧且该类别对应开关开启时：`isLegal` → 真实 `DRM_SUCCESS`，后两者 → `true`；否则放行真实校验 | 按类别 |
| 5 | `miui.drm.DrmManager` → `isSupportAd` | 按名，单参 `Context` 或 `File` | before | `result = false` | `hide_theme_ads` |
| 6 | `miui.drm.DrmManager` → `setSupportAd(Context, boolean)` | 精确签名 | before | `result = null`，跳过原方法 | `hide_theme_ads` |

### 6.3 `com.miui.personalassistant`（智能助理）

由 `hook/widget/` 承载。#1–#11 属 `unlock_paid_widgets`，#12–#13 属 `hide_widget_pay_badges`（均受 `master_enabled` 门控）。

| # | 目标 | 匹配方式 | 时机 | 行为 |
| --- | --- | --- | --- | --- |
| 1 | `com.miui.maml.widget.edit.MamlutilKt` → `themeManagerSupportPaidWidget(Context)` | 按名，`(Context)Z`（可选组） | before | `result = false` |
| 2–3 | `picker.business.detail.bean.PickerDetailResponse` → `isPay()` / `isBought()` | 按名，`()Z` | before | `false` / `true` |
| 4–5 | `picker.business.detail.bean.PickerDetailResponseWrapper` → `isPay()` / `isBought()` | 按名，`()Z` | before | `false` / `true` |
| 6 | `picker.business.detail.PickerDetailViewModel` → `isCanDirectAddMaMl(int)` | 精确签名 `(I)Z` | after | `result = true` |
| 7 | `picker.business.detail.utils.PickerDetailDownloadManager$Companion` → `isCanDownload(PickerDetailResponse)` | 按名，单参 `PickerDetailResponse` | before | `result = true` |
| 8 | `picker.business.detail.utils.PickerDetailUtil` → `isCanAutoDownloadMaMl()` | 按名，`()Z` | before | `result = true` |
| 9–11 | `PickerDetailViewModel` → `shouldCheckMamlBoughtState(int)` / `isTargetPositionMamlPayAndDownloading(int)` / `checkIsIndependentProcessWidgetForPosition(int)` | 精确签名 `(I)Z` | before | `false` / `false` / `true` |
| 12 | `picker.bean.cards.SuitEntity` → `isShowPayLogo()` | 按名，`()Z` | after | `result = false`（套装卡片） |
| 13 | `android.view.View` → `setVisibility(int)` | 仅限智能助理进程，且目标为本包资源 `iv_pay_logo` 或 `iv_pay_logo_with_add` 对应的 `ImageView` | before | 开启时将宿主请求的 `VISIBLE` 改为 `GONE`，并记录宿主最近请求的可见性供开关切换时重放（8.7）；不改写 `RegularWidgetEntity.isPay()`，避免影响长按等交互行为 |

### 6.4 `com.miui.home`（系统桌面）

两点均属 `unlock_paid_widgets`（受 `master_enabled` 门控）。

| # | 目标 | 匹配方式 | 时机 | 行为 |
| --- | --- | --- | --- | --- |
| 1 | `com.miui.maml.widget.edit.MamlutilKt` → `themeManagerSupportPaidWidget(Context)` | 按名，`(Context)Z`（可选组） | before | `result = false` |
| 2 | `com.miui.home.launcher.gadget.MaMlPendingHostView` → `isCanAutoStartDownload()` | 按名，`()Z` | before | `result = true` |

---

## 7. 主题壁纸资源类别与收费现状

本节梳理 `com.android.thememanager` 内部的资源分类体系、收费链路与 Hook 对应关系，是第 3 节开关划分与 8.1 `ResourcePolicy` 的设计依据。

### 7.1 多套分类概念的边界

| 维度 | 宿主载体 | 内容 | 边界说明 |
| --- | --- | --- | --- |
| **商品类别注册表** | `ConstantsHelper.id` Map | 11 个 `resourceCode` → `FlexTab`：`hybrid`、`widget_suit`、`theme`、`wallpaper`、`videowallpaper`、`aod`、`ringtone`、`fonts`、`icons`、`miwallpaper`、`largeicons` | 唯一权威商品类别表；`widget` 为历史服务端类型码，已不再作为 TAB 类别 |
| TAB 显隐与排序 | `Config.main_tab_sort` + `Config$AbTestResult.main_tab_sort` | 逗号分隔序列 | 服务端可动态下发 AB 实验覆盖，不同设备可见 TAB 不同，非全集 |
| **购买能力判定** | `ResourceContextManager` 构造 `ResourceContext` 时调用 `util.se.t()` | `t() = !ki() && !ni7()` | 客户端唯一硬编码免费名单 |
| 存储路径映射 | `ConstantsHelper.u` Map | `resourceCode` → 存储目录（如 `spwallpaper` → `<theme>/spwallpaper`） | 仅决定文件落位 |
| 主题模块位掩码 | `ConstantsHelper.a` / `bb` Map（`0x1..0x20000000`） | 选装模块位掩码（`-1` 为全集） | 描述主题内部部件，非商品类别 |
| 显示名 / 规范目录名 | `ConstantsHelper.w` / `bo` Map | 如 `spwallpaper -> "SuperWallpaper"`、`photoframe_2x2 -> photo_frame_2x2` | 仅展示与路径归一化 |
| 主题内子资源码 | `RelatedResource.getResourceCode()` | `framework-res`、`launcher`、`statusbar`、`BootAnimation`、`boots`、`animation`、`contact`、`Mms`、`incallshow`、`thirdapp`、`notification`、`alarm`、`bootaudio`、`audioeffect`、`ringtones`、`alarmscreen`、`mmsringtone`、`calendarringtone` 等 | 无独立 `productId`，随父资源逐项校验 |
| 组件描述符 | gadget 常量 | `clock_1x2`、`photo_frame_*`、`icons_2x3`、`HOVER`、`POP` 等 | 组件选择器描述符，非商品 |
| 常量原料库 | `ThemeResourceConstants` | 340 个常量字段 | 上述各表的常量来源，无判定逻辑 |

客户端收费判定链路：
```
main_tab_sort（TAB 显隐/排序）
  → ConstantsHelper.id（商品类别注册表）
    → ResourceContextManager 调 se.t() 写入 purchaseSupported（!ki() && !ni7()）
      → 服务端价格字段（Resource.productPrice / UIProduct.currentPriceInCent）决定最终收费展示
```

由此形成四层收费现状：
- **硬编码免费**：`ki()` 名单（`bootaudio / ringtone / notification / alarm / audioeffect`）与 `ni7()` 精确匹配名单（`wallpaper / lockscreen`）。其中铃声 TAB 实为第三方酷音 H5（`kuyin123.com`），无本地购买管线。
- **可收费、当前运营免费**：`theme`（广告变现，配套 `DrmManager.setSupportAd`）、`hybrid`、`icons`、`lockstyle`、`aod`、`videowallpaper` 族；完整保留支付与试用代码，服务端当前价格为 0。
- **实际收费**：`fonts`（免费/付费混排）、`largeicons`（批量购买体系）、`widget_suit`（`WidgetPurchaseActivity`，历史码 `widget` 同链路）。
- **可收费、入口当前关闭**：`miwallpaper` 族（被 `main_tab_sort` 隐藏，有 `DrmManager.getTrialLimits` 试用体系）以及不在注册表中的超级壁纸变体码 `spwallpaper / splockscreen / spaod`（独立入口 `MamlSuperWallpaperDetailActivity` 仍保留）。

### 7.2 资源类别 × 开关 × Hook 映射表

| 类别 | 码位性质 | 收费现状 | 归类与开关 | 对应 Hook |
| --- | --- | --- | --- | --- |
| `theme`、`hybrid`、`icons`、`aod`、`videowallpaper`（含变体）、`dynamicvideowallpaper`、`miwallpaper`（含变体） | 注册表码 | 可收费（当前免费或入口关闭） | 普通资源：数据层 `unlock_paid_resources`，DRM 层 `allow_third_party_themes` | 6.1 #1–#5、#6、#14；6.2 #3–#4 |
| `fonts` / `Font` | 注册表码 | 实际收费 | 同上 | 同上 |
| `wallpaper`（含变体）、`ringtone` | 注册表码 | 硬编码免费 | 同上（免费态下探测保护无副作用） | 同上 |
| `lockscreen`（含变体）、`lockstyle`（含变体） | 非 TAB 码 | `lockscreen` 免费 / `lockstyle` 可收费 | 同上 | 独立对象同上；子资源经 #14 按父资源分类 |
| `largeicons` | 注册表码 | 实际收费 | 大图标：`unlock_large_icons` | 6.1 #1–#5、#14、#15、#18–#19；6.2 #3–#4（`large_icons` 路径） |
| `widget_suit` / 历史码 `widget` | 注册表码 / 历史码 | 实际收费 | MAML：`unlock_paid_widgets` | 6.1 #13；6.3 #1–#11；6.4 |
| `spwallpaper`、`splockscreen`、`spaod`、`SuperWallpaper` | 非 TAB 码 | 可收费（试用/购买状态机） | MAML：`unlock_paid_widgets` | 6.1 #17、#13；6.3；6.4 |

> 非独立商品（主题内 `RelatedResource` 子模块与桌面 gadget 描述符）不单占开关：子模块随父资源经 #14 与 6.2 #3 覆盖，gadget 无 `productId` 由探测保护自动放行。推荐流卡片直读 `UIProduct.currentPriceInCent`、不经 `Resource` 管线，其中主题/字体卡片由 `DiscountPriceView`（#6）覆盖，大图标卡片由 #18–#19 覆盖。

### 7.3 DRM 校验链速览

- **应用层 `DrmService`（6.1 #14 目标）**：先 `clone` 资源 → 内容路径为空或 `/system` 前缀直接放行 → 逐子资源查 `.mra` 文件 → 若 `.mra` 文件 SHA-1 等于空文件哈希（`da39a3ee…`）则跳过该项校验（8.5 空占位文件方案的直接依据）→ 其余调用框架 `miui.drm.DrmManager.isLegal`。
- **MAML 编辑器链路（`widget-edit` SDK）**：`MamlDrmUtilKt.isLegal` 先经 `themeManagerSupportPaidWidget` 门禁（读主题壁纸 manifest 的 `supportPaidWidget`），再校验 `<productId>.zip` 与 `<productId>.right` 成对文件；消费方为智能助理与系统桌面。
- **超级壁纸（`sp*`）**：走 `ThemeStatus` + `DrmManager.getTrialLimits`（经 `ResourceApplyHelper`），不走 zip/.right 校验。
- **大图标应用任务（`ApplyLargeIconTask`，6.1 #15 目标）**：应用前构造无 `productId` 的探测 `Resource`，校验其价格非零、购买态为 `false`、DRM 非成功，否则报 `apply failed`（即 8.2 探测保护的来源）。
- **框架层 DRM（6.2）**：`ThemeReceiver.validateTheme` 与 `DrmManager` 位于系统框架，运行在 `system_server`。

---

## 8. 核心机制

### 8.1 资源分类（`ResourcePolicy` 与 `ThemeResourceContext`）

主题壁纸中的资源分为四类：`STANDARD`（普通资源）、`LARGE_ICON`（大图标）、`MAML`（小组件与超级壁纸）、`UNSUPPORTED`（未知，永不改写）。判定按以下优先级执行：

1. **对象身份标签缓存（`WeakIdentityMap`）**：`toResource()`（#5）与超级壁纸入口（#17）登记过的对象直接命中（对象本身及其 `onlineProperties` 均可命中）。使用基于 `System.identityHashCode` 与 `===` 的弱引用映射，避免宿主模型实现值相等时错发标签；`Resource.clone()`（#16）负责将标签传递到克隆体。
2. **线程大图标任务栈**：当前线程正在执行大图标应用任务（#15）时，该任务持有的 `Resource` 判为 `LARGE_ICON`。
3. **字段有序子串匹配**：读取 `category`（在 `onlineProperties` 上）与 `productType`（在 `OnlineResourceDetail` 上），按小写子串有序匹配：
   - 先大图标：`largeicon`、`large_icon`（先于 `icon` / `icons`）；
   - 再 MAML：`maml`、`widget`、`spwallpaper`、`splockscreen`、`spaod`、`superwallpaper`（先于 `wallpaper` / `lockscreen` / `aod`）；
   - 再普通资源：`theme`、`font`、`wallpaper`、`lockscreen`、`lockstyle`、`icons`、`icon`、`hybrid`、`aod`、`ringtone`、`notification`、`alarm`、`bootaudio`、`audioeffect`（自动覆盖 `videowallpaper`、`miwallpaper`、`mmsringtone` 等复合词）；
   - 其余为 `UNSUPPORTED`。
   - 两字段合成规则：`LARGE_ICON` / `MAML` 优先采用；其次 `category` 非未知取 `category`，否则取 `productType`。

框架层（6.2 #3）按 `/data/system/theme/` 下的路径段等价分类：含 `large_icons` 或 `largeicons` 段 → `LARGE_ICON`，含 MAML 关键词段 → `MAML`，其余主题目录 → `STANDARD`，非主题目录 → `UNSUPPORTED`。

### 8.2 门控与探测保护

针对大图标应用前的环境探测（7.3）：
- **数据层（6.1 #1–#5）**：先取对象 `productId`（`Resource` 经 `onlineProperties` 读取，详情对象直接读字段）。`productId` 为空或空白时一律放行原逻辑（同时保证本地导入主题不被改写价格与购买态）；非空白时再按 8.1 类别和对应开关放行。
- **应用层 DRM（6.1 #14）**：`productId` 非空白按类别判定（大图标探测对象无 `productId`，保持真实 DRM 结果）；`productId` 为空白且类别为 `STANDARD`（本地导入主题）时，在 `allow_third_party_themes` 开启下注入 `DRM_SUCCESS`。

大图标任务执行期间，`before` 压入线程任务栈、`after` 无条件出栈，确保异常路径不残留。

### 8.3 DRM 处理与瞬时窗口（`ScopedHookWindow`）

- **真实枚举获取**：所有注入的 `DRM_SUCCESS` 均从被 Hook 方法的真实 `returnType.getField("DRM_SUCCESS")` 反射取得，不自带 `miui.drm` 存根类。
- **每进程安装、按线程授权**：`validateTheme` 会递归校验主题子目录。窗口机制通过进程级引用计数 + `ThreadLocal` 帧栈运行：
  - 进入 `validateTheme` 时按路径类别判定是否租借；引用计数由 0→1 时动态挂载 6.2 #4 全部目标（若中途失败，逆序回滚已挂项并降级为未租借帧）；
  - 无论是否租借，每次进入都压入一帧；窗口内 `isLegal` 等回调仅认当前线程栈顶的已租借帧，因此递归进入子目录若类别切换为关闭态，内层未租借帧自动放行真实 DRM；
  - 退出时按身份弹栈（重复退出幂等，异常路径同样执行），引用计数归零后立即逆序卸载全部窗口 Hook。系统其余时间 DRM 完全真实运行。

### 8.4 混淆对抗（`DexIndex` + `HostDiscovery`）

- `DexIndex` 为纯 Kotlin 只读 DEX 解析器，解析 string / type / proto / field / method / class 表，遍历匹配包前缀的方法字节码并提取 `const-string`（`0x1a`）与 `const-string/jumbo`（`0x1b`）引用的字符串常量（含完整 Dalvik 指令宽度表、switch/fill-array payload 跳过与边界校验）。
- `HostDiscovery` 负责两类目标的特征判定、APK 指纹计算与缓存编解码：
  - **DRM 业务方法**：非静态、类前缀 `Lcom/android/thememanager/controller/online/`、返回 `Lmiui/drm/DrmManager$DrmResult;`、单参 `Resource`、字符串含 `"check rights isLegal:"` 前缀或同时含 `theme`、`ThemeManagerTag`、`/system`；
  - **大图标应用任务**：非静态、参数 `[Ljava/lang/Void;`，字符串同时含 `apply failed`、`/data/system/theme/large_icons/`、`default_large_icon_product_id`，且运行时类持有 `Resource` 非静态字段。
- 扫描覆盖主 APK 与全部 split APK，以所有 dex 条目的 `名称:CRC:大小` 生成指纹缓存在宿主 `SharedPreferences`（`miui_theme_extension_dex`）中。仅两类目标均成功挂载时写入缓存；单个 dex 解析异常时跳过并继续扫描其余 dex。

### 8.5 大图标授权占位文件与归属管理（`OwnedRightsFiles`）

大图标任务方法执行前（6.1 #15 before）：
1. 读取任务持有的 `Resource.getProductId()`，经 `ResourcePolicy.safeProductId` 校验（非空、长度 ≤180、不含 `/`、`\`、控制字符，非 `.`/`..`）并二次校验规范路径未逃逸出目标目录；
2. 在宿主外部文件目录 `MIUI/theme/.data/rights/theme/` 下创建空文件 `<productId>-largeicons.mra`（已存在则跳过）；
3. **归属日志**：在宿主私有目录 `filesDir/.miui-theme-extension-rights` 维护归属记录（进程锁 + 文件锁 + Properties + 临时文件 + `fsync` + 原子重命名），登记本模块新建文件的规范路径与时间戳；写日志失败时回滚删除刚创建的空文件。关闭 `unlock_large_icons` 时，只删除日志中归属本模块、仍为空且时间戳未变的文件，绝不误删宿主原有或已写入真实授权数据的文件。

### 8.6 配置跨进程同步（`system_server` 配置桥）

配置以 `system_server` 为唯一权威源，模块进程不再对外暴露任何 Provider 或 Receiver，彻底避免开机自启与后台拉起：

- **持久化（`ConfigFileStore`）**：`/data/system/miui_theme_extension/config.properties`（目录 `0700`、文件 `0600`，属主 `system:system`，SELinux `u:object_r:system_data_file:s0`），处于设备加密分区，开机即同步可读；写入采用临时文件 + `fsync` + 原子替换，读取失败或文件不存在时回退默认配置（`master_enabled = false`，fail-closed）。
- **桥接协议（`ConfigBridgeContract` + `SystemConfigBridge`）**：通过 `ContentResolver.call(Uri.parse("content://settings"), METHOD, action, extras)` 通信，由挂载在 `SettingsProvider.call(String, String, Bundle)` 上的 Hook 拦截。鉴权先取 `Binder.getCallingUid()`，再在 `Binder.clearCallingIdentity()` 作用域内调用 `PackageManager.getPackagesForUid`：
  - `get` / `subscribe`：仅允许 `me.purainity.miuithemeextension` 与三个应用宿主；
  - `set`：仅允许 `me.purainity.miuithemeextension`；
  - **未授权调用方与非本模块 `method` 一律直接放行原 `SettingsProvider.call`**，不抛自定义异常、不泄露模块存在。
- **实时推送与前台兜底（`HostConfigClient`）**：应用宿主连接 `Context` 后调用 `subscribe` 传入轻量 `Binder` 回调（无 AIDL，经 `Parcel` 传输 `revision` 与开关值）；`system_server` 登记回调并绑定 `linkToDeath` 自动清理已退出进程。`MainActivity` 调 `set` 写入后，`system_server` 同步更新内存并落盘，随后在后台线程以 `IBinder.FLAG_ONEWAY` 异步推送给所有存活宿主。应用宿主在 `Activity.onResume` 时轻查一次 `get` 兜底，该请求只发往 `system_server`，绝不唤醒模块进程。
- **UI 侧与升级迁移（`ConfigStore`）**：UI 维护本地 `SharedPreferences` 副本用于未激活态与旧版迁移。打开 `MainActivity` 时执行 `syncOnOpen()`：若 `system_server` 桥可达且服务端 `revision == 0` 而本地 `revision > 0`，自动将本地配置推送至 `system_server`；否则以 `system_server` 快照为准同步到本地。

### 8.7 已改写对象的回滚（`ReversibleMutationJournal` + `WidgetBadgeVisibility`）

- **主题壁纸内存对象回滚**：主题壁纸会复用详情页对象与 feed 卡片模型。`toResource()`（#5）与大图标 feed（#18–#19）改写前均通过 `ReversibleMutationJournal` 按对象身份弱引用记录**首次**原值（读取 `Resource` 原值时经 `ThreadLocal` 旁路开关避免读到 Hook 假值）。配置变更后，若某对象所属类别的开关已关闭，立即还原原值并移除记录。
- **智能助理角标可见性重放**：普通小组件角标（6.3 #13）经 `WidgetBadgeVisibility` 以弱引用记录每个角标 `ImageView` 最近一次由宿主请求的可见性。当 `hide_widget_pay_badges` 生效状态切换时，切回主线程向仍存活的视图重放最近请求（开启时隐藏原本 `VISIBLE` 的角标，关闭时恢复宿主原状）；套装卡片（#12）仍随列表重新绑定刷新。

### 8.8 激活自检与系统框架连通性

- `XposedEntry` 在模块自身进程不 Hook 任何方法，直接通过 `param.classLoader` 反射调用 `ModuleStatus.markActive()` 和 `ModuleStatus.reportXposedApi(version)`：
  - 必须走 `param.classLoader`：现代框架将模块类加载器与宿主应用类加载器隔离，直接赋值静态变量会导致类身份分裂；
  - `XposedBridge` 仅对模块类加载器可见，UI 进程无法直接反射该类，因此由入口读取 API 版本并经同一反射通道带回。
- UI 通过 `ConfigStore.syncOnOpen().bridgeReady` 判断 `system_server` 配置桥是否已挂载，区分“模块未激活”与“模块已激活但未勾选系统框架（`android`）或尚未重启”。

---

## 9. 兼容性边界

| 项 | 说明 |
| --- | --- |
| `android` 作用域必需 | 配置桥与框架层 DRM 窗口均运行在 `system_server`；未勾选“系统框架（`android`）”或未重启时配置桥不可用，所有宿主按 fail-closed 保持全关，主界面激活卡会给出明确提示 |
| `SettingsProvider` 挂点 | 通过 `ContentProvider.attachInfo` 定位 `authority == "settings"` 的具体类并挂公开方法 `call(String, String, Bundle)`，覆盖 Android 9–17（API 28–37）；若未来 ROM 改变 `SettingsProvider` 进程归属或签名，需针对性适配 |
| `validateTheme` 签名 | 同时匹配新版四参 `(Context, String, String, Map) -> void` 与旧版三参 `(Context, String, String) -> boolean`；均未命中时功能组输出警告，不影响主题壁纸进程内的 6.1 #14 |
| DEX 扫描缓存 | 仅当 DRM 与大图标任务两类均成功挂载才写缓存；半命中时每次冷启动会重扫，仅影响启动耗时，不影响正确性 |
| 重载范围 | `isCanDirectAddMaMl` 精确匹配 `(int)`，`isSupportAd` 匹配单参 `Context` / `File`；宿主后续若增加新重载须核对语义后补充 |
| 开关生效时机 | 主题壁纸缓存对象回滚、大图标占位文件清理、智能助理已跟踪普通角标重放均在开关切换时即时触发；套装卡片及其他已渲染视图需刷新或重新进入页面 |
| 普通小组件角标资源名 | 依赖智能助理资源 ID 名称 `iv_pay_logo` 与 `iv_pay_logo_with_add`；未来宿主若改名需更新名称列表，套装卡片（#12）不受影响 |

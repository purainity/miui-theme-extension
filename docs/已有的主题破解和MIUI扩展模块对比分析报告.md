# 既有主题破解与 MIUI 扩展模块对比分析报告

本报告对 10 个既有 MIUI 主题相关 Xposed 模块进行逆向拆解与横向对比，作为自研方案的技术背景参考。

| # | 模块名称 | 包名 | 版本 |
| --- | --- | --- | --- |
| 1–6 | Miui 主题破解 | `com.yuk.fuckMiuiThemeManager` | 1.1 / 1.2 / 1.3 / 1.4 / 1.7-final / 1.8.0-for 0.07 |
| 7 | HyperOS 主题破解 | `com.fuck.HyperOSTheme` | 1.0 |
| 8–9 | PersonalizeHyperTheme | `com.tangjin.personalizehyper.theme` | 2.0.0 / 2.0.1 |
| 10 | MIUI 扩展 | `com.miui.android.t` | 1.1 |

---

## 1. 代码谱系总览

10 个样本实际归属于 4 条独立代码线：

| 代码线 | 样本 | 识别依据 |
| --- | --- | --- |
| **A. yuk 原版** | v1.1 → v1.8.0（6 个版本） | 包名 `com.yuk.fuckMiuiThemeManager`，日志标签 `FuckThemeManager`，Kotlin 编写 |
| **B. yuk 换皮** | HyperOS 主题破解 1.0 | 与 yuk v1.8.0 逻辑完全同源（同为 85 个类、相同 DexKit 查询串、沿用 `FuckThemeManager` 日志标签），仅改包名重签 |
| **C. yuk 深度增强** | PersonalizeHyperTheme 2.0.0 / 2.0.1 | 沿用 yuk 的 Hook 目标、日志标签与大图标占位文件机制，新增副屏兼容、日志 UI 与现代 API 迁移 |
| **D. 独立旁支** | MIUI 扩展 1.1 | `com.miui.android.t`，Java 编写，7 个 `xposed_init` 入口，功能涵盖主题破解之外的系统增强 |

签名证书脉络同样印证上述谱系：yuk 1.1–1.2（`feac90b9`）→ 1.3–1.4（`a997df35`）→ 1.7–1.8（`be9f8629`）；换皮版（`492682f8`）；PersonalizeHyperTheme 两版共用（`a40da80a`）；MIUI 扩展（`6c1dba06`）。

---

## 2. yuk 家族演化史

yuk 系列是这批模块的主干，其演化轨迹基本对应小米主题壁纸的混淆与防护升级过程。

### 2.1 v1.1（19 个类）：直连 Hook 阶段

适配主题壁纸 4.0.x，业务类尚未混淆，直接按名 Hook，分为两层：

- **框架层（`initZygote` 全局 DRM Hook）**：内置 `miui.drm.DrmManager` 编译期存根类，借父类加载器委托 Hook boot classpath 中的真实框架类：

| 目标方法 | 方式 | 注入结果 |
| --- | --- | --- |
| `isLegal()` | `MethodReplacement` | `DRM_SUCCESS` |
| `isPermanentRights()` | `MethodReplacement` | `true` |
| `isRightsFileLegal()` | `MethodReplacement` | `true` |
| `isSupportAd()` | `MethodReplacement` | `false` |
| `setSupportAd(Context, boolean)` | before 改参 `args[1] = false` | 原方法仍执行，参数改为 `false` |

- **业务层（`handleLoadPackage` 仅 `com.android.thememanager`）**：

| 类与方法 | 行为 |
| --- | --- |
| `Resource.isAuthorizedResource()` / `isProductBought()` | before `setResult(true)` |
| `Resource.setProductBought(boolean)` | before `args[0] = true` |
| `Resource.getProductPrice()` / `setProductPrice(int)` | before 返回 `0` / 改参 `args[0] = 0` |
| `ResourceOnlineProperties` 对应 4 个方法 | 同上 |
| `OnlineResourceDetail.toResource()` | after 反射写 `thisObject` 字段：`productPrice = 0`、`bought = true` |

注意：`toResource()` 的 after 修改的是**详情对象本身**，此时本次返回的 `Resource` 已完成字段拷贝。

### 2.2 v1.2（20 个类）：新增去广告

新增 `AdInfoResponse.isAdValid(AdInfo)` → before `setResult(false)`；DRM 回调从 `MethodReplacement` 调整为等价的 before `setResult(...)`。

### 2.3 v1.3（24 个类）：Kotlin 重写与 UI 隐藏

整体用 Kotlin 重写，回调统一改为 after 风格（`Resource.isProductBought` 误注册了两个相同的 after 回调，并非 before+after 双保险）：
- 新增 `BaseAdViewHolder(View, RecommendListViewAdapter)` 构造器 after：将广告视图宽高置 0 并 `setVisibility(GONE)`；
- 新增 `DiscountPriceView.f(int)` after：反射取 `TextView` 字段 `b` 直接 `setText("免费")`；
- `toResource()` after 新增写入 `originPrice = 0`，开始使用 `findClassIfExists` 容错；
- 缺陷：`setProductBought` / `setProductPrice` 的改参被放进 after，原方法已执行完毕，实际无效。

### 2.4 v1.4（24 个类）：广告处理收窄

v1.3 直接 Hook `BaseAdViewHolder` 会误伤正常条目。v1.4 收窄至 3 个具体广告 ViewHolder 构造器：`PureAdBannerViewHolder`、`SelfFontItemAdViewHolder`、`SelfRingtoneItemAdViewHolder`。

### 2.5 v1.7-final（106 个类）：适配 4.2.x 混淆时代

引入 **EZXHelper** 与 **DexKit**，放弃 `initZygote` 常驻 Hook，改为按包名分发的 **4 宿主架构**（`thememanager`、`personalassistant`、`miui.home`、`android`）。

- **`android`（`system_server`）——瞬时 DRM Hook**：在 `ThemeReceiver.validateTheme` 的 before 动态 `hookAllMethods(DrmManager.isLegal)` 注入 `DRM_SUCCESS`，将 Unhook 列表存入共享 `ObjectRef`，在 after 逐个 `unhook()`。相比全局常驻 Hook 大幅缩小了影响面，但缺乏线程隔离与重入保护，并发校验时前后调用会互相踩踏。
- **`com.android.thememanager`**：
  - `OnlineResourceDetail.toResource` 全重载 after 写详情对象 `bought = true`；
  - `DiscountPriceView` 改为按签名 `(int, int)void` 匹配，before 仅把 `args[1]` 归零；
  - `MamlutilKt.themeManagerSupportPaidWidget` after → `false`；
  - DexKit 字符串特征定位：`"DrmResult"` ← `{theme, ThemeManagerTag, /system}`（after 注入 `DRM_SUCCESS`）；`"LargeIcon"` ← `{apply failed, /data/system/theme/large_icons/, default_large_icon_product_id}`；
  - **大图标空 `.mra` 占位文件（v1.7 首创）**：遍历任务类字段找到 `Resource` 并取 `getProductId()`，在 `/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data/rights/theme/<productId>-largeicons.mra` 调用 `createNewFile()` 创建空文件。
- **`com.miui.personalassistant`（11 个 Hook）**：覆盖 `themeManagerSupportPaidWidget → false`、`isCanDirectAddMaMl → true`、`isCanDownload → true`、`isCanAutoDownloadMaMl → true`、`PickerDetailResponse` 与 `PickerDetailResponseWrapper` 的 `isPay → false` / `isBought → true`、`shouldCheckMamlBoughtState → false`、`isTargetPositionMamlPayAndDownloading → false`、`checkIsIndependentProcessWidgetForPosition → true`。
- **`com.miui.home`（2 个 Hook）**：`themeManagerSupportPaidWidget → false`、`MaMlPendingHostView.isCanAutoStartDownload → true`。
- **关键变更——移除 `Resource` / `ResourceOnlineProperties` 全局直连 Hook**：这两个类在 4.0.1.4 与 4.2.6.7 中均未混淆，移除是因为宿主在应用大图标前会构造一个没有 `productId` 的临时 `Resource` 探测环境（期望价格非零、购买态 `false`、DRM 非成功），全局强改任意一项都会直接导致 `apply failed`。

### 2.6 v1.8.0-for 0.07（85 个类）：适配 4.2.6.7

- EZXHelper 升级链式 finder，智能助理 11 个 Hook 简化为 `HookFactory.returnConstant`；
- DexKit 查询串扩充：`DrmResult` 增加 `"check rights isLegal:"`，`LargeIcon` 增加 `"largeicons"`、`"relativePackageList is empty"`；
- `toResource` after 仅写 `bought = true`；`.mra` 创建前增加父目录 `mkdirs()` 检查。

---

## 3. 换皮样本（`com.fuck.HyperOSTheme` 1.0）

与 yuk v1.8.0 核心 Hook 逻辑完全一致（85 个类、4 宿主分发、相同 DexKit 查询串、相同瞬时 Hook、相同 `FuckThemeManager` 日志标签），仅改动包名、签名证书（V1+V2）与 `minSdk 29 / targetSdk 34`，无实质新增逻辑。

---

## 4. PersonalizeHyperTheme 2.0.0 / 2.0.1

基于 yuk 1.8.0 改造并经 R8 混淆合并，补齐了副屏兼容与现代 API 迁移。

### 4.1 v2.0.0 要点

- **沿用大图标占位机制**：直接继承 yuk 1.7/1.8 的空 `.mra` 文件方案（空文件仅满足存在性检查，完整验签仍需配合应用层 DRM Hook）。
- **副屏（rear screen）兼容**：折叠屏外屏/背屏 MAML 组件需要真实 DRM 才能运行。`toResource` after 检测到 `category` 含 `"rear"` 时跳过 `bought = true` 并开启 60 秒真实 DRM 时间窗（`rearActiveUntil = now + 60000`）；应用层 DRM Hook 落在时间窗内时放行真实结果；智能助理的 `shouldCheckMamlBoughtState` / `isTargetPositionMamlPayAndDownloading` 扫描调用栈，命中 `"rearscreen"` 时放行原逻辑。
- **工程化功能**：新增 Compose 日志页、更新弹窗，以及依赖 root 执行 `am force-stop` 的重启宿主功能。

### 4.2 v2.0.1 现代化重构

- 迁移至 **libxposed API 102**（`Api102Entry extends XposedModule`，声明于 `META-INF/xposed/{java_init.list, module.prop, scope.list}`，`staticScope` 且显式关闭 `autoHotReload`）；
- 按 `onModuleLoaded` → `onPackageReady` / `onSystemServerStarting` 分发，Hook 改为 `HookBuilder.intercept(Chain)`；
- `toResource` after 改为沿继承链手动查找 `category` / `bought` 字段，保留 `"rear"` 识别与 60 秒时间窗；
- 双 ABI 打包 `libdexkit.so`，Compose 同时引入 `libandroidx.graphics.path.so`。

---

## 5. MIUI 扩展 1.1（`com.miui.android.t`）

独立 Java 项目，在 `xposed_init` 中并列注册 7 个入口类，新旧两代 Hook 类（`ThemeHook` / `Theme13Hook`、`PersonalassistantHook` / `Personalassistant13Hook`）同时尝试加载，缺失则静默跳过。

- **`ThemeHook`（旧版）**：`OnlineResourceDetailPresenter.m` 在 4.0.1.4 与 4.2.6.7 中均不存在、未生效；`AdInfoResponse.isAdValid → false` 与 `AdInfo.isVideoAd → false` 有效。
- **`Theme13Hook`（购买态反向策略）**：

| 方法 | MIUI 扩展 | yuk 系列 |
| --- | --- | --- |
| `Resource.isAuthorizedResource` | before `false` | before `true` |
| `Resource.isProductBought` | before `false` | before `true` |
| `OnlineResourceDetail.toResource` after | `bought = true` | `bought = true` |

宿主源码中 `Resource.isAuthorizedResource()` 直接委托给 `isProductBought()`；MIUI 扩展采用“Resource 侧伪装未购、详情侧标记已购”的组合路径，与 yuk 的“全程伪装已购”殊途同归。

- **`PersonalassistantHook` / `Personalassistant13Hook`**：含 `themeManagerSupportPaidWidget → false`、独有的 `SuitEntity.isShowPayLogo() → false`（隐藏套装付费角标）、与 yuk 相同的 10 个小组件业务 Hook，以及 3 个仅打日志的观测回调（`startMaMlDownload`、`mamlDownloading`、`transToMaMlEditor`）。
- **`MiHomeContentHook`**：桌面进程 `themeManagerSupportPaidWidget → false`。
- **`MulitiWindowsHook`（`android` 进程系统增强）**：`MiuiFreeFormManagerService.shouldStopStartFreeform → false`、`MiuiMultiWindowUtils.multiFreeFormSupported → true`、`MiuiFreeFormStackDisplayStrategy.getMaxMiuiFreeFormStackCount`（及 `ForFlashBack` 等变体）→ `0x100`（小窗上限 256）。
- **`BaseResHook`（`XResources` 资源注入）**：向 `com.miui.home`、`com.android.systemui`、`miui.systemui.plugin` 注入自定义 drawable 资源。

---

## 6. 实现教训与常见陷阱

1. **`toResource` 的 after 写 `thisObject` 无法改变当次返回的 `Resource`**：after 执行时返回值已完成字段拷贝，修改当次结果必须同时处理 `param.result`，并配合 `productId` 门控避开大图标探测。
2. **大图标探测是全局数据 Hook 的头号雷区**：宿主应用大图标前会构造无 `productId` 的临时 `Resource` 校验价格非零、购买态 `false`、DRM 非成功，盲改任意一项都会触发 `apply failed`。对无 `productId` 对象放行是叠加全局数据 Hook 与大图标解锁的前提。
3. **空 `.mra` 文件不能替代 DRM Hook**：空文件仅通过存在性检查（及应用层 SHA-1 空文件哈希分支），框架层真实校验仍依赖 XML 解析与 RSA 验签，应用层与框架层 DRM 必须成套处理。
4. **改参数只能在 before 中执行**：v1.3 在 after 中修改 `setProductBought` / `setProductPrice` 的 `args` 属于无效操作。
5. **瞬时 Hook 必须做并发与重入保护**：`validateTheme` 可能递归或并发执行，共享单个 `ObjectRef` 会导致提前卸载；正确做法是进程级引用计数 + 线程级帧栈隔离。
6. **匹配稳定性排序：特征 > 签名 > 方法名**：`DiscountPriceView` 入口从 4.0 的 `toq` 变为 4.2 的 `setPrice`，但 `public (int, int)void` 签名保持不变；进入宿主自带“免费”展示分支需**原价与现价同时归零**（仅清 `args[1]` 不彻底）。

---

## 7. 横向对比与总结

| 维度 | yuk 1.1–1.4 | yuk 1.7 / 1.8 | 换皮版 1.0 | PHT 2.0.0 | PHT 2.0.1 | MIUI 扩展 1.1 |
| --- | --- | --- | --- | --- | --- | --- |
| 目标进程 | thememanager | thememanager、personalassistant、home、android | 同左 | 同左 | 同左 | thememanager、personalassistant、home、systemui、android |
| 语言 / API | Kotlin / legacy | Kotlin / EZXHelper + DexKit / legacy | 同左 | 同左 + Compose UI | Kotlin / libxposed API 102 | Java / legacy |
| DRM 处理 | `initZygote` 全局常驻 | `validateTheme` 瞬时 Hook + DexKit DRM + 空 `.mra` | 同左 | 同左 + 副屏 60 秒窗口 | 同左（Chain 拦截器） | 无 DRM Hook |
| 抗混淆 | 无（按名直连） | DexKit 字符串定位 | 同左 | 同左 | 同左 | 无（硬编码混淆名 `m`） |
| 购买态策略 | 伪装已购 + 价格归零 | 详情 `bought = true` | 同左 | 详情 `bought = true`（副屏跳过） | 同左 | Resource 伪装未购 + 详情 `bought = true` |
| 副屏兼容 | 无 | 无 | 无 | 调用栈 + `category` + 60 秒窗口 | 同左（沿类层级查找字段） | 无 |
| 去广告 | `isAdValid`（1.2+）、视图隐藏（1.3+） | 无（已移除） | 无 | 无 | 无 | `isAdValid` + `isVideoAd` |
| 特色能力 | — | MAML 小组件 + 大图标 | 无新增 | Compose 日志、更新弹窗、root 重启 | 现代 API 声明、热重载避坑、双 ABI so | 256 小窗上限、套装角标隐藏、资源注入 |

整体而言，这 10 个模块都围绕“购买态 / 价格 / DRM 校验”三层判断展开，映射了四年间对抗小米混淆与校验加固的演进路径：yuk v1.1–1.4 是未混淆时期的全局直连方案；yuk v1.7–1.8 引入特征定位、瞬时 DRM 窗口与空 `.mra` 占位，并收窄打击面以兼容大图标探测；换皮版 1.0 为同源重打包；PersonalizeHyperTheme 补齐副屏真实 DRM 窗口并迁移至 libxposed 102；MIUI 扩展 1.1 则走出“Resource 侧反向伪装 + 详情侧标记已购”的独立路径，并附带角标隐藏、多窗与资源注入。

对于自研模块，最具指导意义的结论有三点：窄打击面与特征定位决定跨版本存活率，瞬时窗口与探测保护决定多功能叠加时的稳定性，按层拆分职责则能让主题、大图标与小组件互不牵制。

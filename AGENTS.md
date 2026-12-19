# AGENTS.md

## 项目定位

MIUI 主题扩展是一个面向 MIUI 12–14 及更新 MIUI 版本的 Xposed 模块（LSPosed）与配置 UI，单 APK、单模块 `:app`，包名 `me.purainity.miuithemeextension`。

技术栈采用纯 Kotlin：UI 基于 XML Views + ViewBinding + Material Design 3，业务 Hook 基于 legacy Xposed API（`de.robv.android.xposed.*`，compileOnly 引入）。

所有具体设计（配置同步架构、Hook 点明细、开关语义、资源分类、核心机制与兼容边界）均以 `docs/MIUI主题扩展开发文档.md` 为准。改动架构、Hook 点、开关或 UI 前先核对相关章节，修改代码后必须同步更新文档。`docs/已有的主题破解和MIUI扩展模块对比分析报告.md` 为既有模块背景研究文档。

## 常用命令

```bash
./gradlew assembleDebug         # Debug 构建
./gradlew assembleRelease       # Release 构建（需配置下方签名属性）
./gradlew testDebugUnitTest     # JVM 单元测试
./gradlew testDebugUnitTest --tests "me.purainity.miuithemeextension.ModuleConfigTest"
./gradlew connectedAndroidTest  # Instrumented 测试（需连接设备或模拟器）
./gradlew lint                  # 静态检查
```

Release 签名通过 Gradle 属性注入（仓库不含 keystore）：`ANDROID_RELEASE_KEYSTORE_FILE`、`ANDROID_RELEASE_KEYSTORE_PASSWORD`、`ANDROID_RELEASE_KEY_ALIAS`、`ANDROID_RELEASE_KEY_PASSWORD`，四项齐备时生效。

## 项目结构

```
miui-theme-extension/
├── app/src/
│   ├── main/
│   │   ├── java/me/purainity/miuithemeextension/
│   │   │   ├── MainActivity.kt                       # 配置首页：激活与框架桥状态、开关列表、环境信息
│   │   │   ├── AboutActivity.kt                      # 关于页
│   │   │   ├── ModuleApplication.kt                  # Application（动态取色）与 ModuleStatus
│   │   │   ├── config/
│   │   │   │   ├── ModuleConfig.kt                   # 开关定义、联动策略与 ResourcePolicy
│   │   │   │   ├── ConfigBridgeContract.kt           # SettingsProvider 配置桥协议、编解码与鉴权
│   │   │   │   ├── ConfigFileStore.kt                # system_server 私有配置文件原子读写
│   │   │   │   └── ConfigStore.kt                    # UI 侧本地备份与配置桥同步客户端
│   │   │   ├── dex/
│   │   │   │   ├── DexIndex.kt                       # 纯 Kotlin 只读 DEX 二进制解析器
│   │   │   │   └── HostDiscovery.kt                  # 主题壁纸混淆目标的特征匹配与指纹缓存
│   │   │   ├── hook/
│   │   │   │   ├── XposedEntry.kt                    # Xposed 入口，按宿主进程分发
│   │   │   │   ├── core/                             # 通用 Hook 基础设施
│   │   │   │   │   ├── DiagnosticLog.kt              # Xposed 诊断日志与异常去重
│   │   │   │   │   ├── HookSupport.kt                # Hook 装配、反射工具与异常隔离
│   │   │   │   │   ├── HostConfigClient.kt           # 应用宿主配置客户端与实时推送回调
│   │   │   │   │   ├── ScopedHookWindow.kt           # 按线程授权的 DRM 瞬时窗口
│   │   │   │   │   ├── ReversibleMutationJournal.kt  # 已改写宿主对象的原值回滚日志
│   │   │   │   │   └── WeakIdentityMap.kt            # 基于对象身份的弱引用映射
│   │   │   │   ├── system/                           # android (system_server) 宿主
│   │   │   │   │   ├── SystemConfigBridge.kt         # system_server 配置中心与 SettingsProvider 桥
│   │   │   │   │   └── SystemHooks.kt                # 框架层 DRM 瞬时窗口与广告开关
│   │   │   │   ├── theme/                            # com.android.thememanager 宿主
│   │   │   │   │   ├── ThemeHooks.kt                 # 主题壁纸进程 Hook 总装配器
│   │   │   │   │   ├── ThemeResourceContext.kt       # 资源分类、标签、任务栈、探测保护与原值快照
│   │   │   │   │   ├── ThemeResourceHooks.kt         # 资源购买态/价格、clone、价格控件与超级壁纸
│   │   │   │   │   ├── ThemeAdHooks.kt               # 商店广告判定与推荐流广告卡片隐藏
│   │   │   │   │   ├── LargeIconFeedHooks.kt         # 大图标选择器与 feed 价格归零（含 FeedBinding）
│   │   │   │   │   ├── ThemeDrmHooks.kt              # 应用层 DRM 与大图标应用任务（DEX 扫描）
│   │   │   │   │   └── OwnedRightsFiles.kt           # 大图标空授权占位文件与归属管理
│   │   │   │   └── widget/                           # 智能助理与系统桌面宿主
│   │   │   │       ├── WidgetHooks.kt                # 小组件付费解锁与角标隐藏
│   │   │   │       └── WidgetBadgeVisibility.kt      # 普通小组件角标可见性拦截与重放
│   │   │   └── ui/
│   │   │       ├── EnvironmentInfo.kt                # 环境与宿主版本信息数据源
│   │   │       ├── EdgeToEdge.kt                     # edge-to-edge 与系统栏 inset
│   │   │       ├── IconHider.kt                      # 桌面图标隐藏（activity-alias）
│   │   │       └── OpenSourceProjects.kt             # 开源许可项目清单
│   │   ├── assets/xposed_init                        # 声明 Xposed 入口类名
│   │   ├── keepRules/rules.keep                      # Release R8 保留规则
│   │   └── res/                                      # XML 布局、Material Symbols 矢量图标、M3 主题
│   ├── test/                                         # JVM 单元测试（JUnit 4）
│   └── androidTest/                                  # Instrumented 冒烟测试
└── docs/
    ├── MIUI主题扩展开发文档.md                       # 权威设计与实现依据
    └── 已有的主题破解和MIUI扩展模块对比分析报告.md   # 既有模块背景研究
```

## 约束与红线

与 `docs/MIUI主题扩展开发文档.md` 第 2 节保持一致：

- UI 采用 XML Views + ViewBinding + Material Design 3 控件，不使用 DataBinding。
- 业务 Hook 只用 legacy Xposed API（`de.robv.android.xposed.*`），禁止引入 `libxposed`（任何形式，含 100/101/102 Hook API 与 Service Provider）。
- 禁止引入任何需要申请 root 权限的功能。
- 混淆对抗使用纯 Kotlin 只读 DEX 解析，不引入运行时特征检索库或携带 so 原生库的依赖。
- 配置跨进程同步走 `system_server` 配置桥（`SettingsProvider.call`），禁止使用 `XSharedPreferences` / New XSharedPreferences（NSP），禁止在模块自身导出 `ContentProvider` 或引入会导致模块开机自启、后台被拉起的组件。
- 界面图标统一选用 Google 官方 Material Symbols（`google/material-design-icons`）矢量原件，不手绘或编辑 `pathData`。
- 文案禁止出现“HyperOS”，一律表述为“MIUI”。
- 代码注释使用中文，宿主与功能称谓与开发文档一致（主题壁纸 / 智能助理 / 系统桌面 / system_server / 小组件）；Hook 点注释注明开发文档章节号（如 `6.1 #5`、`8.3`）。

## 版本与 Git

- 除非用户明确要求，不修改 `versionCode` 与 `versionName`。
- 完成修改后主动暂存本次实际改动的文件，使用显式路径（避免 `git add -A` / `git add .`）。
- 除非用户明确要求，不创建提交；`push`、`reset --hard`、`rebase`、删分支等操作须经用户明示。

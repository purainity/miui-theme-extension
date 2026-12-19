# MIUI 主题扩展

一个面向 MIUI 主题壁纸的 Xposed 增强模块，提供 MIUI 主题破解、第三方 mtz 主题应用、付费大图标与小组件解锁、付费标识隐藏及商店去广告能力。模块自带 Material Design 3 配置界面，单 APK 打包，基于 legacy Xposed API。

## 功能特性

| 功能 | 默认值 | 开启后的效果 |
| --- | --- | --- |
| 总开关 | 关 | 全部功能生效的前提 |
| 允许使用第三方主题 | 开 | 本地导入的 mtz 主题可正常应用，不会被系统还原 |
| 解锁付费主题资源 | 关 | 主题、字体、壁纸、锁屏、图标、息屏、铃声等资源可视为免费使用（含 DRM 授权层） |
| 隐藏主题付费标识 | 开 | 主题与字体卡片上的价格显示为免费 |
| 解锁付费大图标 | 关 | 付费大图标可下载应用，推荐流价格显示为免费 |
| 解锁付费小组件 | 关 | 智能助理、系统桌面与商店中的付费 MAML 小组件（含超级壁纸）可下载、可添加 |
| 隐藏小组件付费标识 | 开 | 小组件卡片不再显示付费标识 |
| 隐藏主题商店广告 | 开 | 广告判定失效、视频广告失效、广告卡片不占位 |
| 隐藏模块桌面图标 | 关 | 隐藏桌面启动图标，仍可从 LSPosed 打开设置 |

- **开关联动**：“解锁付费主题资源”从属于“允许使用第三方主题”，“隐藏主题付费标识”从属于“解锁付费主题资源”，“隐藏小组件付费标识”从属于“解锁付费小组件”。依赖关闭时子开关整行禁用并保留原有存储值，重新开启上级开关时不自动改写。
- **总开关门控**：初装默认关闭，开启后各项开关才可交互并生效。
- **大图标不设独立角标开关**：推荐流卡片价格直读数据模型字段，由“解锁付费大图标”在数据层统一归零。
- **即时生效**：首次启用重启手机后，开关变更即时推送至运行中的宿主进程；个别已渲染页面刷新或重新进入即可更新。

## 运行环境

- Android 9 及以上的小米设备
- MIUI 12–14 或更新的 MIUI 版本
- [LSPosed](https://github.com/LSPosed/LSPosed)（基于 legacy Xposed API，`xposedminversion=82`，兼容官方 1.x / 2.x 及 Vector 分支）

## 使用说明

1. 前往 [Releases](https://github.com/purainity/miui-theme-extension/releases) 下载最新 APK 并安装，在 LSPosed 中启用本模块。
2. 勾选推荐作用域：**系统框架（`android`）、主题壁纸、智能助理、系统桌面**四项。
3. 重启手机（首次启用必须重启）。
4. 打开模块，确认顶部状态卡显示“模块已激活”；若提示“系统框架未就绪”，请核对是否已勾选 `android` 作用域并重启。
5. 开启总开关并按需启用各分组功能。
6. 切回宿主应用即可生效；关闭对应开关时，已改写的内存对象与角标会自动还原。

## 核心机制

- **四宿主按责分发**：分别在主题壁纸（购买态、价格、DRM、大图标、广告）、智能助理与系统桌面（小组件解锁与角标）以及 `system_server`（配置中心与框架层 DRM 瞬时窗口）安装 Hook。
- **零自启、零后台拉起的 `system_server` 配置桥**：模块自身不导出 `ContentProvider`，不使用 `XSharedPreferences` / NSP，也不注册系统服务。配置保存在 `system_server` 私有目录，通过 Hook `SettingsProvider.call` 仅向模块自身与三个应用宿主提供受鉴权的读写及 `IBinder` 实时推送；未打开设置页时模块进程不会在后台驻留。
- **DRM 瞬时窗口**：仅在 `validateTheme` 主题校验期间按路径类别动态挂载并按线程授权放行，窗口外系统 DRM 维持真实校验。
- **探测保护**：宿主应用大图标前会构造无 `productId` 的临时对象探测环境，数据层对此类对象一律放行原逻辑，避免触发 `apply failed`。
- **混淆对抗**：自研纯 Kotlin 只读 DEX 解析器按特征定位被混淆的 DRM 业务方法与大图标任务，结果按 APK 指纹缓存，不依赖任何原生 so 库。
- **对象回滚与授权归属**：被改写的详情对象、大图标推荐流模型与小组件角标可见性按对象身份记录原状，关闭开关立即还原；大图标空 `.mra` 占位文件经归属日志管理，关闭功能时只清理本模块新建且仍为空的文件。

完整设计、Hook 点明细、资源分类与兼容边界见 [docs/MIUI主题扩展开发文档.md](docs/MIUI主题扩展开发文档.md)；既有同类模块的逆向对比见 [docs/已有的主题破解和MIUI扩展模块对比分析报告.md](docs/已有的主题破解和MIUI扩展模块对比分析报告.md)。

## 构建与测试

```bash
./gradlew assembleDebug         # Debug APK
./gradlew assembleRelease       # Release APK（需配置下方签名属性）
./gradlew testDebugUnitTest     # JVM 单元测试
./gradlew connectedAndroidTest  # Instrumented 冒烟测试（需连接设备或模拟器）
./gradlew lint                  # 静态检查
```

Release 签名通过 Gradle 属性注入（如 `~/.gradle/gradle.properties`，仓库不含 keystore）：

```properties
ANDROID_RELEASE_KEYSTORE_FILE=/path/to/keystore
ANDROID_RELEASE_KEYSTORE_PASSWORD=******
ANDROID_RELEASE_KEY_ALIAS=******
ANDROID_RELEASE_KEY_PASSWORD=******
```

四项齐备时启用 v2 + v3 签名（Debug 构建同样复用）；未配置时 Release 产出未签名 APK。

## 致谢

- **[PersonalizeHyperTheme](https://github.com/tangjin2580/PersonalizeHyperTheme) / [FuckMiuiThemeManager](https://github.com/tangjin2580/FuckMiuiThemeManager)**（tangjin）
- **Miui 主题破解**（`com.yuk.fuckMiuiThemeManager`，yuk、YuKongA、linqiqi）
- **MIUI 扩展**（`com.miui.android.t`）

## 许可证

本项目基于 [GPL-3.0](./LICENSE) 开源。

## 免责声明

本项目由 AI 生成，仅供个人学习与技术研究，请勿用于非法用途。使用本项目造成的任何后果由使用者自行承担，与作者无关。

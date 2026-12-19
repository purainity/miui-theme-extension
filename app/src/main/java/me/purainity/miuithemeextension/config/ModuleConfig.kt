package me.purainity.miuithemeextension.config

import java.util.Locale

/** 全部功能开关：key 用作持久化与跨进程传输键名，defaultValue 为初装默认值 */
enum class Setting(val key: String, val defaultValue: Boolean = false) {
    MASTER("master_enabled"),
    THIRD_THEME("allow_third_party_themes", true),
    RESOURCES("unlock_paid_resources"),
    PAID_BADGES("hide_paid_badges", true),
    LARGE_ICONS("unlock_large_icons"),
    WIDGETS("unlock_paid_widgets"),
    WIDGET_BADGES("hide_widget_pay_badges", true),
    ADS("hide_theme_ads", true),
    HIDE_ICON("hide_launcher_icon"),
}

/** 配置快照：version 为递增修订号，values 为各开关原始存储值 */
data class ModuleConfig(
    val version: Long = 0L,
    val values: Map<Setting, Boolean> = emptyMap(),
) {
    operator fun get(setting: Setting): Boolean = values[setting] ?: setting.defaultValue

    /** 生效判定：总开关之下叠加从属关系 */
    fun enabled(setting: Setting): Boolean = this[Setting.MASTER] && when (setting) {
        Setting.RESOURCES -> this[setting] && this[Setting.THIRD_THEME]
        Setting.PAID_BADGES -> this[setting] && this[Setting.RESOURCES] && this[Setting.THIRD_THEME]
        Setting.WIDGET_BADGES -> this[setting] && this[Setting.WIDGETS]
        else -> this[setting]
    }

    /** UI 交互判定：依赖的上级开关关闭时禁用子开关 */
    fun interactive(setting: Setting): Boolean = setting == Setting.MASTER ||
        (this[Setting.MASTER] && when (setting) {
            Setting.RESOURCES -> this[Setting.THIRD_THEME]
            Setting.PAID_BADGES -> this[Setting.RESOURCES] && this[Setting.THIRD_THEME]
            Setting.WIDGET_BADGES -> this[Setting.WIDGETS]
            else -> true
        })

    fun withValue(setting: Setting, value: Boolean, nextVersion: Long = version + 1L): ModuleConfig =
        ModuleConfig(
            version = nextVersion,
            values = Setting.entries.associateWith { if (it == setting) value else this[it] },
        )
}

/** 资源类别：普通资源、大图标、MAML（小组件与超级壁纸）及未知（永不改写） */
enum class ResourceKind { STANDARD, LARGE_ICON, MAML, UNSUPPORTED }

/** 资源分类与数据层放行策略 */
object ResourcePolicy {
    private val largeIconTokens = setOf("largeicon", "large_icon")
    private val mamlTokens = setOf("maml", "widget", "spwallpaper", "splockscreen", "spaod", "superwallpaper")
    private val standardTokens = setOf(
        "theme", "font", "wallpaper", "lockscreen", "lockstyle", "icons", "icon",
        "hybrid", "aod", "ringtone", "notification", "alarm", "bootaudio", "audioeffect",
    )

    /** 按小写子串有序匹配判定类别：大图标 → MAML → 普通资源 → 未知 */
    fun kind(category: String): ResourceKind {
        val value = category.lowercase(Locale.ROOT)
        return when {
            largeIconTokens.any { value.contains(it) } -> ResourceKind.LARGE_ICON
            mamlTokens.any { value.contains(it) } -> ResourceKind.MAML
            standardTokens.any { value.contains(it) } -> ResourceKind.STANDARD
            else -> ResourceKind.UNSUPPORTED
        }
    }

    /** 数据层注入判定：无有效 productId 一律放行原逻辑（探测保护），否则按类别开关判定 */
    fun allows(config: ModuleConfig, productId: String?, kind: ResourceKind): Boolean =
        !productId.isNullOrBlank() && when (kind) {
            ResourceKind.STANDARD -> config.enabled(Setting.RESOURCES)
            ResourceKind.LARGE_ICON -> config.enabled(Setting.LARGE_ICONS)
            ResourceKind.MAML -> config.enabled(Setting.WIDGETS)
            ResourceKind.UNSUPPORTED -> false
        }

    /** 商品 ID 安全校验：非空、长度 ≤180、不含路径分隔符与控制字符 */
    fun safeProductId(id: String): Boolean = id.isNotBlank() && id.length <= 180 &&
        id != "." && id != ".." && id.none { it == '/' || it == '\\' || it.isISOControl() }
}

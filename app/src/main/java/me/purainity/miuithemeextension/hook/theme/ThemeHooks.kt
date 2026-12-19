package me.purainity.miuithemeextension.hook.theme

import me.purainity.miuithemeextension.hook.core.Hooks
import me.purainity.miuithemeextension.hook.core.HostConfigClient
import me.purainity.miuithemeextension.hook.widget.WidgetHooks

/**
 * 主题壁纸（com.android.thememanager）Hook 总装配器（6.1）：
 * 按职责分别挂载资源数据层、付费标识、商店广告、大图标 feed、超级壁纸与 DEX 发现的 DRM/大图标任务，
 * 并在配置变更时联动清理占位文件与回滚已改写对象。
 */
class ThemeHooks(
    private val hooks: Hooks,
    private val client: HostConfigClient,
) {
    private val resources = ThemeResourceContext(hooks)
    private val resourceHooks = ThemeResourceHooks(hooks, resources)
    private val adHooks = ThemeAdHooks(hooks)
    private val feedHooks = LargeIconFeedHooks(hooks, resources)
    private val drmHooks = ThemeDrmHooks(hooks, resources)

    fun install(sourceApk: String?, splitApks: Array<out String>) {
        hooks.group("resources") { resourceHooks.installResources() }
        hooks.group("paid_badges") { resourceHooks.installPaidBadges() }
        hooks.group("ads") { adHooks.install() }
        hooks.group("large_icon_feed") { feedHooks.install() }
        hooks.group("maml", optional = true) { WidgetHooks.maml(hooks) }
        hooks.group("maml_wallpaper", optional = true) { resourceHooks.installSuperWallpaper() }

        val apkPaths = listOfNotNull(sourceApk) + splitApks
        client.onAttached += { context ->
            drmHooks.attachAndDiscover(context, apkPaths)
        }
        client.listeners += { config ->
            drmHooks.cleanupRightsIfDisabled()
            resources.restoreDisabled(config)
        }
    }
}

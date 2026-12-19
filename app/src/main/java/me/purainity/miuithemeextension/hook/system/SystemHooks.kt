package me.purainity.miuithemeextension.hook.system

import android.content.Context
import me.purainity.miuithemeextension.config.ResourceKind
import me.purainity.miuithemeextension.config.ResourcePolicy
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.hook.core.Hooks
import me.purainity.miuithemeextension.hook.core.ScopedHookWindow
import java.io.File

/** system_server 框架层 Hook（6.2）：装配配置桥、DRM 瞬时窗口与广告开关 */
class SystemHooks(
    private val hooks: Hooks,
    private val bridge: SystemConfigBridge,
) {
    // 按需租借的 DRM 瞬时窗口（8.3）：窗口外系统 DRM 完全真实运行
    private val window = ScopedHookWindow<ResourceKind>({ installDrmWindow() }) { error ->
        hooks.log.error("drm_window", "lease", error)
    }

    private fun enabled(kind: ResourceKind): Boolean = when (kind) {
        // 普通资源框架层放行由第三方主题开关承载，付费主题解锁从属于该开关
        ResourceKind.STANDARD -> hooks.config.enabled(Setting.THIRD_THEME)
        ResourceKind.LARGE_ICON -> hooks.config.enabled(Setting.LARGE_ICONS)
        ResourceKind.MAML -> hooks.config.enabled(Setting.WIDGETS)
        ResourceKind.UNSUPPORTED -> false
    }

    /** 按 /data/system/theme/ 下的目录段判定资源类别（8.1 路径版） */
    private fun contentKind(path: String): ResourceKind {
        if (!path.startsWith("/data/system/theme/")) return ResourceKind.UNSUPPORTED
        val parts = path.removePrefix("/data/system/theme/").split('/')
        if ("large_icons" in parts || "largeicons" in parts) return ResourceKind.LARGE_ICON
        if (parts.any { ResourcePolicy.kind(it) == ResourceKind.MAML }) return ResourceKind.MAML
        return ResourceKind.STANDARD
    }

    fun install() {
        hooks.log.info("DRM window: on_demand")
        hooks.group("config_bridge") {
            bridge.install(hooks)
        }
        hooks.group("theme_validation") {
            // 6.2 #3：精确匹配 validateTheme 的新版四参 void 与旧版三参 boolean 两种签名
            val targets = hooks.methods("miui.drm.ThemeReceiver") { method ->
                method.name == "validateTheme" && when (method.parameterTypes.size) {
                    4 -> method.returnType == Void.TYPE &&
                        method.parameterTypes[0] == Context::class.java &&
                        method.parameterTypes[1] == String::class.java &&
                        method.parameterTypes[2] == String::class.java &&
                        Map::class.java.isAssignableFrom(method.parameterTypes[3])
                    3 -> method.returnType == Boolean::class.javaPrimitiveType &&
                        method.parameterTypes[0] == Context::class.java &&
                        method.parameterTypes[1] == String::class.java &&
                        method.parameterTypes[2] == String::class.java
                    else -> false
                }
            }
            targets.forEach { method ->
                hooks.install(method, before = { param ->
                    val kind = contentKind(param.args[1] as? String ?: "")
                    param.setObjectExtra("mte.drm", window.enter(kind, enabled(kind)))
                }, after = { param ->
                    @Suppress("UNCHECKED_CAST")
                    val frame = param.getObjectExtra("mte.drm") as? ScopedHookWindow.Frame<ResourceKind>
                    if (frame != null) window.exit(frame)
                })
            }
        }
        hooks.group("ads") {
            // 6.2 #5–#6：关闭框架层免费主题广告变现支持
            hooks.constant(
                "miui.drm.DrmManager",
                "isSupportAd",
                false,
                Setting.ADS,
                signature = {
                    it.parameterTypes.size == 1 &&
                        (it.parameterTypes[0] == Context::class.java || it.parameterTypes[0] == File::class.java)
                },
            )
            hooks.methods("miui.drm.DrmManager") {
                it.name == "setSupportAd" &&
                    it.returnType == Void.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(Context::class.java, Boolean::class.javaPrimitiveType))
            }.forEach { method ->
                hooks.install(method, before = { param ->
                    if (hooks.config.enabled(Setting.ADS)) param.result = null
                })
            }
        }
    }

    /** 6.2 #4：窗口租借期间动态挂载 DrmManager 校验方法，中途失败逆序回滚（8.3） */
    private fun installDrmWindow(): List<() -> Unit> {
        val targets = hooks.methods("miui.drm.DrmManager") { method ->
            (method.name == "isLegal" && method.returnType.name == $$"miui.drm.DrmManager$DrmResult") ||
                (method.name in setOf("isPermanentRights", "isRightsFileLegal") &&
                    method.returnType == Boolean::class.javaPrimitiveType)
        }
        check(targets.isNotEmpty()) { "No DRM targets" }
        val undo = ArrayList<() -> Unit>()
        try {
            targets.forEach { method ->
                val result = if (method.returnType == Boolean::class.javaPrimitiveType) true else Hooks.drmSuccess(method)
                val unhook = hooks.install(method, before = { param ->
                    val current = window.current()
                    if (current != null && enabled(current)) param.result = result
                }) ?: error("DRM hook installation failed")
                undo += { unhook.unhook() }
            }
            return undo
        } catch (error: Exception) {
            undo.asReversed().forEach { remove ->
                try {
                    remove()
                } catch (cleanup: Exception) {
                    hooks.log.error("drm_window", "rollback", cleanup)
                }
            }
            throw error
        }
    }
}

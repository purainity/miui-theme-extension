package me.purainity.miuithemeextension.hook.theme

import android.content.Context
import androidx.core.content.edit
import me.purainity.miuithemeextension.config.ResourcePolicy
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.dex.DexIndex
import me.purainity.miuithemeextension.dex.HostDiscovery
import me.purainity.miuithemeextension.dex.HostDiscovery.DiscoveredMethod
import me.purainity.miuithemeextension.dex.HostDiscovery.TargetType
import me.purainity.miuithemeextension.hook.core.DiscoveryStats
import me.purainity.miuithemeextension.hook.core.Hooks
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 主题壁纸混淆目标的 DEX 发现与挂载（6.1 #14–#15、8.4、8.5）：
 * - 按 APK dex 指纹优先走缓存，未命中则全量只读扫描主 APK 与 split APK
 * - 定位应用层 DRM 业务方法（#14）与大图标应用任务（#15）
 * - 管理大图标空 `.mra` 授权占位文件及开关关闭时的清理
 */
internal class ThemeDrmHooks(
    private val hooks: Hooks,
    private val resources: ThemeResourceContext,
) {
    private var rights: OwnedRightsFiles? = null

    /** 宿主 Context 就绪后初始化授权文件目录并执行 DEX 发现 */
    fun attachAndDiscover(context: Context, apkPaths: List<String>) {
        context.getExternalFilesDir(null)?.let { externalRoot ->
            rights = OwnedRightsFiles(
                File(externalRoot, "MIUI/theme/.data/rights/theme"),
                File(context.filesDir, ".miui-theme-extension-rights"),
            )
        }
        discoverAndInstall(context, apkPaths)
    }

    /** 大图标开关关闭时清理归属本模块的空占位文件（8.5） */
    fun cleanupRightsIfDisabled() {
        if (!hooks.config.enabled(Setting.LARGE_ICONS)) {
            try {
                rights?.cleanup()
            } catch (error: Exception) {
                hooks.log.error("rights", "cleanup", error)
            }
        }
    }

    private fun discoverAndInstall(context: Context, apkPaths: List<String>) {
        val stats = DiscoveryStats()
        var phase = "fingerprint"
        try {
            val cache = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            val fingerprint = HostDiscovery.fingerprint(apkPaths)

            phase = "cache_read"
            val cachedLines = if (cache.getString(KEY_FINGERPRINT, null) == fingerprint) {
                cache.getStringSet(KEY_METHODS, null)
            } else {
                null
            }
            stats.source = if (cachedLines == null) "scan" else "cache"
            phase = if (cachedLines == null) "scan" else "cache_read"

            val discovered: List<DiscoveredMethod> = cachedLines?.let(HostDiscovery::decodeCache)
                ?: apkPaths.flatMapIndexed { index, path ->
                    DexIndex.scanApk(File(path), HostDiscovery.THEME_CLASS_PREFIX) { dex, error ->
                        stats.scanErrors++
                        hooks.log.error("dex/apk$index/$dex", "scan", error)
                    }.mapNotNull { method ->
                        HostDiscovery.classify(method)?.let { type -> DiscoveredMethod(type, method) }
                    }
                }

            val candidates = discovered.distinctBy { it.ref.owner + it.ref.name + it.ref.parameters }
            stats.drm.candidates = candidates.count { it.type == TargetType.DRM }
            stats.large.candidates = candidates.size - stats.drm.candidates

            phase = "resolve"
            candidates.forEach { (type, ref) ->
                val counts = if (type == TargetType.DRM) stats.drm else stats.large
                val clazz = hooks.find(ref.owner.removePrefix("L").removeSuffix(";").replace('/', '.')) ?: return@forEach
                val method = clazz.declaredMethods.firstOrNull { target ->
                    target.name == ref.name &&
                        !Modifier.isStatic(target.modifiers) &&
                        target.parameterTypes.map(Hooks::descriptor) == ref.parameters &&
                        Hooks.descriptor(target.returnType) == ref.returns
                } ?: return@forEach
                counts.resolved++
                when (type) {
                    TargetType.DRM -> if (installDrmHook(method)) counts.installed++
                    TargetType.LARGE_ICON -> {
                        if (Hooks.fields(clazz).any { it.type.name == ThemeResourceContext.RESOURCE && !Modifier.isStatic(it.modifiers) }) {
                            if (installLargeIconTaskHook(method)) counts.installed++
                        }
                    }
                }
            }

            // 仅两类目标均挂载成功时写入指纹缓存，防止半命中长期固化
            phase = "cache_write"
            if (cachedLines == null && stats.drm.installed > 0 && stats.large.installed > 0) {
                cache.edit {
                    putString(KEY_FINGERPRINT, fingerprint)
                    putStringSet(KEY_METHODS, HostDiscovery.encodeCache(discovered))
                }
            }
        } catch (error: Exception) {
            stats.failedPhase = phase
            hooks.log.error("dex_discovery", phase, error)
        }
        if (stats.hasIssues()) hooks.log.warn(stats.summary()) else hooks.log.info(stats.summary())
    }

    /** 6.1 #14：应用层 DRM 放行（有 productId 按类别放行；无 productId 的普通资源由第三方主题开关放行） */
    private fun installDrmHook(method: Method): Boolean {
        val success = Hooks.drmSuccess(method)
        return hooks.install(method, after = { param ->
            val resource = param.args.firstOrNull()
            if (!param.hasThrowable() && param.result != null &&
                (resources.allowsDataMutation(resource) || resources.allowsThirdPartyDrm(resource))
            ) {
                param.result = success
            }
        }) != null
    }

    /** 6.1 #15：大图标应用任务执行前压入任务栈并准备空 .mra 占位文件，结束后无条件出栈 */
    private fun installLargeIconTaskHook(method: Method): Boolean = hooks.install(method, before = { param ->
        val task = param.thisObject ?: return@install
        val resource = Hooks.fields(task.javaClass)
            .filter { it.type.name == ThemeResourceContext.RESOURCE && !Modifier.isStatic(it.modifiers) }
            .map { field -> field.isAccessible = true; field.get(task) }
            .firstOrNull { it != null }
            ?: return@install

        resources.pushLargeIconTask(resource)
        param.setObjectExtra("mte.task", resource)
        val productId = resources.productId(resource)
        if (productId != null && ResourcePolicy.safeProductId(productId) && hooks.config.enabled(Setting.LARGE_ICONS)) {
            rights?.prepare(productId) { hooks.config.enabled(Setting.LARGE_ICONS) }
        }
    }, after = { param ->
        val resource = param.getObjectExtra("mte.task")
        if (resource != null) resources.popLargeIconTask(resource)
    }) != null

    companion object {
        private const val CACHE_PREFS = "miui_theme_extension_dex"
        private const val KEY_FINGERPRINT = "fingerprint"
        private const val KEY_METHODS = "methods"
    }
}

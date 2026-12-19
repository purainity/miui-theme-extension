package me.purainity.miuithemeextension.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import me.purainity.miuithemeextension.BuildConfig
import me.purainity.miuithemeextension.config.ConfigBridgeContract
import me.purainity.miuithemeextension.hook.core.HookLog
import me.purainity.miuithemeextension.hook.core.Hooks
import me.purainity.miuithemeextension.hook.core.HostConfigClient
import me.purainity.miuithemeextension.hook.core.HostLog
import me.purainity.miuithemeextension.hook.system.SystemConfigBridge
import me.purainity.miuithemeextension.hook.system.SystemHooks
import me.purainity.miuithemeextension.hook.theme.ThemeHooks
import me.purainity.miuithemeextension.hook.widget.WidgetHooks

/** Legacy Xposed 模块入口，按宿主包名分发到各子模块（5.1） */
class XposedEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(param: XC_LoadPackage.LoadPackageParam) {
        val host = param.packageName
        val loader = param.classLoader ?: return

        if (host == ConfigBridgeContract.MODULE_PACKAGE) {
            markModuleActive(loader, HookLog.forHost(host))
            return
        }
        if (host !in ConfigBridgeContract.ALL_HOSTS) return

        val log = HookLog.forHost(host)
        log.info("Module loaded: version=${BuildConfig.VERSION_NAME} process=${param.processName}")

        if (host == ConfigBridgeContract.SYSTEM_HOST) {
            installSystemServer(loader, log)
            return
        }

        val client = HostConfigClient(log)
        val hooks = Hooks(loader, log) { client.config }
        try {
            hooks.group("config") {
                hookApplicationAttach(hooks, client)
                // 回到宿主前台时轻查 system_server 兜底，不会唤醒模块进程（8.6）
                hooks.install(Activity::class.java.getDeclaredMethod("onResume"), before = {
                    client.refreshAtForegroundBoundary()
                })
            }
            when (host) {
                "com.android.thememanager" -> ThemeHooks(hooks, client).install(
                    param.appInfo?.sourceDir,
                    param.appInfo?.splitSourceDirs.orEmpty(),
                )
                "com.miui.personalassistant" -> WidgetHooks.assistant(hooks, client)
                "com.miui.home" -> WidgetHooks.home(hooks)
            }
        } catch (error: Throwable) {
            log.error("entry", "install", error)
        } finally {
            hooks.reportGroups()
        }
    }

    private fun installSystemServer(loader: ClassLoader, log: HostLog) {
        val bridge = SystemConfigBridge(log)
        val hooks = Hooks(loader, log) { bridge.config }
        try {
            SystemHooks(hooks, bridge).install()
        } catch (error: Throwable) {
            log.error("entry", "install", error)
        } finally {
            hooks.reportGroups()
        }
    }

    /** 激活自检（8.8）：经应用 classLoader 反射写入激活标志与 Xposed API 版本，避免类加载器隔离分裂 */
    private fun markModuleActive(loader: ClassLoader, log: HostLog) {
        try {
            val status = Class.forName("me.purainity.miuithemeextension.ModuleStatus", false, loader)
            status.getDeclaredMethod("markActive").invoke(null)
            val version = try {
                XposedBridge.getXposedVersion()
            } catch (error: Throwable) {
                log.error("xposed_version", "activation", error)
                null
            }
            if (version != null) {
                status.getDeclaredMethod("reportXposedApi", Int::class.javaPrimitiveType).invoke(null, version)
            }
        } catch (error: Throwable) {
            log.error("activation", "activation", error)
        }
    }

    @SuppressLint("DiscouragedPrivateApi")
    private fun hookApplicationAttach(hooks: Hooks, client: HostConfigClient) {
        hooks.install(Application::class.java.getDeclaredMethod("attach", Context::class.java), after = { call ->
            if (!call.hasThrowable()) client.connect(call.args[0] as Context)
        })
    }
}

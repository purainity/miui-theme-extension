package me.purainity.miuithemeextension.hook.system

import android.content.ContentProvider
import android.content.Context
import android.content.pm.ProviderInfo
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import me.purainity.miuithemeextension.config.ConfigBridgeContract
import me.purainity.miuithemeextension.config.ConfigFileStore
import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.hook.core.Hooks
import me.purainity.miuithemeextension.hook.core.HostLog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * system_server 配置中心与跨进程桥（6.2 #1–#2、8.6）：
 * - 启动时直接同步读取 /data/system 私有文件，Direct Boot 阶段立即可用（fail-closed）
 * - 监听 ContentProvider.attachInfo 定位 SettingsProvider 后挂载其 call(String, String, Bundle)
 * - 校验调用方 UID：仅允许模块写、仅允许模块与三个应用宿主读/订阅，未授权调用静默放行原逻辑
 * - 写入落盘后以 ONEWAY Binder 异步推送给所有存活的应用宿主，并绑定 linkToDeath 自动清理
 */
class SystemConfigBridge(private val log: HostLog) {
    private val store = ConfigFileStore { log.error("config_store", "io", it) }
    private val writeLock = Any()
    private val settingsHooked = AtomicBoolean(false)
    private val subscribers = ConcurrentHashMap<IBinder, IBinder.DeathRecipient>()
    private val pushExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "MIUIThemeExtension-config-push").apply { isDaemon = true }
    }

    @Volatile
    var config: ModuleConfig = store.read()
        private set

    fun install(hooks: Hooks) {
        log.info("Config loaded: revision=${config.version}")
        // 6.2 #1：挂公开方法 ContentProvider.attachInfo，定位 settings authority 对应的具体类
        val attachInfo = ContentProvider::class.java.getDeclaredMethod(
            "attachInfo",
            Context::class.java,
            ProviderInfo::class.java,
        )
        hooks.install(attachInfo, after = { param ->
            if (param.hasThrowable()) return@install
            val info = param.args.getOrNull(1) as? ProviderInfo ?: return@install
            val authority = info.authority ?: return@install
            if (ConfigBridgeContract.SETTINGS_AUTHORITY !in authority.split(';')) return@install
            val provider = param.thisObject ?: return@install
            hookSettingsCall(hooks, provider.javaClass)
        })
    }

    private fun hookSettingsCall(hooks: Hooks, providerClass: Class<*>) {
        if (!settingsHooked.compareAndSet(false, true)) return
        val callMethod = try {
            providerClass.getMethod("call", String::class.java, String::class.java, Bundle::class.java)
        } catch (error: Exception) {
            settingsHooked.set(false)
            log.error("settings_bridge", "lookup", error)
            return
        }
        // 6.2 #2：拦截 SettingsProvider.call，非本模块 method 在首行直接放行
        val installed = hooks.install(callMethod, before = { param ->
            if (param.args.getOrNull(0) != ConfigBridgeContract.METHOD) return@install
            val provider = param.thisObject as? ContentProvider ?: return@install
            val context = provider.context ?: return@install
            val callers = resolveCallerPackages(context, Binder.getCallingUid())
            val action = param.args.getOrNull(1) as? String ?: return@install
            val extras = param.args.getOrNull(2) as? Bundle

            when (action) {
                ConfigBridgeContract.ACTION_GET -> {
                    if (!ConfigBridgeContract.canRead(callers)) return@install
                    param.result = ConfigBridgeContract.toBundle(config)
                }
                ConfigBridgeContract.ACTION_SUBSCRIBE -> {
                    if (!ConfigBridgeContract.canRead(callers)) return@install
                    extras?.getBinder(ConfigBridgeContract.KEY_CALLBACK)?.let(::registerSubscriber)
                    param.result = ConfigBridgeContract.toBundle(config)
                }
                ConfigBridgeContract.ACTION_SET -> {
                    if (!ConfigBridgeContract.canWrite(callers)) return@install
                    val incoming = ConfigBridgeContract.fromWriteBundle(extras) ?: return@install
                    val saved = synchronized(writeLock) {
                        if (!store.write(incoming)) false
                        else {
                            config = incoming
                            true
                        }
                    }
                    if (saved) {
                        pushToSubscribers(incoming)
                        param.result = ConfigBridgeContract.toBundle(incoming, ok = true)
                    } else {
                        log.warn("Config write failed: revision=${incoming.version}")
                        param.result = ConfigBridgeContract.toBundle(config, ok = false)
                    }
                }
            }
        })
        if (installed != null) {
            log.info("Settings config bridge attached: provider=${providerClass.name}")
        } else {
            settingsHooked.set(false)
        }
    }

    /** 切回 SYSTEM_UID 身份反查调用方包名，避免受跨 UID 可见性过滤干扰 */
    private fun resolveCallerPackages(context: Context, uid: Int): Set<String> {
        val token = Binder.clearCallingIdentity()
        return try {
            context.packageManager.getPackagesForUid(uid).orEmpty().toSet()
        } catch (_: Exception) {
            emptySet()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun registerSubscriber(binder: IBinder) {
        if (subscribers.containsKey(binder)) return
        val death = IBinder.DeathRecipient { subscribers.remove(binder) }
        try {
            binder.linkToDeath(death, 0)
            if (subscribers.putIfAbsent(binder, death) != null) {
                binder.unlinkToDeath(death, 0)
            }
        } catch (_: RemoteException) {
            subscribers.remove(binder)
        }
    }

    private fun pushToSubscribers(snapshot: ModuleConfig) {
        if (subscribers.isEmpty()) return
        pushExecutor.execute {
            subscribers.keys.forEach { binder ->
                val data = Parcel.obtain()
                try {
                    ConfigBridgeContract.writeToParcel(data, snapshot)
                    binder.transact(
                        ConfigBridgeContract.TRANSACTION_ON_CONFIG_CHANGED,
                        data,
                        null,
                        IBinder.FLAG_ONEWAY,
                    )
                } catch (_: RemoteException) {
                    subscribers.remove(binder)?.let { recipient ->
                        try {
                            binder.unlinkToDeath(recipient, 0)
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    data.recycle()
                }
            }
        }
    }
}

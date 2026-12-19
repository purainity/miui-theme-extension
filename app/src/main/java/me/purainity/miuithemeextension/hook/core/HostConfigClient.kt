package me.purainity.miuithemeextension.hook.core

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Parcel
import me.purainity.miuithemeextension.config.ConfigBridgeContract
import me.purainity.miuithemeextension.config.ModuleConfig
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 应用宿主进程的配置客户端（8.6）：
 * - 通过 content://settings 配置桥向 system_server 订阅快照与实时推送
 * - 不访问模块应用自身组件，彻底避免模块开机自启与后台拉起
 */
class HostConfigClient(val log: HostLog) {
    @Volatile
    var config: ModuleConfig = ModuleConfig()
        private set

    @Volatile
    var context: Context? = null
        private set

    /** 宿主 Application.attach 拿到 Context 后的初始化回调 */
    val onAttached = CopyOnWriteArrayList<(Context) -> Unit>()

    /** 配置首次加载或发生变化时的监听回调 */
    val listeners = CopyOnWriteArrayList<(ModuleConfig) -> Unit>()

    private val thread by lazy { HandlerThread("MIUIThemeExtension-config").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }

    private var subscribed = false
    private var loaded = false
    private var failed = false

    // 供 system_server 异步推送最新配置的轻量 Binder 回调（无需 AIDL）
    private val callbackBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == ConfigBridgeContract.TRANSACTION_ON_CONFIG_CHANGED) {
                try {
                    applySnapshot(ConfigBridgeContract.readFromParcel(data))
                } catch (error: Exception) {
                    log.error("config_push", "onTransact", error)
                }
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    /** 绑定宿主 Context 并异步向 system_server 发起首次拉取与订阅 */
    @Synchronized
    fun connect(value: Context) {
        if (context == null) {
            val app = value.applicationContext ?: value
            context = app
            onAttached.forEach { callback ->
                try {
                    callback(app)
                } catch (error: Exception) {
                    log.error("host_startup", "attach", error)
                }
            }
        }
        if (!subscribed) {
            handler.post { pull(subscribe = true) }
        }
    }

    /** 宿主 Activity 回到前台时向 system_server 轻查一次兜底（不触碰模块进程） */
    fun refreshAtForegroundBoundary() {
        pull(subscribe = !subscribed)
    }

    @Synchronized
    private fun pull(subscribe: Boolean) {
        val resolver = context?.contentResolver ?: return
        try {
            val extras = if (subscribe) {
                Bundle().apply { putBinder(ConfigBridgeContract.KEY_CALLBACK, callbackBinder) }
            } else {
                null
            }
            val action = if (subscribe) ConfigBridgeContract.ACTION_SUBSCRIBE else ConfigBridgeContract.ACTION_GET
            val reply = resolver.call(
                ConfigBridgeContract.settingsUri(),
                ConfigBridgeContract.METHOD,
                action,
                extras,
            )
            val snapshot = ConfigBridgeContract.fromReplyBundle(reply)
            if (snapshot == null) {
                handleUnavailable()
                return
            }
            if (subscribe) subscribed = true
            val wasFailed = failed
            val wasLoaded = loaded
            failed = false
            applySnapshot(snapshot)
            when {
                wasFailed -> log.info("Config recovered: revision=${snapshot.version}")
                !wasLoaded -> log.info("Config loaded: revision=${snapshot.version}")
            }
        } catch (error: Exception) {
            handleUnavailable(error)
        }
    }

    private fun handleUnavailable(error: Exception? = null) {
        applySnapshot(ModuleConfig())
        if (!failed) {
            failed = true
            log.warn("Config bridge unavailable: action=fail_closed")
            if (error != null) log.error("config", "pull", error)
        }
    }

    @Synchronized
    private fun applySnapshot(snapshot: ModuleConfig) {
        val previous = config
        config = snapshot
        val firstLoad = !loaded
        loaded = true
        if (firstLoad || previous != snapshot) {
            listeners.forEach { listener ->
                try {
                    listener(snapshot)
                } catch (error: Exception) {
                    log.error("config_listener", "notify", error)
                }
            }
        }
    }
}

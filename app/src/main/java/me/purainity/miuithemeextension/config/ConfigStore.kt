package me.purainity.miuithemeextension.config

import android.annotation.SuppressLint
import android.content.Context

/**
 * UI 侧配置客户端（8.6）：
 * 主写入与读取通道为 system_server 配置桥（content://settings），同时在本地保留 SharedPreferences
 * 作为未激活态与旧版本升级迁移的副本。
 */
class ConfigStore(context: Context) {
    data class SyncResult(val config: ModuleConfig, val bridgeReady: Boolean)

    private val appContext = context.applicationContext ?: context
    private val storage = appContext.createDeviceProtectedStorageContext()
    private val prefs = storage.getSharedPreferences("module_settings", Context.MODE_PRIVATE)

    fun readLocal(): ModuleConfig = synchronized(LOCK) {
        val version = prefs.getLong(ConfigBridgeContract.KEY_REVISION, 0L).coerceAtLeast(0L)
        val values = Setting.entries.associateWith { prefs.getBoolean(it.key, it.defaultValue) }
        ModuleConfig(version, values)
    }

    @SuppressLint("UseKtx")
    private fun writeLocal(config: ModuleConfig): Boolean = synchronized(LOCK) {
        prefs.edit().apply {
            putLong(ConfigBridgeContract.KEY_REVISION, config.version)
            Setting.entries.forEach { putBoolean(it.key, config[it]) }
        }.commit()
    }

    /**
     * 打开配置界面时与 system_server 同步：
     * - 桥未就绪：返回本地备份；
     * - 服务端尚无持久化记录（version == 0）但本地已有旧配置：自动迁移推送到 system_server；
     * - 其余情况以 system_server 为准并镜像写回本地。
     */
    fun syncOnOpen(): SyncResult = synchronized(LOCK) {
        val remote = queryBridge() ?: return SyncResult(readLocal(), bridgeReady = false)
        if (remote.version == 0L) {
            val local = readLocal()
            if (local.version > 0L) {
                val pushed = pushToBridge(local)
                if (pushed != null) {
                    writeLocal(pushed)
                    return SyncResult(pushed, bridgeReady = true)
                }
            }
            return SyncResult(remote, bridgeReady = true)
        }
        if (readLocal() != remote) writeLocal(remote)
        SyncResult(remote, bridgeReady = true)
    }

    fun read(): ModuleConfig = synchronized(LOCK) {
        val remote = queryBridge()
        if (remote != null) {
            if (remote.version > 0L && readLocal() != remote) writeLocal(remote)
            remote
        } else {
            readLocal()
        }
    }

    /** 更新单个开关：配置桥就绪时同步写入 system_server 并镜像本地，未就绪时仅写入本地待激活后同步 */
    fun write(setting: Setting, value: Boolean): Boolean = synchronized(LOCK) {
        val remote = queryBridge()
        val current = remote ?: readLocal()
        if (current[setting] == value) return true
        val nextVersion = maxOf(current.version, readLocal().version) + 1L
        val updated = current.withValue(setting, value, nextVersion)
        if (remote != null) {
            val committed = pushToBridge(updated) ?: return false
            writeLocal(committed)
            true
        } else {
            writeLocal(updated)
        }
    }

    private fun queryBridge(): ModuleConfig? = try {
        val reply = appContext.contentResolver.call(
            ConfigBridgeContract.settingsUri(),
            ConfigBridgeContract.METHOD,
            ConfigBridgeContract.ACTION_GET,
            null,
        )
        ConfigBridgeContract.fromReplyBundle(reply)
    } catch (_: Exception) {
        null
    }

    private fun pushToBridge(config: ModuleConfig): ModuleConfig? = try {
        val reply = appContext.contentResolver.call(
            ConfigBridgeContract.settingsUri(),
            ConfigBridgeContract.METHOD,
            ConfigBridgeContract.ACTION_SET,
            ConfigBridgeContract.toBundle(config),
        )
        ConfigBridgeContract.fromReplyBundle(reply)
    } catch (_: Exception) {
        null
    }

    private companion object {
        val LOCK = Any()
    }
}

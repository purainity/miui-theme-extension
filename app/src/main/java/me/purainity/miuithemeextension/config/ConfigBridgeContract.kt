package me.purainity.miuithemeextension.config

import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import androidx.core.net.toUri

/**
 * system_server 配置桥契约（8.6）：
 * 借助系统进程内的 SettingsProvider.call 提供受鉴权的配置读写与 IBinder 实时推送，
 * 模块自身不导出 ContentProvider，彻底避免开机自启与后台拉起。
 */
object ConfigBridgeContract {
    const val MODULE_PACKAGE = "me.purainity.miuithemeextension"
    const val SYSTEM_HOST = "android"
    val APP_HOSTS = setOf(
        "com.android.thememanager",
        "com.miui.personalassistant",
        "com.miui.home",
    )
    val ALL_HOSTS = APP_HOSTS + SYSTEM_HOST

    const val SETTINGS_AUTHORITY = "settings"
    const val METHOD = "mte_config_bridge"

    const val ACTION_GET = "get"
    const val ACTION_SET = "set"
    const val ACTION_SUBSCRIBE = "subscribe"

    const val KEY_OK = "ok"
    const val KEY_REVISION = "revision"
    const val KEY_CALLBACK = "callback"

    const val CALLBACK_DESCRIPTOR = "me.purainity.miuithemeextension.IConfigCallback"
    const val TRANSACTION_ON_CONFIG_CHANGED = IBinder.FIRST_CALL_TRANSACTION

    fun settingsUri(): Uri = "content://$SETTINGS_AUTHORITY".toUri()

    /** 读取与订阅权限：仅允许模块自身与三个应用宿主 */
    fun canRead(callerPackages: Set<String>): Boolean =
        MODULE_PACKAGE in callerPackages || callerPackages.any { it in APP_HOSTS }

    /** 写入权限：仅允许模块自身 */
    fun canWrite(callerPackages: Set<String>): Boolean =
        MODULE_PACKAGE in callerPackages

    fun toBundle(config: ModuleConfig, ok: Boolean = true): Bundle = Bundle().apply {
        putBoolean(KEY_OK, ok)
        putLong(KEY_REVISION, config.version)
        Setting.entries.forEach { putBoolean(it.key, config[it]) }
    }

    /** 从配置桥响应解析快照；未携带有效 ok 标记视为桥未就绪 */
    fun fromReplyBundle(bundle: Bundle?): ModuleConfig? {
        if (bundle == null || !bundle.getBoolean(KEY_OK, false)) return null
        return decodeConfig(bundle)
    }

    /** 从写入请求 Bundle 解析快照 */
    fun fromWriteBundle(bundle: Bundle?): ModuleConfig? {
        if (bundle == null || !bundle.containsKey(KEY_REVISION)) return null
        return decodeConfig(bundle)
    }

    private fun decodeConfig(bundle: Bundle): ModuleConfig {
        val version = bundle.getLong(KEY_REVISION, 0L).coerceAtLeast(0L)
        val values = Setting.entries.associateWith { bundle.getBoolean(it.key, it.defaultValue) }
        return ModuleConfig(version, values)
    }

    fun writeToParcel(parcel: Parcel, config: ModuleConfig) {
        parcel.writeInterfaceToken(CALLBACK_DESCRIPTOR)
        parcel.writeLong(config.version)
        Setting.entries.forEach { parcel.writeInt(if (config[it]) 1 else 0) }
    }

    fun readFromParcel(parcel: Parcel): ModuleConfig {
        parcel.enforceInterface(CALLBACK_DESCRIPTOR)
        val version = parcel.readLong().coerceAtLeast(0L)
        val values = Setting.entries.associateWith { parcel.readInt() != 0 }
        return ModuleConfig(version, values)
    }
}

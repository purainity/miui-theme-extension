package me.purainity.miuithemeextension.config

import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/**
 * system_server 私有配置文件存储（8.6）：
 * 位于设备保护分区 /data/system/miui_theme_extension/config.properties（目录 0700、文件 0600），
 * 开机即可同步读取，写入采用临时文件 + fsync + 原子替换。
 */
class ConfigFileStore(
    private val file: File = DEFAULT_FILE,
    private val onError: (Throwable) -> Unit = {},
) {
    private val lock = Any()

    fun read(): ModuleConfig = synchronized(lock) {
        if (!file.isFile) return ModuleConfig()
        try {
            val props = Properties()
            file.inputStream().use { props.load(it) }
            val version = props.getProperty(ConfigBridgeContract.KEY_REVISION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val values = Setting.entries.associateWith { setting ->
                props.getProperty(setting.key)?.toBooleanStrictOrNull() ?: setting.defaultValue
            }
            ModuleConfig(version, values)
        } catch (error: Exception) {
            onError(error)
            ModuleConfig()
        }
    }

    fun write(config: ModuleConfig): Boolean = synchronized(lock) {
        val parent = file.parentFile
        if (parent != null) {
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false
            restrictDirectory(parent)
        }
        val tmp = File(file.path + ".tmp")
        return try {
            val props = Properties().apply {
                setProperty(ConfigBridgeContract.KEY_REVISION, config.version.coerceAtLeast(0L).toString())
                Setting.entries.forEach { setProperty(it.key, config[it].toString()) }
            }
            FileOutputStream(tmp).use { out ->
                props.store(out, null)
                out.fd.sync()
            }
            restrictFile(tmp)
            if (tmp.renameTo(file)) {
                true
            } else {
                tmp.delete()
                false
            }
        } catch (error: Exception) {
            tmp.delete()
            onError(error)
            false
        }
    }

    private fun restrictDirectory(dir: File) {
        dir.setReadable(false, false)
        dir.setWritable(false, false)
        dir.setExecutable(false, false)
        dir.setReadable(true, true)
        dir.setWritable(true, true)
        dir.setExecutable(true, true)
    }

    private fun restrictFile(target: File) {
        target.setReadable(false, false)
        target.setWritable(false, false)
        target.setExecutable(false, false)
        target.setReadable(true, true)
        target.setWritable(true, true)
    }

    companion object {
        val DEFAULT_FILE = File("/data/system/miui_theme_extension/config.properties")
    }
}

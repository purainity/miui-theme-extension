package me.purainity.miuithemeextension.hook.theme

import me.purainity.miuithemeextension.config.ResourcePolicy
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Properties

/**
 * 大图标空授权占位文件与归属管理（8.5）：
 * 创建空文件 `<productId>-largeicons.mra` 满足宿主存在性检查（真实校验仍由 DRM 层放行），
 * 并以文件锁 + 原子替换的 journal 记录归属；关闭功能时只清理本模块新建且仍为空的文件，绝不误删宿主文件。
 */
class OwnedRightsFiles(private val folder: File, private val journal: File) {
    private fun <T> locked(action: (Properties) -> T): T = synchronized(LOCK) {
        journal.parentFile?.mkdirs()
        RandomAccessFile(File(journal.path + ".lock"), "rw").use { lockFile ->
            lockFile.channel.lock().use {
                val data = Properties()
                if (journal.isFile) journal.inputStream().use { input -> data.load(input) }
                action(data)
            }
        }
    }

    private fun save(data: Properties) {
        val pending = File(journal.path + ".tmp")
        FileOutputStream(pending).use { output ->
            data.store(output, null)
            output.fd.sync()
        }
        check(pending.renameTo(journal)) { "Cannot save rights journal" }
    }

    /** 校验 productId 并确认规范路径未逃逸出授权目录 */
    private fun targetFile(productId: String): File {
        require(ResourcePolicy.safeProductId(productId))
        val root = folder.canonicalFile
        val file = File(root, "$productId-largeicons.mra")
        require(file.canonicalFile.parentFile == root && file.canonicalFile == file.absoluteFile)
        return file
    }

    /** 新建空占位文件并登记归属；已存在则跳过，登记失败时回滚删除刚建的空文件 */
    fun prepare(productId: String, enabled: () -> Boolean): Boolean = locked { data ->
        if (!enabled()) return@locked false
        val file = targetFile(productId)
        if (!folder.isDirectory) check(folder.mkdirs() || folder.isDirectory)
        if (!file.createNewFile()) return@locked false
        val stamp = file.lastModified()
        data.setProperty(file.canonicalPath, stamp.toString())
        try {
            save(data)
        } catch (error: Exception) {
            if (file.length() == 0L && file.lastModified() == stamp) file.delete()
            throw error
        }
        true
    }

    /** 清理仍归属本模块、仍为空且修改时间未变的占位文件；非空或已删除条目仅从日志移除 */
    fun cleanup() = locked { data ->
        val root = folder.canonicalFile
        data.stringPropertyNames().toList().forEach { path ->
            val file = File(path)
            if (file.canonicalFile.parentFile != root || file.canonicalFile != file.absoluteFile) return@forEach
            val stamp = data.getProperty(path)?.toLongOrNull()
            val owned = file.isFile && file.length() == 0L && stamp != null && file.lastModified() == stamp
            if (!file.exists() || !owned || file.delete()) data.remove(path)
        }
        save(data)
    }

    private companion object {
        val LOCK = Any()
    }
}

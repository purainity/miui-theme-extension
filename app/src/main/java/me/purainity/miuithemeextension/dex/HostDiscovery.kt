package me.purainity.miuithemeextension.dex

import java.util.zip.ZipFile

/**
 * 主题壁纸混淆目标的特征匹配与缓存编解码（8.4）：
 * - 按方法结构与字符串常量定位应用层 DRM 业务方法与大图标应用任务，不写任何硬编码混淆名
 * - 配合 APK dex 条目指纹，命中缓存时免去冷启动全量扫描
 */
object HostDiscovery {
    enum class TargetType(val key: String) {
        DRM("drm"),
        LARGE_ICON("large"),
    }

    data class DiscoveredMethod(val type: TargetType, val ref: DexIndex.MethodRef)

    private const val RESOURCE_DESC = "Lcom/android/thememanager/basemodule/resource/model/Resource;"
    private const val DRM_RESULT_DESC = $$"Lmiui/drm/DrmManager$DrmResult;"
    private const val ONLINE_CONTROLLER_PREFIX = "Lcom/android/thememanager/controller/online/"
    const val THEME_CLASS_PREFIX = "Lcom/android/thememanager/"

    /** 应用层 DRM 业务方法特征（6.1 #14、8.4） */
    fun drm(method: DexIndex.MethodRef): Boolean = !method.isStatic &&
        method.owner.startsWith(ONLINE_CONTROLLER_PREFIX) &&
        method.returns == DRM_RESULT_DESC &&
        method.parameters == listOf(RESOURCE_DESC) &&
        (method.strings.any { it.startsWith("check rights isLegal:") } ||
            method.strings.containsAll(setOf("theme", "ThemeManagerTag", "/system")))

    /** 大图标应用任务特征（6.1 #15、8.4） */
    fun largeIcon(method: DexIndex.MethodRef): Boolean = !method.isStatic &&
        method.parameters == listOf("[Ljava/lang/Void;") &&
        method.strings.containsAll(
            setOf("apply failed", "/data/system/theme/large_icons/", "default_large_icon_product_id"),
        )

    /** 归类单条 DEX 方法引用；非目标方法返回 null */
    fun classify(method: DexIndex.MethodRef): TargetType? = when {
        drm(method) -> TargetType.DRM
        largeIcon(method) -> TargetType.LARGE_ICON
        else -> null
    }

    /** 结合主 APK 与所有 split APK 内 dex 条目的名称、CRC 与大小生成缓存指纹 */
    fun fingerprint(apkPaths: List<String>): String = apkPaths.joinToString("|") { path ->
        ZipFile(path).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { it.name.endsWith(".dex") }
                .joinToString(",") { "${it.name}:${it.crc}:${it.size}" }
            "$path:$entries"
        }
    }

    /** 序列化命中方法清单用于 SharedPreferences 缓存 */
    fun encodeCache(methods: List<DiscoveredMethod>): Set<String> = methods.map { (type, ref) ->
        "${type.key}|${ref.owner}|${ref.name}|${ref.parameters.joinToString(",")}|${ref.returns}"
    }.toSet()

    /** 反序列化缓存的方法清单；格式损坏时抛出异常触发重新扫描 */
    fun decodeCache(lines: Set<String>): List<DiscoveredMethod> = lines.map { line ->
        val parts = line.split('|')
        require(parts.size == 5) { "Malformed discovery cache entry" }
        val type = TargetType.entries.first { it.key == parts[0] }
        val params = parts[3].split(',').filter { it.isNotEmpty() }
        DiscoveredMethod(type, DexIndex.MethodRef(parts[1], parts[2], params, parts[4], 0, emptySet()))
    }
}

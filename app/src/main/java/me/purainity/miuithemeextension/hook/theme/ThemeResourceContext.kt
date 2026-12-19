package me.purainity.miuithemeextension.hook.theme

import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.config.ResourceKind
import me.purainity.miuithemeextension.config.ResourcePolicy
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.hook.core.Hooks
import me.purainity.miuithemeextension.hook.core.ReversibleMutationJournal
import me.purainity.miuithemeextension.hook.core.WeakIdentityMap
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * 主题壁纸进程内共享的资源运行时上下文（8.1、8.2、8.7）：
 * 统一维护对象身份类别标签、当前线程大图标任务栈、探测保护判定、原值读取旁路区间与改写回滚日志。
 */
internal class ThemeResourceContext(private val hooks: Hooks) {
    private data class FieldValue(val field: Field, val value: Any?)

    // 身份标签缓存：对象本体与其 onlineProperties 均作为键登记（8.1）
    private val tags = WeakIdentityMap<ResourceKind>()
    // 已改写对象的原值回滚日志，关闭开关时恢复宿主复用对象（8.7）
    private val mutations = ReversibleMutationJournal { hooks.log.error("cached_resource", "rollback", it) }
    // 原值读取区间：区间内旁路本模块对 Resource 的数据层 Hook，确保快照与回滚操作真实值
    private val originalRead = ThreadLocal<ArrayList<Any>>()
    // 当前线程正在执行的大图标应用任务所持有的 Resource 栈（8.1）
    private val largeIconTasks = object : ThreadLocal<ArrayList<Any>>() {
        override fun initialValue(): ArrayList<Any> = ArrayList()
    }

    /** Resource 的商品字段挂在 onlineProperties 上，详情等对象自身即载体（8.2） */
    fun properties(obj: Any): Any =
        if (obj.javaClass.name == RESOURCE) Hooks.read(obj, "onlineProperties") ?: obj else obj

    /** 读取资源对应的 productId */
    fun productId(obj: Any): String? = Hooks.read(properties(obj), "productId") as? String

    /** 查询对象已登记的类别标签 */
    fun existingTag(obj: Any): ResourceKind? = tags[obj]

    /** 为对象及其属性载体同时写入类别标签（8.1） */
    fun tag(obj: Any, kind: ResourceKind) {
        tags[obj] = kind
        tags[properties(obj)] = kind
    }

    /** 大图标任务进入前压入其 Resource，供后续校验按大图标分类 */
    fun pushLargeIconTask(resource: Any) {
        requireNotNull(largeIconTasks.get()).add(resource)
    }

    /** 大图标任务退出时无条件出栈，保证异常路径不残留 */
    fun popLargeIconTask(resource: Any) {
        val stack = requireNotNull(largeIconTasks.get())
        val index = stack.indexOfLast { it === resource }
        if (index >= 0) stack.removeAt(index)
        if (stack.isEmpty()) largeIconTasks.remove()
    }

    /** 资源类别判定（8.1）：身份标签 → 线程大图标任务栈 → category 与 productType 有序子串匹配 */
    fun kind(obj: Any): ResourceKind {
        tags[obj]?.let { return it }
        val props = properties(obj)
        tags[props]?.let { return it }
        if (requireNotNull(largeIconTasks.get()).any { it === obj || properties(it) === props }) {
            return ResourceKind.LARGE_ICON
        }
        val category = Hooks.read(props, "category") as? String ?: ""
        val type = Hooks.read(obj, "productType") as? String ?: ""
        val categoryKind = ResourcePolicy.kind(category)
        val explicitKind = ResourcePolicy.kind(type)
        return when {
            categoryKind == ResourceKind.LARGE_ICON || categoryKind == ResourceKind.MAML -> categoryKind
            explicitKind == ResourceKind.LARGE_ICON || explicitKind == ResourceKind.MAML -> explicitKind
            categoryKind != ResourceKind.UNSUPPORTED -> categoryKind
            else -> explicitKind
        }
    }

    /** 数据层注入判定（8.2）：productId 非空白（避开大图标探测）、非原值读取区间且类别对应开关开启 */
    fun allowsDataMutation(obj: Any?): Boolean = obj != null && !readingOriginal(obj) &&
        ResourcePolicy.allows(hooks.config, productId(obj), kind(obj))

    /** 本地导入第三方主题（无 productId 的普通资源）在第三方主题开关下放行应用层 DRM（6.1 #14 ②） */
    fun allowsThirdPartyDrm(obj: Any?): Boolean = obj != null && !readingOriginal(obj) &&
        hooks.config.enabled(Setting.THIRD_THEME) &&
        kind(obj) == ResourceKind.STANDARD && productId(obj).isNullOrBlank()

    /** 首次改写对象前按字段名保存原值，开关关闭时自动恢复（8.7） */
    fun rememberFields(target: Any, productId: String, kind: ResourceKind, fieldNames: List<String>) {
        val saved = fieldNames.mapNotNull { name ->
            Hooks.fields(target.javaClass)
                .firstOrNull { it.name == name && !Modifier.isStatic(it.modifiers) }
                ?.let { field ->
                    field.isAccessible = true
                    FieldValue(field, field.get(target))
                }
        }
        if (saved.isNotEmpty()) {
            mutations.record(target, productId, kind) { current ->
                saved.forEach { entry ->
                    entry.field.isAccessible = true
                    entry.field.set(current, entry.value)
                }
            }
        }
    }

    /** 保存 Resource 原始购买态与价格（走公开 getter/setter，绕开本模块数据层 Hook） */
    fun rememberResource(resource: Any, productId: String, kind: ResourceKind) {
        val bought = try {
            withOriginalResource(resource) { Hooks.call(resource, "isProductBought") as? Boolean }
        } catch (_: Exception) {
            null
        }
        val price = try {
            withOriginalResource(resource) { Hooks.call(resource, "getProductPrice") as? Int }
        } catch (_: Exception) {
            null
        }
        if (bought == null && price == null) return
        mutations.record(resource, productId, kind) { current ->
            withOriginalResource(current) {
                if (bought != null) {
                    current.javaClass.getMethod("setProductBought", Boolean::class.javaPrimitiveType).invoke(current, bought)
                }
                if (price != null) {
                    current.javaClass.getMethod("setProductPrice", Int::class.javaPrimitiveType).invoke(current, price)
                }
            }
        }
    }

    /** 配置更新时回滚所有不再允许解锁的宿主内存对象 */
    fun restoreDisabled(config: ModuleConfig) {
        mutations.restoreDisabled(config)
    }

    private fun readingOriginal(obj: Any): Boolean = originalRead.get()?.any { it === obj } == true

    private fun <T> withOriginalResource(resource: Any, block: () -> T): T {
        val stack = originalRead.get() ?: ArrayList<Any>().also { originalRead.set(it) }
        stack += resource
        return try {
            block()
        } finally {
            val index = stack.indexOfLast { it === resource }
            if (index >= 0) stack.removeAt(index)
            if (stack.isEmpty()) originalRead.remove()
        }
    }

    companion object {
        const val RESOURCE = "com.android.thememanager.basemodule.resource.model.Resource"
        const val PROPERTIES = "com.android.thememanager.basemodule.resource.model.ResourceOnlineProperties"
        const val DETAIL = "com.android.thememanager.detail.theme.model.OnlineResourceDetail"
    }
}

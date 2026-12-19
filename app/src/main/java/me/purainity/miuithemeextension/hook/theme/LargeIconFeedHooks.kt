package me.purainity.miuithemeextension.hook.theme

import me.purainity.miuithemeextension.config.ResourceKind
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.hook.core.Hooks
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/**
 * 大图标推荐流绑定方法的商品参数定位器（6.1 #19）：
 * 绑定方法名已混淆，按参数结构识别单个 UIProduct 直参或持有 UIProduct 实例字段的包装对象参数，
 * 其余参数仅允许 int / Integer，避免硬编码混淆名。
 */
object FeedBinding {
    /** 返回 `(参数下标, 取值字段)`；字段为 null 表示参数本身即 UIProduct，不匹配返回 null */
    fun productSlot(params: Array<Class<*>>, productClass: Class<*>): Pair<Int, Field?>? {
        fun isInt(type: Class<*>) = type == Int::class.javaPrimitiveType || type == Int::class.javaObjectType
        val direct = params.indices.filter { params[it] == productClass }
        if (direct.isNotEmpty()) {
            return if (direct.size == 1 && params.indices.all { it == direct[0] || isInt(params[it]) }) {
                direct[0] to null
            } else {
                null
            }
        }
        val objectIndex = params.indices.singleOrNull { !isInt(params[it]) } ?: return null
        val field = params[objectIndex].declaredFields
            .firstOrNull { it.type == productClass && !Modifier.isStatic(it.modifiers) }
            ?: return null
        return objectIndex to field
    }
}

/**
 * 大图标选择器与推荐流 feed 数据层改写（6.1 #18–#19）：
 * 推荐流价格直读 UIProduct / LargeIconElement 字段而不经过 Resource 管线，
 * 在此归零价格并置已购后宿主格式化函数自带“免费”分支，同时原值登记到回滚日志（8.7）。
 */
internal class LargeIconFeedHooks(
    private val hooks: Hooks,
    private val resources: ThemeResourceContext,
) {
    fun install() {
        // 6.1 #18：LargeIconElement.create(UIProduct, int) 静态工厂
        hooks.methods(ELEMENT) { method ->
            method.name == "create" &&
                Modifier.isStatic(method.modifiers) &&
                method.parameterTypes.size == 2 &&
                method.parameterTypes[0].name == PRODUCT &&
                method.parameterTypes[1] == Int::class.javaPrimitiveType &&
                method.returnType.name == ELEMENT
        }.forEach { method ->
            hooks.install(method, after = { param ->
                val element = param.result ?: return@install
                if (!param.hasThrowable()) zeroElement(element)
            })
        }

        // 6.1 #19：三个大图标卡片 ViewHolder 及其内部类的混淆绑定方法
        val productClass = hooks.find(PRODUCT) ?: return
        FEED_HOLDERS
            .mapNotNull { hooks.find(HOLDER_PREFIX + it) }
            .flatMap { holder -> sequenceOf(holder) + holder.declaredClasses.asSequence() }
            .forEach { holder ->
                holder.declaredMethods.asSequence()
                    .filter { !it.isSynthetic && !it.isBridge && !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE }
                    .mapNotNull { method -> FeedBinding.productSlot(method.parameterTypes, productClass)?.let { method to it } }
                    .forEach { (method, slot) ->
                        val (index, field) = slot
                        hooks.install(method, before = { param ->
                            if (!hooks.config.enabled(Setting.LARGE_ICONS)) return@install
                            val carrier = param.args.getOrNull(index) ?: return@install
                            val product = if (field == null) carrier else {
                                field.isAccessible = true
                                field.get(carrier)
                            }
                            if (product != null && productClass.isInstance(product)) zeroProduct(product)
                        })
                    }
            }
    }

    private fun zeroElement(element: Any) {
        if (!hooks.config.enabled(Setting.LARGE_ICONS)) return
        val productId = Hooks.read(element, "productId") as? String
        if (productId.isNullOrBlank()) return
        resources.rememberFields(element, productId, ResourceKind.LARGE_ICON, listOf("currentPriceInCent", "originPriceInCent", "hasBought"))
        Hooks.write(element, "currentPriceInCent", 0)
        Hooks.write(element, "originPriceInCent", 0)
        Hooks.write(element, "hasBought", true)
    }

    private fun zeroProduct(product: Any) {
        val productId = Hooks.read(product, "productUuid") as? String
        if (productId.isNullOrBlank()) return
        resources.rememberFields(product, productId, ResourceKind.LARGE_ICON, listOf("currentPriceInCent", "originPriceInCent", "isPurchased"))
        Hooks.write(product, "currentPriceInCent", 0)
        Hooks.write(product, "originPriceInCent", 0)
        Hooks.write(product, "isPurchased", java.lang.Boolean.TRUE)
    }

    companion object {
        private const val ELEMENT = "com.android.thememanager.model.LargeIconElement"
        private const val PRODUCT = "com.android.thememanager.router.recommend.entity.UIProduct"
        private const val HOLDER_PREFIX = "com.android.thememanager.recommend.view.listview.viewholder."
        private val FEED_HOLDERS = listOf(
            "LargeIconHomeCardViewHolder",
            "LargeIconTwoItemCardViewHolder",
            "LargeIconItemViewHolder",
        )
    }
}

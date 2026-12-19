package me.purainity.miuithemeextension.hook.theme

import android.app.Activity
import android.os.Bundle
import me.purainity.miuithemeextension.config.ResourceKind
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.hook.core.Hooks
import java.lang.reflect.Modifier

/**
 * 主题壁纸资源数据层与展示标识 Hook（6.1 #1–#6、#16–#17）：
 * 涵盖 Resource / ResourceOnlineProperties 购买态与价格、OnlineResourceDetail.toResource、
 * Resource.clone 标签传播、DiscountPriceView 付费标识归零及超级壁纸 MAML 标签登记。
 */
internal class ThemeResourceHooks(
    private val hooks: Hooks,
    private val resources: ThemeResourceContext,
) {
    /** 安装数据层与克隆标签 Hook（6.1 #1–#5、#16） */
    fun installResources() {
        hookResourceAccessors(ThemeResourceContext.RESOURCE)
        hookResourceAccessors(ThemeResourceContext.PROPERTIES)
        hookOnlineResourceDetail()
        hookResourceClone()
    }

    /** 6.1 #6：DiscountPriceView 公共 (int, int)void 价格入口原价现价双归零，交由宿主渲染免费态 */
    fun installPaidBadges() {
        hooks.methods("com.android.thememanager.basemodule.views.DiscountPriceView") { method ->
            Modifier.isPublic(method.modifiers) &&
                method.returnType == Void.TYPE &&
                method.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
        }.forEach { method ->
            hooks.install(method, before = { param ->
                if (hooks.config.enabled(Setting.PAID_BADGES)) {
                    param.args[0] = 0
                    param.args[1] = 0
                }
            })
        }
    }

    /** 6.1 #17：超级壁纸详情页反序列化资源对象后登记 MAML 标签，归入小组件开关 */
    @Suppress("DEPRECATION")
    fun installSuperWallpaper() {
        val activityClass = hooks.find("com.android.thememanager.superwallpaper.activity.MamlSuperWallpaperDetailActivity")
            ?: return
        hooks.install(Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java), before = { param ->
            if (!activityClass.isInstance(param.thisObject)) return@install
            val bundle = (param.thisObject as Activity).intent.getBundleExtra("extra_bundle")
            bundle?.classLoader = hooks.loader
            val resource = bundle?.getSerializable("extra_superwallpaper_info")
            if (resource?.javaClass?.name == ThemeResourceContext.RESOURCE) {
                resources.tag(resource, ResourceKind.MAML)
            }
        })
    }

    /** 6.1 #1–#4：购买态与价格 getter/setter 常量改写（受 productId 与类别开关门控） */
    private fun hookResourceAccessors(className: String) {
        hooks.methods(className) { method ->
            when (method.name) {
                "isProductBought", "isAuthorizedResource" ->
                    method.parameterTypes.isEmpty() && method.returnType == Boolean::class.javaPrimitiveType
                "getProductPrice" ->
                    method.parameterTypes.isEmpty() && method.returnType == Int::class.javaPrimitiveType
                "setProductBought" ->
                    method.returnType == Void.TYPE && method.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType))
                "setProductPrice" ->
                    method.returnType == Void.TYPE && method.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
                else -> false
            }
        }.forEach { method ->
            hooks.install(method, before = { param ->
                if (!resources.allowsDataMutation(param.thisObject)) return@install
                when (method.name) {
                    "isProductBought", "isAuthorizedResource" -> param.result = true
                    "getProductPrice" -> param.result = 0
                    "setProductBought" -> param.args[0] = true
                    "setProductPrice" -> param.args[0] = 0
                }
            })
        }
    }

    /** 6.1 #5：OnlineResourceDetail.toResource 全重载，同时改写详情对象与本次返回的 Resource 并记录原值 */
    private fun hookOnlineResourceDetail() {
        hooks.methods(ThemeResourceContext.DETAIL) { method ->
            method.name == "toResource" && method.returnType.name == ThemeResourceContext.RESOURCE
        }.forEach { method ->
            hooks.install(method, after = { param ->
                val detail = param.thisObject ?: return@install
                if (param.hasThrowable() || !resources.allowsDataMutation(detail)) return@install
                val productId = resources.productId(detail) ?: return@install
                val kind = resources.kind(detail)
                val resource = param.result

                resources.tag(detail, kind)
                if (resource != null) resources.tag(resource, kind)
                resources.rememberFields(detail, productId, kind, listOf("bought", "productPrice", "originPrice"))

                listOf("bought" to true, "productPrice" to 0, "originPrice" to 0).forEach { (field, value) ->
                    try {
                        Hooks.write(detail, field, value)
                    } catch (error: Exception) {
                        hooks.log.error("detail/$field", "after", error)
                    }
                }
                if (resource != null) {
                    resources.rememberResource(resource, productId, kind)
                    try {
                        resource.javaClass.getMethod("setProductBought", Boolean::class.javaPrimitiveType).invoke(resource, true)
                    } catch (error: Exception) {
                        hooks.log.error("detail/bought", "after", error)
                    }
                    try {
                        resource.javaClass.getMethod("setProductPrice", Int::class.javaPrimitiveType).invoke(resource, 0)
                    } catch (error: Exception) {
                        hooks.log.error("detail/price", "after", error)
                    }
                }
            })
        }
    }

    /** 6.1 #16：Resource.clone 传播类别标签（DRM 内部校验会克隆资源，不传播将丢失标签） */
    private fun hookResourceClone() {
        hooks.methods(ThemeResourceContext.RESOURCE) { method ->
            method.name == "clone" && method.parameterTypes.isEmpty() && method.returnType.name == ThemeResourceContext.RESOURCE
        }.forEach { method ->
            hooks.install(method, after = { param ->
                val clone = param.result
                val original = param.thisObject
                if (!param.hasThrowable() && clone != null && original != null) {
                    resources.existingTag(original)?.let { kind -> resources.tag(clone, kind) }
                }
            })
        }
    }
}

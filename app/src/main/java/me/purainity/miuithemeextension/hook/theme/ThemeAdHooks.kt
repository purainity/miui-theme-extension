package me.purainity.miuithemeextension.hook.theme

import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import de.robv.android.xposed.XC_MethodHook
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.hook.core.Hooks

/**
 * 主题商店广告隐藏 Hook（6.1 #7–#12）：
 * 使广告有效性/视频广告判定返回 false，并将推荐流广告 ViewHolder 根视图宽高压零并隐藏。
 */
internal class ThemeAdHooks(private val hooks: Hooks) {
    fun install() {
        // 6.1 #7–#8：广告模型有效性判定置否
        hooks.constant(
            "com.android.thememanager.basemodule.ad.model.AdInfoResponse",
            "isAdValid",
            false,
            Setting.ADS,
            signature = {
                it.parameterTypes.size == 1 && it.parameterTypes[0].name == "com.android.thememanager.basemodule.ad.model.AdInfo"
            },
        )
        hooks.constant("com.android.thememanager.basemodule.ad.model.AdInfo", "isVideoAd", false, Setting.ADS)

        // 6.1 #9–#11：三个具体广告卡片 ViewHolder 构造后压缩视图不占位
        val covered = HashSet<String>()
        AD_VIEW_HOLDERS.forEach { simpleName ->
            hooks.find(HOLDER_PREFIX + simpleName)?.declaredConstructors?.filter { ctor ->
                ctor.parameterTypes.firstOrNull() == View::class.java &&
                    ctor.parameterTypes.size in 2..3 &&
                    ctor.parameterTypes[1].simpleName == "RecommendListViewAdapter" &&
                    (ctor.parameterTypes.size == 2 || ctor.parameterTypes[2] == Int::class.javaPrimitiveType)
            }?.forEach { ctor ->
                if (hooks.install(ctor, after = { param -> if (!param.hasThrowable()) collapseAdView(param) }) != null) {
                    covered += simpleName
                }
            }
        }

        // 6.1 #12：仅当三类具体 ViewHolder 均未命中时，用 BaseAdViewHolder 构造器兜底并校验实例类型
        if (covered.isEmpty()) {
            hooks.find(HOLDER_PREFIX + "BaseAdViewHolder")?.declaredConstructors?.filter { ctor ->
                ctor.parameterTypes.size == 2 &&
                    ctor.parameterTypes[0] == View::class.java &&
                    ctor.parameterTypes[1].simpleName == "RecommendListViewAdapter"
            }?.forEach { ctor ->
                hooks.install(ctor, after = { param ->
                    val holder = param.thisObject
                    if (!param.hasThrowable() && holder != null &&
                        holder.javaClass.simpleName in AD_VIEW_HOLDERS &&
                        holder.javaClass.simpleName !in covered
                    ) {
                        collapseAdView(param)
                    }
                })
            }
        }
    }

    private fun collapseAdView(param: XC_MethodHook.MethodHookParam) {
        if (!hooks.config.enabled(Setting.ADS)) return
        val view = param.args.firstOrNull() as? View ?: return
        val params = view.layoutParams
        if (params != null) {
            params.width = 0
            params.height = 0
            view.layoutParams = params
        } else when (view.parent) {
            is FrameLayout -> view.layoutParams = FrameLayout.LayoutParams(0, 0)
            is LinearLayout -> view.layoutParams = LinearLayout.LayoutParams(0, 0)
            is RelativeLayout -> view.layoutParams = RelativeLayout.LayoutParams(0, 0)
        }
        view.visibility = View.GONE
    }

    companion object {
        private const val HOLDER_PREFIX = "com.android.thememanager.recommend.view.listview.viewholder."
        private val AD_VIEW_HOLDERS = setOf(
            "PureAdBannerViewHolder",
            "SelfFontItemAdViewHolder",
            "SelfRingtoneItemAdViewHolder",
        )
    }
}

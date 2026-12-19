package me.purainity.miuithemeextension.hook.widget

import android.view.View
import me.purainity.miuithemeextension.hook.core.WeakIdentityMap

/**
 * 普通小组件角标可见性拦截器（6.3 #13、8.7）：
 * 按视图身份弱引用记录宿主最近请求的可见性；隐藏开启时只把 VISIBLE 压成 GONE，
 * 开关切换时可向仍存活的视图重放宿主原始意图。
 */
internal class WidgetBadgeVisibility {
    private val requested = WeakIdentityMap<Int>()

    fun intercept(view: Any, visibility: Int, hidden: Boolean): Int {
        requested[view] = visibility
        return if (hidden && visibility == View.VISIBLE) View.GONE else visibility
    }

    fun snapshot(): List<Pair<Any, Int>> = requested.snapshot()
}

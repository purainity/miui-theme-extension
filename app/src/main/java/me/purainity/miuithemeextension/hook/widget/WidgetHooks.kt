package me.purainity.miuithemeextension.hook.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import me.purainity.miuithemeextension.config.Setting
import me.purainity.miuithemeextension.hook.core.Hooks
import me.purainity.miuithemeextension.hook.core.HostConfigClient
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** 小组件相关 Hook：智能助理与系统桌面分别装配（6.3、6.4） */
object WidgetHooks {
    /** 6.1 #13 / 6.3 #1 / 6.4 #1：让 MAML SDK 判定主题壁纸不支持付费机制，走无付费分支 */
    fun maml(hooks: Hooks) = hooks.constant(
        "com.miui.maml.widget.edit.MamlutilKt",
        "themeManagerSupportPaidWidget",
        false,
        Setting.WIDGETS,
        signature = { it.parameterTypes.contentEquals(arrayOf(Context::class.java)) },
    )

    /** 6.3：智能助理付费小组件解锁与角标隐藏 */
    fun assistant(hooks: Hooks, client: HostConfigClient) {
        hooks.group("maml", optional = true) { maml(hooks) }
        hooks.group("widget_access") {
            val prefix = "com.miui.personalassistant.picker.business.detail"
            // 6.3 #2–#5：详情模型付费判定置否、已购判定置是
            listOf("PickerDetailResponse", "PickerDetailResponseWrapper").forEach { bean ->
                hooks.constant("$prefix.bean.$bean", "isPay", false, Setting.WIDGETS)
                hooks.constant("$prefix.bean.$bean", "isBought", true, Setting.WIDGETS)
            }
            // 6.3 #6、#9–#11：选择器直添加、购买态检查与独立进程判定
            mapOf(
                "isCanDirectAddMaMl" to true,
                "shouldCheckMamlBoughtState" to false,
                "isTargetPositionMamlPayAndDownloading" to false,
                "checkIsIndependentProcessWidgetForPosition" to true,
            ).forEach { (name, value) ->
                hooks.constant(
                    "$prefix.PickerDetailViewModel",
                    name,
                    value,
                    Setting.WIDGETS,
                    after = name == "isCanDirectAddMaMl",
                    signature = { it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType)) },
                )
            }
            // 6.3 #7–#8：小组件下载与自动下载许可
            hooks.constant(
                $$"$$prefix.utils.PickerDetailDownloadManager$Companion",
                "isCanDownload",
                true,
                Setting.WIDGETS,
                signature = {
                    it.parameterTypes.size == 1 && it.parameterTypes[0].name == "$prefix.bean.PickerDetailResponse"
                },
            )
            hooks.constant("$prefix.utils.PickerDetailUtil", "isCanAutoDownloadMaMl", true, Setting.WIDGETS)
        }
        hooks.group("widget_badges") {
            // 6.3 #12：套装卡片角标
            hooks.constant(
                "com.miui.personalassistant.picker.bean.cards.SuitEntity",
                "isShowPayLogo",
                false,
                Setting.WIDGET_BADGES,
                after = true,
            )
            // 6.3 #13：普通卡片付费角标视图（不改写 RegularWidgetEntity.isPay 以免影响长按等交互）
            regularWidgetBadges(hooks, client)
        }
    }

    @SuppressLint("DiscouragedApi")
    private fun regularWidgetBadges(hooks: Hooks, client: HostConfigClient) {
        val ids = AtomicReference<Set<Int>>(emptySet())
        val visibility = WidgetBadgeVisibility()

        hooks.install(View::class.java.getDeclaredMethod("setVisibility", Int::class.javaPrimitiveType), before = { call ->
            val view = call.thisObject as? ImageView ?: return@install
            val id = view.id
            if (id !in ids.get()) return@install
            val owner = try {
                view.resources.getResourcePackageName(id)
            } catch (_: Resources.NotFoundException) {
                return@install
            }
            if (owner != "com.miui.personalassistant") return@install
            val requested = call.args[0] as Int
            call.args[0] = visibility.intercept(view, requested, hooks.config.enabled(Setting.WIDGET_BADGES))
        }) ?: return

        client.onAttached += { context ->
            // 宿主资源 ID 随版本变化，在 Context 就绪后按名称动态解析
            val matched = listOf("iv_pay_logo", "iv_pay_logo_with_add").mapNotNull { name ->
                context.resources.getIdentifier(name, "id", context.packageName).takeIf { it != 0 }
            }.toSet()
            ids.set(matched)
            hooks.log.info("Widget badge view IDs: matched=${matched.size}/2")
        }

        val hidden = AtomicBoolean(false)
        val main = Handler(Looper.getMainLooper())
        client.listeners += { config ->
            val enabled = config.enabled(Setting.WIDGET_BADGES)
            if (hidden.getAndSet(enabled) != enabled) {
                main.post {
                    visibility.snapshot().forEach { (view, requested) ->
                        try {
                            (view as ImageView).visibility = requested
                        } catch (error: Throwable) {
                            if (error is VirtualMachineError || error is ThreadDeath) throw error
                            hooks.log.error("widget_badge_visibility", "refresh", error)
                        }
                    }
                }
            }
        }
    }

    /** 6.4：系统桌面放行 MAML 小组件自动开始下载 */
    fun home(hooks: Hooks) {
        hooks.group("maml", optional = true) { maml(hooks) }
        hooks.group("widget_access") {
            hooks.constant("com.miui.home.launcher.gadget.MaMlPendingHostView", "isCanAutoStartDownload", true, Setting.WIDGETS)
        }
    }
}

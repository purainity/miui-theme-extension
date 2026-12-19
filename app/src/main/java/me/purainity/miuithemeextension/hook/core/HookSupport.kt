package me.purainity.miuithemeextension.hook.core

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.config.Setting
import java.lang.reflect.Field
import java.lang.reflect.Member
import java.lang.reflect.Method

/** 进程内共享的 Xposed 诊断日志输出 */
object HookLog {
    private val output = DiagnosticLog(sink = { XposedBridge.log(it) })
    fun forHost(host: String) = HostLog(output, host)
}

/** 绑定宿主包名的日志封装 */
class HostLog(private val output: DiagnosticLog, private val host: String) {
    fun info(message: String) = output.info(host, message)
    fun warn(message: String) = output.warn(host, message)
    fun error(point: String, phase: String, error: Throwable) = output.error(host, point, phase, error)
}

/**
 * Hook 装配基础设施（5.2）：
 * 负责目标类容错查找、按功能组汇总安装结果、回调异常隔离以及常用反射操作。
 */
class Hooks(
    val loader: ClassLoader,
    val log: HostLog,
    private val configProvider: () -> ModuleConfig,
) {
    /** 读取当前宿主进程的最新配置快照 */
    val config: ModuleConfig get() = configProvider()

    private val activeGroup = ThreadLocal<HookGroupStats>()
    private val groups = ArrayList<HookGroupStats>()

    /** 为同一业务分组统计挂载数，可选组未找到时不输出警告 */
    fun group(name: String, optional: Boolean = false, block: () -> Unit) {
        val previous = activeGroup.get()
        val stats = HookGroupStats(name, optional)
        activeGroup.set(stats)
        try {
            block()
        } catch (error: Throwable) {
            stats.aborted = true
            throw error
        } finally {
            groups += stats
            if (previous == null) activeGroup.remove() else activeGroup.set(previous)
        }
    }

    /** 输出本进程各功能组的挂载摘要 */
    fun reportGroups() {
        if (groups.isEmpty()) return
        log.info("Hook installation: " + groups.joinToString(" ") { "${it.name}=${it.state()}" })
        val unavailable = groups.filter { it.unavailable() }
        if (unavailable.isNotEmpty()) {
            log.warn("Hook groups unavailable: " + unavailable.joinToString(",") { it.name })
        }
    }

    /** 按全限定名容错查找宿主类，不存在时返回 null */
    fun find(name: String): Class<*>? = try {
        Class.forName(name, false, loader)
    } catch (_: ClassNotFoundException) {
        null
    } catch (error: LinkageError) {
        activeGroup.get()?.let { it.failed++ }
        log.error(name, "class_lookup", error)
        null
    }

    /** 过滤宿主类的已声明方法，异常隔离并返回空列表 */
    fun methods(name: String, filter: (Method) -> Boolean): List<Method> = try {
        find(name)?.declaredMethods?.filter(filter).orEmpty()
    } catch (error: Throwable) {
        activeGroup.get()?.let { it.failed++ }
        isolate(name, "method_lookup", error)
        emptyList()
    }

    /** 安装方法或构造器 Hook，并对回调内部异常独立隔离 */
    fun install(
        member: Member,
        before: ((XC_MethodHook.MethodHookParam) -> Unit)? = null,
        after: ((XC_MethodHook.MethodHookParam) -> Unit)? = null,
    ): XC_MethodHook.Unhook? = try {
        val unhook = XposedBridge.hookMethod(member, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                runCallback(member, "before", before, param)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                runCallback(member, "after", after, param)
            }
        })
        activeGroup.get()?.let { it.installed++ }
        unhook
    } catch (error: Throwable) {
        activeGroup.get()?.let { it.failed++ }
        isolate(member.toString(), "install", error)
        null
    }

    /** 布尔返回值常量改写：开关开启且原方法无异常时注入固定返回值 */
    fun constant(
        className: String,
        methodName: String,
        value: Boolean,
        setting: Setting,
        after: Boolean = false,
        signature: ((Method) -> Boolean)? = null,
    ) {
        val targets = methods(className) {
            it.name == methodName &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                (signature?.invoke(it) ?: it.parameterTypes.isEmpty())
        }
        targets.forEach { target ->
            val callback: (XC_MethodHook.MethodHookParam) -> Unit = { param ->
                if (config.enabled(setting) && !param.hasThrowable()) param.result = value
            }
            install(target, before = if (after) null else callback, after = if (after) callback else null)
        }
    }

    private fun runCallback(
        member: Member,
        phase: String,
        callback: ((XC_MethodHook.MethodHookParam) -> Unit)?,
        param: XC_MethodHook.MethodHookParam,
    ) {
        if (callback == null) return
        try {
            callback(param)
        } catch (error: Throwable) {
            isolate(member.toString(), phase, error)
        }
    }

    private fun isolate(point: String, phase: String, error: Throwable) {
        if (error is VirtualMachineError || error is ThreadDeath) throw error
        log.error(point, phase, error)
    }

    companion object {
        /** 沿类继承链遍历全部已声明字段 */
        fun fields(type: Class<*>): Sequence<Field> =
            generateSequence(type) { it.superclass }.flatMap { it.declaredFields.asSequence() }

        /** 读取实例字段值，字段不存在返回 null */
        fun read(obj: Any, name: String): Any? {
            val field = fields(obj.javaClass).firstOrNull { it.name == name } ?: return null
            field.isAccessible = true
            return field.get(obj)
        }

        /** 写入实例字段值，字段不存在返回 false */
        fun write(obj: Any, name: String, value: Any): Boolean {
            val field = fields(obj.javaClass).firstOrNull { it.name == name } ?: return false
            field.isAccessible = true
            field.set(obj, value)
            return true
        }

        /** 反射调用无参公开方法 */
        fun call(obj: Any, name: String): Any? = obj.javaClass.getMethod(name).invoke(obj)

        /** 从被 Hook 方法的真实返回类型反射取得 DRM_SUCCESS 枚举实例（8.3） */
        fun drmSuccess(method: Method): Any = requireNotNull(method.returnType.getField("DRM_SUCCESS").get(null))

        /** 将运行时 Class 转为 JVM 类型描述符 */
        fun descriptor(type: Class<*>): String = when {
            type.isArray -> type.name.replace('.', '/')
            !type.isPrimitive -> "L${type.name.replace('.', '/')};"
            else -> when (type.name) {
                "void" -> "V"
                "boolean" -> "Z"
                "byte" -> "B"
                "char" -> "C"
                "short" -> "S"
                "int" -> "I"
                "long" -> "J"
                "float" -> "F"
                "double" -> "D"
                else -> error("Unknown primitive: ${type.name}")
            }
        }
    }
}

package me.purainity.miuithemeextension.hook.core

/**
 * 瞬时 DRM 窗口（8.3）：
 * 按“进程级引用计数挂载、线程级帧栈授权”运行。每次进入都会压入一帧（包含未开启放行的嵌套调用），
 * 使递归子目录校验可以按类别独立决定放行或走真实 DRM；最后一个租借帧退出时立即逆序卸载临时 Hook。
 */
class ScopedHookWindow<T>(
    private val install: () -> List<() -> Unit>,
    private val onError: (Exception) -> Unit,
) {
    /** 单次调用压入的窗口帧 */
    class Frame<T> internal constructor(val value: T, internal val leased: Boolean)

    private val stack = object : ThreadLocal<ArrayList<Frame<T>>>() {
        override fun initialValue(): ArrayList<Frame<T>> = ArrayList()
    }
    private var references = 0
    private var removers = emptyList<() -> Unit>()

    /** 压入一帧；enabled 且首帧时触发临时 Hook 安装，安装失败自动降级为未租借帧 */
    fun enter(value: T, enabled: Boolean): Frame<T> {
        val leased = enabled && synchronized(this) {
            try {
                if (references == 0) {
                    removers = install().also { check(it.isNotEmpty()) }
                }
                references++
                true
            } catch (error: Exception) {
                onError(error)
                false
            }
        }
        return Frame(value, leased).also { requireNotNull(stack.get()).add(it) }
    }

    /** 返回当前线程栈顶已租借帧携带的值；栈空或栈顶未租借返回 null */
    fun current(): T? = requireNotNull(stack.get()).lastOrNull()?.takeIf { it.leased }?.value

    /** 弹出指定帧（重复调用幂等）；租借计数归零时逆序卸载所有临时 Hook */
    fun exit(frame: Frame<T>) {
        val frames = requireNotNull(stack.get())
        val index = frames.indexOfLast { it === frame }
        if (index < 0) return
        frames.removeAt(index)
        if (frames.isEmpty()) stack.remove()

        if (frame.leased) {
            synchronized(this) {
                references--
                if (references == 0) {
                    removers.asReversed().forEach { remove ->
                        try {
                            remove()
                        } catch (error: Exception) {
                            onError(error)
                        }
                    }
                    removers = emptyList()
                }
            }
        }
    }
}

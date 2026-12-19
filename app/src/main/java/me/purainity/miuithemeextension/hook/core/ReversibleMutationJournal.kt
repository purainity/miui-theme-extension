package me.purainity.miuithemeextension.hook.core

import me.purainity.miuithemeextension.config.ModuleConfig
import me.purainity.miuithemeextension.config.ResourceKind
import me.purainity.miuithemeextension.config.ResourcePolicy
import java.lang.ref.WeakReference

/**
 * 已改写宿主对象的回滚日志（8.7）：
 * 主题壁纸会复用详情页与推荐流内存模型，仅停止 Hook 无法撤回已经写入的“已购买/免费”字段。
 * 本类按对象身份弱引用记录首次改写前的原状，在对应开关关闭时立刻恢复原值且不妨碍 GC 回收。
 */
class ReversibleMutationJournal(private val onError: (Throwable) -> Unit = {}) {
    private data class Entry(
        val target: WeakReference<Any>,
        val productId: String,
        val kind: ResourceKind,
        val restore: (Any) -> Unit,
    )

    private val tracked = WeakIdentityMap<Unit>()
    private val entries = ArrayList<Entry>()

    /** 首次改写对象时登记还原动作；同一对象重复记录直接跳过以保留最初原值 */
    @Synchronized
    fun record(target: Any, productId: String, kind: ResourceKind, restore: (Any) -> Unit): Boolean {
        if (tracked[target] != null) return false
        tracked[target] = Unit
        entries += Entry(WeakReference(target), productId, kind, restore)
        return true
    }

    /** 还原当前配置不再允许解锁的对象，同时清理已被回收的条目 */
    @Synchronized
    fun restoreDisabled(config: ModuleConfig) {
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val target = entry.target.get()
            if (target == null) {
                iterator.remove()
                continue
            }
            if (!ResourcePolicy.allows(config, entry.productId, entry.kind)) {
                try {
                    entry.restore(target)
                } catch (error: Throwable) {
                    if (error is VirtualMachineError || error is ThreadDeath) throw error
                    onError(error)
                }
                tracked.remove(target)
                iterator.remove()
            }
        }
    }
}

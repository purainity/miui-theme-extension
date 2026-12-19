package me.purainity.miuithemeextension.hook.core

import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference

/**
 * 基于对象身份（=== 与 identityHashCode）的弱引用映射（8.1）：
 * 宿主数据模型可能重写 equals/hashCode 实现值相等，必须按对象本身身份跟踪，
 * 避免标签或原值快照误发给另一个值相等的实例。
 */
class WeakIdentityMap<V> {
    private val queue = ReferenceQueue<Any>()

    private class Key(value: Any, queue: ReferenceQueue<Any>? = null) : WeakReference<Any>(value, queue) {
        private val identity = System.identityHashCode(value)
        override fun hashCode(): Int = identity
        override fun equals(other: Any?): Boolean = this === other ||
            (other is Key && get() != null && get() === other.get())
    }

    private val values = HashMap<Key, V>()

    private fun purge() {
        while (true) {
            values.remove(queue.poll() ?: break)
        }
    }

    @Synchronized
    operator fun get(key: Any): V? {
        purge()
        return values[Key(key)]
    }

    @Synchronized
    operator fun set(key: Any, value: V) {
        purge()
        values[Key(key, queue)] = value
    }

    @Synchronized
    fun remove(key: Any): V? {
        purge()
        return values.remove(Key(key))
    }

    @Synchronized
    fun snapshot(): List<Pair<Any, V>> {
        purge()
        return values.mapNotNull { (key, value) -> key.get()?.let { it to value } }
    }
}

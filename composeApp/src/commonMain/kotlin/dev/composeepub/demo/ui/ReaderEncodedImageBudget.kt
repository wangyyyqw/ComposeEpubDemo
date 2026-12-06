package dev.composeepub.demo.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** 仅计普通可靠 Archive 的原字节及读取预留；不计像素、ZIP 暂存或 native 内存。 */
internal class ReaderEncodedImageBudget(private val limit: Long) {
    private data class Entry(val size: Long, val bytes: ByteArray?, val holds: Set<Hold>)
    private data class State(val used: Long = 0, val entries: Map<Any, Entry> = emptyMap())
    private val state = MutableStateFlow(State())

    val usedBytes: Long get() = state.value.used

    /** 准入不等待其它准备归还；先预留，再允许调用完整读取。 */
    fun reserve(size: Long): Hold? {
        val identity = Any()
        val hold = Hold(identity)
        while (true) {
            val current = state.value
            if (size <= 0 || size > limit - current.used) return null
            val next = State(current.used + size, current.entries + (identity to Entry(size, null, setOf(hold))))
            if (state.compareAndSet(current, next)) return hold
        }
    }

    /** 每次读取有自己的分配身份；同一分配的桥引用与真实任务 pin 只计一次。 */
    inner class Hold internal constructor(private val identity: Any) {
        val bytes: ByteArray?
            get() = state.value.entries[identity]?.takeIf { this in it.holds }?.bytes

        fun accept(bytes: ByteArray): Boolean {
            while (true) {
                val current = state.value
                val entry = current.entries[identity] ?: return false
                if (this !in entry.holds || bytes.isEmpty() || bytes.size > entry.size) return false
                check(entry.bytes == null)
                val next = current.copy(used = current.used - entry.size + bytes.size,
                    entries = current.entries + (identity to entry.copy(size = bytes.size.toLong(), bytes = bytes)))
                if (state.compareAndSet(current, next)) return true
            }
        }

        fun pin(): Hold? {
            val pin = Hold(identity)
            while (true) {
                val current = state.value
                val entry = current.entries[identity] ?: return null
                if (this !in entry.holds) return null
                val next = current.copy(entries = current.entries + (identity to entry.copy(holds = entry.holds + pin)))
                if (state.compareAndSet(current, next)) return pin
            }
        }

        fun close() {
            state.update { current ->
                val entry = current.entries[identity] ?: return@update current
                if (this !in entry.holds) return@update current
                val holds = entry.holds - this
                if (holds.isEmpty()) current.copy(used = current.used - entry.size, entries = current.entries - identity)
                else current.copy(entries = current.entries + (identity to entry.copy(holds = holds)))
            }
        }
    }
}

package dev.composeepub.demo.ui

import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.text.AnnotatedString
import dev.composeepub.demo.epub.EpubResolvedLink
import kotlinx.coroutines.flow.MutableStateFlow

data class PreparedReaderFootnote(
    val resolved: EpubResolvedLink,
    val fonts: ReaderFootnoteFonts?,
)

/** 只交付完成的文字投影；准备者与已提交组合分别保留字体来源。 */
class ReaderFootnoteFonts internal constructor(
    val text: AnnotatedString,
    private val release: () -> Unit,
) {
    private data class State(val preparing: Boolean = true, val references: Int = 1)
    private val state = MutableStateFlow(State())

    fun presentingLease(): PresentingLease? {
        while (true) {
            val current = state.value
            if (!current.preparing) return null
            if (state.compareAndSet(current, current.copy(references = current.references + 1))) {
                return PresentingLease()
            }
        }
    }

    /** 关闭准备引用不越过仍在呈现的组合，重复关闭不改变计数。 */
    fun close() {
        while (true) {
            val current = state.value
            if (!current.preparing) return
            val next = current.copy(preparing = false, references = current.references - 1)
            if (state.compareAndSet(current, next)) {
                if (next.references == 0) release()
                return
            }
        }
    }

    private fun releasePresenting() {
        while (true) {
            val current = state.value
            val next = current.copy(references = current.references - 1)
            if (state.compareAndSet(current, next)) {
                if (next.references == 0) release()
                return
            }
        }
    }

    inner class PresentingLease internal constructor() : RememberObserver {
        private val open = MutableStateFlow(true)
        fun close() { if (open.compareAndSet(true, false)) releasePresenting() }
        override fun onRemembered() = Unit
        override fun onForgotten() = close()
        override fun onAbandoned() = close()
    }
}

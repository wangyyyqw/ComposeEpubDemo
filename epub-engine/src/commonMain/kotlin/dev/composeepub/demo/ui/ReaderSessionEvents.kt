package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** 唯一持有导航代次与页面发布唤醒；推进代次时同步清理当前脚注。 */
internal class ReaderSessionEvents(private val onAdvance: () -> Unit) {
    private val publicationCounter = MutableStateFlow(0)
    val publications: Flow<Int> get() = publicationCounter

    var navigationVersion by mutableIntStateOf(0)
        internal set

    fun advanceNavigation() {
        onAdvance()
        navigationVersion++
        publicationCounter.value++
    }

    fun publishPages() {
        publicationCounter.value++
    }
}

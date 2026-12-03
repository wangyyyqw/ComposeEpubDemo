package dev.composeepub.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.composeepub.demo.search.ReaderSearch
import dev.composeepub.demo.search.ReaderSearchHit
import dev.composeepub.demo.search.ReaderSearchProgress
import dev.composeepub.demo.search.ReaderSearchSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class ReaderSearchState(
    val input: String = "",
    val query: String = "",
    val progress: ReaderSearchProgress = ReaderSearchProgress(emptyList(), 0, 0),
    val searching: Boolean = false,
    val resolving: ReaderSearchHit? = null,
    val error: String? = null,
)

/** 与单个阅读会话共同存活；输入、关闭及点选都有代次，过期异步结果没有发布或导航权限。 */
internal class ReaderSearchController(
    private val source: ReaderSearchSource,
    parentScope: CoroutineScope,
    private val debounceMillis: Long = 300,
) {
    private val lifetime = Job(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + lifetime)
    private var generation = 0
    private var scan: Job? = null
    private var selection: Job? = null
    private var selectionVersion = 0
    private var closed = false
    private var selectionRetry: (() -> Unit)? = null
    var state by mutableStateOf(ReaderSearchState())
        private set

    fun changeInput(value: String) = start(value, immediate = false)
    fun submit() = start(state.input, immediate = true)
    fun retry() { selectionRetry?.invoke() ?: submit() }

    fun select(hit: ReaderSearchHit, navigate: (String) -> Unit) {
        if (closed || !lifetime.isActive || hit !in state.progress.results) return
        selection?.cancel()
        source.clearSearchHighlight()
        val selected = ++selectionVersion
        val request = generation
        val version = source.searchNavigationVersion
        state = state.copy(resolving = hit, error = null)
        selectionRetry = null
        selection = scope.launch {
            try {
                val cfi = source.resolveSearchHit(hit)
                ensureActive()
                if (request != generation || selected != selectionVersion) return@launch
                state = state.copy(resolving = null)
                if (version != source.searchNavigationVersion) return@launch
                if (cfi == null) failSelection(hit, navigate) else {
                    navigate(cfi)
                    source.highlightSearchHit(hit, cfi)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                if (request == generation && selected == selectionVersion) {
                    if (version == source.searchNavigationVersion) failSelection(hit, navigate)
                    else state = state.copy(resolving = null)
                }
            }
        }
    }

    private fun failSelection(hit: ReaderSearchHit, navigate: (String) -> Unit) {
        state = state.copy(resolving = null, error = "此结果无法精确定位到可见原文，已保留原位置。")
        selectionRetry = { select(hit, navigate) }
    }

    /** 关闭浮层停止在途工作；已完成结果保留，重新进入可继续提交同一查询。 */
    fun dismiss() {
        generation++
        selectionVersion++
        scan?.cancel()
        selection?.cancel()
        selectionRetry = null
        state = state.copy(searching = false, resolving = null)
    }

    fun close() {
        closed = true
        dismiss()
        source.clearSearchHighlight()
        lifetime.cancel()
    }

    private fun start(input: String, immediate: Boolean) {
        if (closed || !lifetime.isActive) return
        source.clearSearchHighlight()
        generation++
        selectionVersion++
        val request = generation
        scan?.cancel()
        selection?.cancel()
        selectionRetry = null
        val query = input.trim()
        state = ReaderSearchState(input, query, searching = query.isNotEmpty())
        if (query.isEmpty()) return
        scan = scope.launch {
            try {
                if (!immediate) delay(debounceMillis)
                ReaderSearch(source).scan(query) { progress ->
                    if (request == generation) state = state.copy(progress = progress)
                }
                ensureActive()
                if (request == generation) state = state.copy(searching = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                if (request == generation) state = state.copy(searching = false, error = "搜索未完成，已保留扫描结果，请重试。")
            }
        }
    }
}

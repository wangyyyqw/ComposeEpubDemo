package dev.composeepub.demo.ui

import dev.composeepub.demo.layout.ReaderPage
import kotlin.time.TimeSource

/** 保留尚未送达的连续稳定页。发送成功后移交原列表，通道满时继续在同一列表追加。 */
internal class ReaderStablePageBuffer(private val priorityPage: Int?) {
    private var pages = mutableListOf<ReaderPage>()
    private var sent = 0
    private var lastDelivery = TimeSource.Monotonic.markNow()

    val remaining: List<ReaderPage> get() = pages

    fun addAll(added: List<ReaderPage>) {
        pages.addAll(added)
    }

    inline fun tryDeliver(immediate: () -> Boolean, send: (List<ReaderPage>) -> Boolean) {
        val atTarget = priorityPage != null && priorityPage in sent until (sent + pages.size)
        val due = sent == 0 || atTarget || pages.size >= 8 || immediate() || lastDelivery.elapsedNow().inWholeMilliseconds >= 48
        if (due && send(pages)) {
            sent += pages.size
            pages = mutableListOf()
            lastDelivery = TimeSource.Monotonic.markNow()
        }
    }
}

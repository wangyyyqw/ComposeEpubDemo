package dev.composeepub.demo.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 章节分页与恢复回填任务的所有权、取消和优先级；只有这里能登记或提升任务。 */
internal class ReaderSessionTasks {
    private val chapterJobs = mutableMapOf<Int, Job>()
    private val prefixJobs = mutableMapOf<Int, Job>()

    fun registerChapter(index: Int, job: Job) {
        chapterJobs[index] = job
    }

    fun registerPrefix(index: Int, job: Job) {
        prefixJobs[index] = job
    }

    fun isChapterOwner(index: Int, owner: Job?): Boolean = owner != null && chapterJobs[index] === owner

    fun isPrefixOwner(index: Int, owner: Job?): Boolean = owner != null && prefixJobs[index] === owner

    fun owns(index: Int, owner: Job?): Boolean = isChapterOwner(index, owner) || isPrefixOwner(index, owner)

    fun isPrefixActive(index: Int): Boolean = prefixJobs[index]?.isActive == true

    fun hasPrefixJobs(): Boolean = prefixJobs.isNotEmpty()

    fun removeChapter(index: Int, owner: Job?): Boolean =
        isChapterOwner(index, owner) && chapterJobs.remove(index) != null

    fun removePrefix(index: Int, owner: Job?): Boolean =
        isPrefixOwner(index, owner) && prefixJobs.remove(index) != null

    /** 回填完成后把同一个任务提升为章节主人，并返回待取消的旧任务。 */
    fun promotePrefix(index: Int, owner: Job): Job? {
        if (prefixJobs[index] !== owner) return null
        prefixJobs.remove(index)
        return chapterJobs.put(index, owner)
    }

    fun cancelChapter(index: Int) {
        chapterJobs.remove(index)?.cancel()
    }

    fun cancelPrefix(index: Int) {
        prefixJobs.remove(index)?.cancel()
    }

    fun cancelAll() {
        chapterJobs.values.toList().forEach { it.cancel() }
        prefixJobs.values.toList().forEach { it.cancel() }
        chapterJobs.clear()
        prefixJobs.clear()
    }

    fun cancelOutside(retained: Set<Int>) {
        chapterJobs.keys.filter { it !in retained }.forEach { index -> chapterJobs.remove(index)?.cancel() }
        prefixJobs.keys.filter { it !in retained }.forEach { index -> prefixJobs.remove(index)?.cancel() }
    }

    fun renderPriority(
        index: Int,
        currentChapter: Int,
        explicitChapter: Int?,
        navigationChapter: Int?,
        readingDirection: Int,
        noReadyPages: Boolean,
    ): Int {
        val preferred = currentChapter + (explicitChapter?.compareTo(currentChapter) ?: readingDirection)
        return when {
            index == navigationChapter || index == explicitChapter -> 3
            index == currentChapter -> 2
            index == preferred && noReadyPages -> 1
            else -> 0
        }
    }

    fun isUrgentTarget(index: Int, navigationChapter: Int?, explicitChapter: Int?): Boolean =
        index == navigationChapter || index == explicitChapter

    suspend fun closeFontLease(worker: Mutex, lease: BookFonts.ChapterLease?) {
        if (lease == null) return
        withContext(NonCancellable + Dispatchers.IO) { worker.withLock { lease.close() } }
    }
}

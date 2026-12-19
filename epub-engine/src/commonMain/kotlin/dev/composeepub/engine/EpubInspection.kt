package dev.composeepub.engine

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubOpenFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.IOException
import okio.Path

/** 正常、轻微修复、部分缺失、结构恢复或大面积缺章、不可读。 */
enum class EpubReadability { L0, L1, L2, L3, L4 }

class EpubIssue internal constructor(
    val code: String, val path: String, val message: String, val level: EpubReadability,
)

class EpubInspection internal constructor(
    val metadata: EpubMetadata?, val issues: List<EpubIssue>, val checkedChapters: Int,
) {
    val level: EpubReadability = issues.maxOfOrNull { it.level } ?: EpubReadability.L0
}

/** 默认检查包结构。深度检查逐章解析，不持有整书 DOM，不解码图片。 */
suspend fun inspectEpub(file: Path, checkChapters: Boolean = false): EpubInspection = withContext(Dispatchers.IO) {
    val book = try {
        EpubBook.open(file)
    } catch (error: IOException) {
        val code = (error as? EpubOpenFailure)?.code ?: "E_ARCHIVE"
        val issue = EpubIssue(code, file.name, error.message.orEmpty(), EpubReadability.L4)
        return@withContext EpubInspection(null, listOf(issue), 0)
    }
    try {
        val issues = mutableListOf<EpubIssue>()
        val count = if (checkChapters) book.chapters.size else 0
        for (i in 0 until count) {
            ensureActive()
            try {
                book.loadChapterWithCancellation(i) { ensureActive() }
            } catch (error: IOException) {
                issues += EpubIssue("E_CHAPTER", book.chapters[i].path, error.message.orEmpty(), EpubReadability.L2)
            }
        }
        if (issues.size > count / 2) {
            val level = if (issues.size == count) EpubReadability.L4 else EpubReadability.L3
            issues += EpubIssue("E_SPINE_DAMAGE", file.name, "${issues.size}/$count 个章节无法读取", level)
        }
        EpubInspection(EpubMetadata(book), book.issues + issues, count)
    } finally {
        book.close()
    }
}

package dev.composeepub.demo.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

internal sealed interface LibraryBookExportResult {
    data object Saved : LibraryBookExportResult
    data object Cancelled : LibraryBookExportResult
    data class Failed(val message: String) : LibraryBookExportResult
}

/** 只把书库已发布的原书路径交给平台保存器，不重写 EPUB 或修改书库状态。 */
internal class LibraryBookExport(
    private val library: LibraryStore,
    private val saveFile: suspend (Path, String) -> Boolean,
) {
    suspend fun export(requested: BookEntry): LibraryBookExportResult {
        return try {
            val current = library.books().firstOrNull { it.id == requested.id }
                ?: return LibraryBookExportResult.Failed("书籍不存在或已移除。")
            val source = library.bookPath(current)
            val available = withContext(Dispatchers.IO) { FileSystem.SYSTEM.metadataOrNull(source)?.isRegularFile }
            if (available != true) {
                return LibraryBookExportResult.Failed("原书文件不存在，无法导出。")
            }
            if (saveFile(source, epubExportFileName(current.title))) {
                LibraryBookExportResult.Saved
            } else {
                LibraryBookExportResult.Cancelled
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LibraryBookExportResult.Failed(
                error.message?.takeIf(String::isNotBlank)?.let { "保存失败：$it" } ?: "保存文件失败，请重试。",
            )
        }
    }
}

internal fun epubExportFileName(title: String): String {
    val safe = title
        .replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001f\\u007f]"), "_")
        .trim()
        .trimEnd('.', ' ')
        .take(64)
        .trimEnd('.', ' ')
        .ifBlank { "未命名书籍" }
    val reserved = Regex("^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?$", RegexOption.IGNORE_CASE)
    val normalized = if (reserved.matches(safe)) "_$safe" else safe
    return "$normalized.epub"
}

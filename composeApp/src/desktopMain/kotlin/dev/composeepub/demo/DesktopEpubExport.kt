package dev.composeepub.demo

import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FilenameFilter
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import javax.swing.JOptionPane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import okio.Path

internal suspend fun saveEpubWithDesktopPicker(owner: Frame, libraryDirectory: Path, source: Path, fileName: String): Boolean =
    withContext(Dispatchers.Swing) {
        val dialog = FileDialog(owner, "导出 EPUB", FileDialog.SAVE).apply {
            filenameFilter = FilenameFilter { _, name -> name.endsWith(".epub", ignoreCase = true) }
            file = fileName
        }
        val selected = try {
            dialog.isVisible = true
            dialog.files.firstOrNull() ?: return@withContext false
        } finally {
            dialog.dispose()
        }
        withContext(Dispatchers.IO) {
            exportDesktopEpub(libraryDirectory.toFile(), source.toFile(), selected) { target ->
                withContext(Dispatchers.Swing) {
                    JOptionPane.showConfirmDialog(owner, "确定替换已有文件「${target.name}」？", "导出 EPUB",
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION
                }
            }
        }
    }

/** 系统面板只确认原选择，追加扩展名后须按最终路径重新确认。 */
internal suspend fun exportDesktopEpub(
    libraryDirectory: File, source: File, selected: File, confirmReplacement: suspend (File) -> Boolean,
): Boolean {
    val target = if (selected.extension.equals("epub", ignoreCase = true)) selected
        else File(selected.parentFile, "${selected.name}.epub")
    val path = target.toPath().toAbsolutePath()
    val exists = Files.exists(path)
    // 目录别名和自动补齐的后缀都可能指向另一本书的原件。
    val destination = if (exists) path.toRealPath() else path.parent.toRealPath().resolve(path.fileName)
    val managed = destination.fileName.toString().equals("source.epub", ignoreCase = true) &&
        destination.startsWith(libraryDirectory.toPath().toRealPath())
    if (managed || exists && Files.isSameFile(source.toPath(), path)) throw IOException("不能覆盖书库中的原书文件")
    if (exists && target != selected && !confirmReplacement(target)) return false
    val temporary = Files.createTempFile(path.parent, ".epub-", ".tmp")
    try {
        Files.copy(source.toPath(), temporary, REPLACE_EXISTING)
        currentCoroutineContext().ensureActive()
        if (exists) Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
        else Files.move(temporary, path)
        return true
    } finally {
        Files.deleteIfExists(temporary)
    }
}

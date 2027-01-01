@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package dev.epubflux

import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.window.ComposeUIViewController
import dev.epubflux.library.epubFluxLibraryDirectory
import dev.epubflux.ui.PickedBook
import dev.epubflux.ui.PickedBookSelection
import dev.epubflux.ui.ReaderApp
import dev.epubflux.ui.planSkiaCover
import kotlin.coroutines.resume
import kotlin.native.ref.WeakReference
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import platform.Foundation.NSUUID
import platform.Foundation.NSFileManager
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UniformTypeIdentifiers.UTTypeEPUB
import platform.UniformTypeIdentifiers.UTTypePlainText
import platform.darwin.NSObject

fun createReaderViewController(): UIViewController {
    val picker = IosEpubPicker()
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true)
        .firstOrNull() as? String ?: error("无法取得应用支持目录")
    return ComposeUIViewController {
        ReaderApp(
            libraryDirectory = epubFluxLibraryDirectory(support.toPath()),
            pickBook = { null },
            planCoverDecode = ::planSkiaCover,
            decodeImage = { bytes -> runCatching { bytes.decodeToImageBitmap() }.getOrNull() },
            pickBooks = picker::pick,
            exportEpub = picker::export,
        )
    }.also { picker.host = WeakReference(it) }
}

private class IosEpubPicker : NSObject(), UIDocumentPickerDelegateProtocol {
    var host: WeakReference<UIViewController>? = null
    private var pending: CancellableContinuation<List<PickedBookSelection>?>? = null
    private var pendingExport: CancellableContinuation<Boolean>? = null

    suspend fun pick(): List<PickedBookSelection>? {
        val presenter = host?.get() ?: return null
        if (pending != null || pendingExport != null || presenter.presentedViewController != null) return null
        return suspendCancellableCoroutine { continuation ->
            pending = continuation
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeEPUB, UTTypePlainText), asCopy = true)
            picker.allowsMultipleSelection = true
            picker.delegate = this
            presenter.presentViewController(picker, animated = true, completion = null)
        }
    }

    suspend fun export(source: Path, fileName: String): Boolean {
        val presenter = host?.get() ?: return false
        if (pending != null || pendingExport != null || presenter.presentedViewController != null) return false
        val directory = NSTemporaryDirectory().toPath() / NSUUID().UUIDString
        val temporary = directory / fileName
        try {
            withContext(Dispatchers.IO) {
                FileSystem.SYSTEM.createDirectory(directory, mustCreate = true)
                FileSystem.SYSTEM.copy(source, temporary)
            }
            return suspendCancellableCoroutine { continuation ->
                pendingExport = continuation
                val url = NSURL.fileURLWithPath(temporary.toString())
                val picker = UIDocumentPickerViewController(forExportingURLs = listOf(url), asCopy = true)
                picker.delegate = this
                presenter.presentViewController(picker, animated = true, completion = null)
            }
        } finally {
            pendingExport = null
            withContext(NonCancellable + Dispatchers.IO) {
                FileSystem.SYSTEM.deleteRecursively(directory, mustExist = false)
            }
        }
    }

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        pendingExport?.let { it.resume(didPickDocumentsAtURLs.isNotEmpty()); return }
        // 导出取消后的迟到回调不能当成导入副本清理。
        if (pending == null) return
        val selections = didPickDocumentsAtURLs.mapNotNull { it as? NSURL }.map { url ->
            val name = url.lastPathComponent ?: "未命名 EPUB"
            val cleanup = {
                NSFileManager.defaultManager.removeItemAtURL(url, error = null)
                Unit
            }
            val path = url.path
            if (path == null) {
                PickedBookSelection(null, name, "无法读取文件", cleanup)
            } else {
                // 系统副本由书库导入边界消费，失败或取消时同样释放。
                PickedBookSelection(PickedBook(path.toPath(), name, cleanup), name)
            }
        }
        finish(selections)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        pendingExport?.let { it.resume(false); return }
        finish(null)
    }

    private fun finish(selections: List<PickedBookSelection>?) {
        val continuation = pending
        pending = null
        if (continuation == null) {
            selections.orEmpty().forEach(::releaseSelection)
        } else {
            continuation.resume(selections) { _, abandoned, _ -> abandoned.orEmpty().forEach(::releaseSelection) }
        }
    }

    private fun releaseSelection(selection: PickedBookSelection) {
        try {
            selection.release()
        } catch (_: Exception) {
            // 继续释放其他系统副本。
        }
    }
}

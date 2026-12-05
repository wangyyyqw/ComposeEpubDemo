@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package dev.composeepub.demo

import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.window.ComposeUIViewController
import dev.composeepub.demo.ui.PickedBook
import dev.composeepub.demo.ui.PickedBookSelection
import dev.composeepub.demo.ui.ReaderApp
import kotlin.native.ref.WeakReference
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.Path.Companion.toPath
import platform.Foundation.NSFileManager
import platform.Foundation.NSApplicationSupportDirectory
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
            libraryDirectory = support.toPath() / "ComposeEpubDemo" / "library",
            pickBook = { null },
            decodeImage = { bytes -> runCatching { bytes.decodeToImageBitmap() }.getOrNull() },
            pickBooks = picker::pick,
        )
    }.also { picker.host = WeakReference(it) }
}

private class IosEpubPicker : NSObject(), UIDocumentPickerDelegateProtocol {
    var host: WeakReference<UIViewController>? = null
    private var pending: CancellableContinuation<List<PickedBookSelection>?>? = null

    suspend fun pick(): List<PickedBookSelection>? {
        val presenter = host?.get() ?: return null
        if (pending != null || presenter.presentedViewController != null) return null
        return suspendCancellableCoroutine { continuation ->
            pending = continuation
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeEPUB, UTTypePlainText), asCopy = true)
            picker.allowsMultipleSelection = true
            picker.delegate = this
            presenter.presentViewController(picker, animated = true, completion = null)
        }
    }

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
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

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = finish(null)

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

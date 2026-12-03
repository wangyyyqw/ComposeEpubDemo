@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package dev.composeepub.demo

import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.window.ComposeUIViewController
import dev.composeepub.demo.ui.PickedBook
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
import platform.darwin.NSObject

fun createReaderViewController(): UIViewController {
    val picker = IosEpubPicker()
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true)
        .firstOrNull() as? String ?: error("无法取得应用支持目录")
    return ComposeUIViewController {
        ReaderApp(
            libraryDirectory = support.toPath() / "ComposeEpubDemo" / "library",
            pickBook = picker::pick,
            decodeImage = { bytes -> runCatching { bytes.decodeToImageBitmap() }.getOrNull() },
        )
    }.also { picker.host = WeakReference(it) }
}

private class IosEpubPicker : NSObject(), UIDocumentPickerDelegateProtocol {
    var host: WeakReference<UIViewController>? = null
    private var pending: CancellableContinuation<PickedBook?>? = null

    suspend fun pick(): PickedBook? {
        val presenter = host?.get() ?: return null
        if (pending != null || presenter.presentedViewController != null) return null
        return suspendCancellableCoroutine { continuation ->
            pending = continuation
            val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeEPUB), asCopy = true)
            picker.delegate = this
            presenter.presentViewController(picker, animated = true, completion = null)
        }
    }

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
        // 系统副本交给书库导入边界，成功、失败或取消后均释放。
        val book = url?.path?.let { path ->
            PickedBook(path.toPath(), url.lastPathComponent ?: path.substringAfterLast('/')) {
                NSFileManager.defaultManager.removeItemAtURL(url, error = null)
            }
        }
        finish(book)
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = finish(null)

    private fun finish(book: PickedBook?) {
        val continuation = pending
        pending = null
        if (continuation == null) {
            book?.cleanup?.invoke()
        } else {
            continuation.resume(book) { _, abandonedBook, _ -> abandonedBook?.cleanup?.invoke() }
        }
    }
}

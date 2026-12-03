@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package dev.composeepub.demo.ui

import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import okio.Buffer
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionResponseAllow
import platform.Foundation.NSURLSessionResponseCancel
import platform.Foundation.NSURLSessionResponseDisposition
import platform.Foundation.NSURLSessionTask
import platform.Foundation.getBytes
import platform.darwin.NSObject

internal actual suspend fun fetchReaderImage(url: String, policy: ReaderImagePolicy): ByteArray? =
    withTimeoutOrNull(policy.timeoutMillis) {
        suspendCancellableCoroutine { continuation ->
            val call = IosImageCall(url, policy, continuation)
            continuation.invokeOnCancellation { call.cancel() }
            call.start()
        }
    }

/** 所有任务状态与数据只在同一串行 delegate 队列上访问，取消仅排队切换终态。 */
private class IosImageCall(
    private val address: String,
    private val policy: ReaderImagePolicy,
    private val continuation: CancellableContinuation<ByteArray?>,
) : NSObject(), NSURLSessionDataDelegateProtocol {
    private val queue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 }
    private val bytes = Buffer()
    private var session: NSURLSession? = null
    private var task: NSURLSessionDataTask? = null
    private var finished = false
    private var redirects = 0

    fun start() = queue.addOperationWithBlock {
        val url = NSURL.URLWithString(address)
        if (!continuation.isActive || !url.allowed()) {
            finish(null)
        } else {
            val configuration = NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
                timeoutIntervalForRequest = policy.timeoutMillis / 1000.0
                timeoutIntervalForResource = policy.timeoutMillis / 1000.0
                waitsForConnectivity = false
                URLCache = null
                HTTPCookieStorage = null
                URLCredentialStorage = null
                requestCachePolicy = NSURLRequestReloadIgnoringLocalCacheData
                HTTPAdditionalHeaders = mapOf("Accept" to "image/*")
            }
            session = NSURLSession.sessionWithConfiguration(configuration, this, queue)
            task = session?.dataTaskWithURL(checkNotNull(url))
            task?.resume()
        }
    }

    fun cancel() = queue.addOperationWithBlock {
        task?.cancel()
        finish(null)
    }

    @ObjCSignatureOverride
    override fun URLSession(
        session: NSURLSession,
        task: NSURLSessionTask,
        willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest,
        completionHandler: (NSURLRequest?) -> Unit,
    ) {
        if (finished || !continuation.isActive || redirects >= policy.maxRedirects || !newRequest.URL.allowed()) {
            completionHandler(null)
            finish(null)
        } else {
            redirects++
            completionHandler(newRequest)
        }
    }

    @ObjCSignatureOverride
    override fun URLSession(
        session: NSURLSession,
        dataTask: NSURLSessionDataTask,
        didReceiveResponse: NSURLResponse,
        completionHandler: (NSURLSessionResponseDisposition) -> Unit,
    ) {
        val response = didReceiveResponse as? NSHTTPURLResponse
        if (finished || !continuation.isActive || response == null || response.statusCode != 200L || response.expectedContentLength > policy.maxImageBytes) {
            completionHandler(NSURLSessionResponseCancel)
            finish(null)
        } else {
            completionHandler(NSURLSessionResponseAllow)
        }
    }

    @ObjCSignatureOverride
    override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
        if (finished) return
        if (!continuation.isActive || didReceiveData.length > (policy.maxImageBytes - bytes.size).toULong()) {
            finish(null)
            return
        }
        val chunk = ByteArray(didReceiveData.length.toInt())
        if (chunk.isNotEmpty()) chunk.usePinned { didReceiveData.getBytes(it.addressOf(0), didReceiveData.length) }
        bytes.write(chunk)
    }

    @ObjCSignatureOverride
    override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
        if (!finished) finish(if (didCompleteWithError == null) bytes.readByteArray() else null)
    }

    private fun finish(result: ByteArray?) {
        if (finished) return
        finished = true
        bytes.clear()
        session?.invalidateAndCancel()
        session = null
        task = null
        if (continuation.isActive) continuation.resume(result)
    }
}

private fun NSURL?.allowed(): Boolean = this != null && !host.isNullOrEmpty() &&
    (scheme.equals("https", ignoreCase = true) || scheme.equals("http", ignoreCase = true))

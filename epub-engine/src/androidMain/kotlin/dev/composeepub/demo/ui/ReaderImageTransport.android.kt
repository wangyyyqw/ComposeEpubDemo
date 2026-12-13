package dev.composeepub.demo.ui

import android.security.NetworkSecurityPolicy
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer

internal actual suspend fun fetchReaderImage(url: String, policy: ReaderImagePolicy): ByteArray? =
    withTimeoutOrNull(policy.timeoutMillis) {
        suspendCancellableCoroutine { continuation ->
            val call = JvmImageCall(url, policy, continuation)
            continuation.invokeOnCancellation { call.cancel() }
            Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { call.run() })
        }
    }

/** 阻塞系统传输不占用调用方协程；取消立即停止发布，关闭连接在 IO 线程尽力执行。 */
private class JvmImageCall(
    private val address: String,
    private val policy: ReaderImagePolicy,
    private val continuation: CancellableContinuation<ByteArray?>,
) {
    private val deadline = System.nanoTime() + policy.timeoutMillis.coerceAtMost(Int.MAX_VALUE.toLong()) * 1_000_000
    private val connection = AtomicReference<HttpURLConnection?>()
    private val input = AtomicReference<InputStream?>()

    fun run() {
        val bytes = try {
            download()
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        } finally {
            release()
        }
        continuation.resume(bytes)
    }

    fun cancel() {
        // DNS 等系统阻塞不保证瞬时结束；终态由 continuation 保证，永不发布迟到结果。
        Dispatchers.IO.dispatch(EmptyCoroutineContext, Runnable { release() })
    }

    private fun download(): ByteArray? {
        var url = URL(address)
        for (redirect in 0..policy.maxRedirects) {
            val timeout = remainingMillis()
            if (url.protocol != "http" && url.protocol != "https") return null
            if (url.protocol == "http" && !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(url.host)) return null
            val current = url.openConnection() as HttpURLConnection
            connection.set(current)
            try {
                current.instanceFollowRedirects = false
                current.useCaches = false
                current.connectTimeout = timeout
                current.readTimeout = timeout
                current.setRequestProperty("Accept", "image/*")
                remainingMillis()
                val status = current.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    if (redirect == policy.maxRedirects) return null
                    val location = current.getHeaderField("Location") ?: return null
                    url = URL(url, location.substringBefore('#'))
                    continue
                }
                if (status != 200 || current.contentLengthLong > policy.maxImageBytes) return null
                return readBody(current)
            } finally {
                release()
            }
        }
        return null
    }

    private fun readBody(current: HttpURLConnection): ByteArray? {
        val stream = current.inputStream
        input.set(stream)
        val bytes = Buffer()
        val chunk = ByteArray(8192)
        while (true) {
            current.readTimeout = remainingMillis()
            val count = stream.read(chunk)
            if (count == -1) return bytes.readByteArray()
            if (bytes.size + count > policy.maxImageBytes) return null
            bytes.write(chunk, 0, count)
        }
    }

    private fun remainingMillis(): Int {
        val nanos = deadline - System.nanoTime()
        if (!continuation.isActive || nanos <= 0) throw InterruptedIOException("图片读取已取消或超时")
        return (nanos / 1_000_000 + 1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun release() {
        connection.getAndSet(null)?.disconnect()
        try { input.getAndSet(null)?.close() } catch (_: java.io.IOException) { /* 关闭中断不再重试。 */ }
    }
}

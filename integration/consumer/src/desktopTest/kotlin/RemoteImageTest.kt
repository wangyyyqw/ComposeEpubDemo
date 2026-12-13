import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import com.sun.net.httpserver.HttpServer
import dev.composeepub.engine.*
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private const val url = "https://images.invalid/a.png"
private const val remoteBody = """<p>图<img width="20" height="10" src="$url#位置"/></p>"""
private val decoded = IntSize(20, 10)

class RemoteImageTest {
    @Test
    fun 默认传输限制重定向且离线或宿主拒绝时不连接() {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/redirect") { exchange ->
            calls.incrementAndGet()
            exchange.responseHeaders.add("Location", "/image")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/image") { exchange ->
            calls.incrementAndGet()
            exchange.sendResponseHeaders(200, 1)
            exchange.responseBody.use { it.write(1) }
        }
        server.start()
        try {
            val body = remoteBody.replace(url, "http://127.0.0.1:${server.address.port}/redirect")
            withFixture(firstBody = body) { file, cache ->
                runBlocking {
                    val base = desktopEpubEngine(cache)
                    suspend fun request(sources: EpubImageSources, redirects: Int = 0) =
                        base.withImages(EpubImageOptions(EpubImageDecoder(decode = { ImageBitmap(20, 10) }),
                            EpubImageCache(maxBytes = 0), EpubImageLimits(maxRedirects = redirects), sources))
                            .firstImageSize(file)
                    assertNull(request(EpubImageSources(remote = EpubRemoteMode.Disabled)))
                    assertNull(request(EpubImageSources(remote = EpubRemoteMode.CacheOnly)))
                    assertNull(request(EpubImageSources(loadRemote = { null })))
                    assertEquals(0, calls.get())
                    assertNull(request(EpubImageSources()))
                    assertEquals(1, calls.get())
                    assertEquals(decoded, request(EpubImageSources(), redirects = 1))
                    assertEquals(3, calls.get())
                }
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun 条目与字节上限分别淘汰旧图片() = withFixture(
        firstBody = remoteBody, secondBody = remoteBody.replace("a.png", "b.png"),
    ) { file, cache ->
        runBlocking {
            val limits = listOf(EpubImageCache(cache / "count", maxEntries = 1), EpubImageCache(cache / "size", maxBytes = 3))
            for (disk in limits) {
                val options = EpubImageOptions(
                    decoder = EpubImageDecoder(decode = { ImageBitmap(20, 10) }),
                    cache = disk,
                    sources = EpubImageSources(loadRemote = { byteArrayOf(1, 2) }),
                )
                desktopEpubEngine(cache).withImages(options).read(EpubReadingRequest(file)) { book ->
                    assertTrue(book.layout(320, 360).data.images.single().bitmap != null)
                    assertTrue(book.goToChapter(1).data.images.single().bitmap != null)
                }
                assertEquals(1, disk.directory?.toFile()?.listFiles()?.size)
            }
        }
    }

    @Test
    fun 独立目录跨会话复用且禁用与只读模式均不调用加载器() = withFixture(
        firstBody = remoteBody,
    ) { file, cache ->
        runBlocking {
            val directory = cache.parent!! / "remote"
            var calls = 0
            var decodes = 0
            val options = EpubImageOptions(
                decoder = EpubImageDecoder(decode = { decodes++; ImageBitmap(20, 10) }),
                cache = EpubImageCache(directory, maxBytes = 4, maxEntries = 1),
                limits = EpubImageLimits(maxImageBytes = 5, maxRedirects = 0),
                sources = EpubImageSources(loadRemote = { request ->
                    calls++
                    assertEquals(url, request.url)
                    assertEquals(0, request.limits.maxRedirects)
                    byteArrayOf(1, 2, 3, 4)
                }),
            )
            suspend fun open(mode: EpubRemoteMode): IntSize? {
                val engine = desktopEpubEngine(cache).withImages(options.copy(sources = options.sources.copy(remote = mode)))
                return engine.firstImageSize(file)
            }
            assertNull(open(EpubRemoteMode.CacheOnly))
            assertEquals(decoded, open(EpubRemoteMode.Online))
            assertEquals(1, directory.toFile().listFiles()?.size)
            assertFalse(cache.toFile().exists())
            assertNull(open(EpubRemoteMode.Disabled))
            assertEquals(1, decodes)
            assertEquals(decoded, open(EpubRemoteMode.CacheOnly))
            assertEquals(decoded, open(EpubRemoteMode.Online))
            assertEquals(1, calls)
        }
    }

    @Test
    fun 零缓存不读已有文件也不覆写() = withFixture(firstBody = remoteBody) { file, cache ->
        runBlocking {
            var calls = 0
            val options = EpubImageOptions(
                decoder = EpubImageDecoder(decode = { bytes -> ImageBitmap(bytes.first().toInt(), 10) }),
                sources = EpubImageSources(loadRemote = { byteArrayOf((++calls).toByte()) }),
            )
            val engine = desktopEpubEngine(cache)
            assertEquals(IntSize(1, 10), engine.withImages(options).firstImageSize(file))
            val disabled = options.copy(cache = EpubImageCache(maxEntries = 0))
            assertEquals(IntSize(2, 10), engine.withImages(disabled).firstImageSize(file))
            assertEquals(IntSize(1, 10), engine.withImages(options).firstImageSize(file))
            assertEquals(2, calls)
        }
    }

    @Test
    fun 拒绝超限响应且加载失败与超时不落盘() = withFixture(firstBody = remoteBody) { file, cache ->
        runBlocking {
            withTimeout(10_000) {
                var decodes = 0
                val options = EpubImageOptions(
                    decoder = EpubImageDecoder(decode = { decodes++; ImageBitmap(20, 10) }),
                    limits = EpubImageLimits(maxImageBytes = 3, timeoutMillis = 100),
                )
                suspend fun attempt(load: suspend (EpubRemoteImageRequest) -> ByteArray?) {
                    val sources = EpubImageSources(loadRemote = load)
                    assertNull(desktopEpubEngine(cache).withImages(options.copy(sources = sources)).firstImageSize(file))
                }
                attempt { byteArrayOf(1, 2, 3, 4) }
                attempt { null }
                attempt { throw IOException("不可用") }
                attempt { awaitCancellation() }
                assertEquals(0, decodes)
                assertFalse(cache.toFile().exists())
            }
        }
    }

    @Test
    fun 关闭阅读会话会撤回未完成的远程加载() = withFixture(firstBody = remoteBody) { file, cache ->
        runBlocking {
            withTimeout(10_000) {
                val started = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                val sources = EpubImageSources(loadRemote = {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                })
                val engine = desktopEpubEngine(cache).withImages(EpubImageOptions(sources = sources))
                val load = async { engine.firstImageSize(file) }
                started.await()
                load.cancelAndJoin()
                assertTrue(stopped.isCompleted)
                assertFalse(cache.toFile().exists())
            }
        }
    }
}

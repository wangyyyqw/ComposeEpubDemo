package dev.composeepub.demo.ui

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 普通显示盒图片分阶段桌面耗时样本；只报告统计值，不设置设备相关阈值。 */
class ReaderImageDeliveryBenchmarkTest {
    @Test
    fun 首屏位置与章尾多图交付并报告新书图片头探测耗时() {
        val entries = imageDeliveryEntries()
        val paths = deliveryImagePaths
        val control = measureDeliverySamples(imageDeliveryEntries(includeTail = false), listOf("first.png"))
        val delivery = measureDeliverySamples(entries, paths)
        val newBookHeaderProbes = measureNewBookHeaderSamples(entries, paths)

        assertEquals(SampleCount, delivery.size)
        assertEquals(SampleCount, newBookHeaderProbes.size)
        println("EPUB_IMAGE_DELIVERY sameFirstScreenNoTail firstPosition=${latencySummary(control.map { it.firstPositionMs })}")
        println("EPUB_IMAGE_DELIVERY tailImages firstPosition=${latencySummary(delivery.map { it.firstPositionMs })}")
        println("EPUB_IMAGE_DELIVERY allImagesBound=${latencySummary(delivery.map { it.allImagesBoundMs })}")
        println("EPUB_IMAGE_DELIVERY sameFirstScreenNoTail allImagesBound=${latencySummary(control.map { it.allImagesBoundMs })}")
        println("EPUB_IMAGE_DELIVERY lastPagePixelReadback=${latencySummary(delivery.map { it.lastPagePixelMs })}")
        println("EPUB_IMAGE_DELIVERY newBookHeaders=${latencySummary(newBookHeaderProbes)} paths=${paths.size}")
    }

    private fun measureDeliverySamples(entries: Map<String, ByteArray>, paths: List<String>): List<ImageDeliverySample> {
        val samples = mutableListOf<ImageDeliverySample>()
        withEpubBook(entries) { book -> runBlocking {
            sampleDelivery(book, paths) // 排除预热。
            repeat(SampleCount) { samples += sampleDelivery(book, paths) }
        } }
        return samples
    }

    private fun measureNewBookHeaderSamples(entries: Map<String, ByteArray>, paths: List<String>): List<Double> {
        val samples = mutableListOf<Double>()
        repeat(SampleCount + 1) { round ->
            withEpubBook(entries) { newBook ->
                val started = System.nanoTime()
                for (path in paths) {
                    val facts = newBook.probeImageResource("OPS/$path")
                    assertTrue(facts.entryExists == true && facts.headerReadable == true)
                }
                if (round > 0) samples += elapsedMillis(started)
            }
        }
        return samples
    }

    private suspend fun sampleDelivery(book: EpubBook, paths: List<String>): ImageDeliverySample {
        val directory = displayBoxCacheDirectory()
        val decoded = AtomicInteger()
        val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = { bytes, width ->
            decoded.incrementAndGet()
            sampleDisplayBoxBitmap(bytes, width)
        })
        val firstPosition = CompletableDeferred<Double>()
        var sample: ImageDeliverySample? = null
        try {
            var started = 0L
            coroutineScope {
                withDisplayBoxSession(book, resources, onPositionChanged = {
                    if (started != 0L) firstPosition.complete(elapsedMillis(started))
                }) { reader, measurer ->
                    started = System.nanoTime()
                    reader.setViewport(IntSize(200, 120), measurer)
                    val firstPositionMs = withTimeout(5_000) { firstPosition.await() }
                    assertTrue(reader.currentPage?.images?.any { it.bitmap != null } == true,
                        "首屏位置通知时，首屏图片应已完成显示盒绑定")
                    val pages = awaitDisplayBoxChapter(reader)
                    val readyMs = elapsedMillis(started)
                    val lastPage = pages.last { it.images.isNotEmpty() }
                    assertEquals(paths.last(), assertNotNull(lastPage.images.single().resourcePath).substringAfterLast('/'))
                    checkImagePixels(lastPage)
                    val lastPagePixelMs = elapsedMillis(started)
                    val visible = pages.flatMap { it.images }.filter { it.bitmap != null }
                        .map { assertNotNull(it.resourcePath).substringAfterLast('/') }.toSet()
                    assertTrue(visible.containsAll(paths), "所有正文图完成前不能结束样本")
                    assertEquals(paths.size, decoded.get(), "各图片路径应各完成一次采样解码")
                    sample = ImageDeliverySample(firstPositionMs, readyMs, lastPagePixelMs)
                }
            }
            return assertNotNull(sample)
        } finally {
            resources.close()
            resources.awaitClosed()
            removeDisplayBoxCache(directory)
        }
    }

    // 终点包含桌面光栅化、PNG 编解码和像素回读，不能视作真机屏幕呈现时间。
    private fun checkImagePixels(page: ReaderPage) {
        val rect = page.images.single().contentRect
        val pixels = paintDisplayBoxPage(page)
        val y = rect.center.y.toInt()
        assertEquals(0xff386641.toInt(), pixels.getRGB((rect.left + rect.width / 4).toInt(), y))
        assertEquals(0xff7353a5.toInt(), pixels.getRGB((rect.right - rect.width / 4).toInt(), y))
    }

    private data class ImageDeliverySample(
        val firstPositionMs: Double, val allImagesBoundMs: Double, val lastPagePixelMs: Double,
    )

    private fun elapsedMillis(started: Long) = (System.nanoTime() - started) / 1_000_000.0

    private fun latencySummary(samples: List<Double>): String {
        val sorted = samples.sorted()
        val p50 = sorted[(sorted.lastIndex) / 2]
        val p95 = sorted[(ceil(sorted.size * .95).toInt() - 1).coerceIn(sorted.indices)]
        return "n=${sorted.size},p50=${"%.3f".format(p50)}ms,p95=${"%.3f".format(p95)}ms,max=${"%.3f".format(sorted.last())}ms"
    }

    private companion object {
        const val SampleCount = 11
        val deliveryImagePaths = listOf("first.png", "tail-1.png", "tail-2.png", "tail-3.png", "tail-4.png")

        fun imageDeliveryEntries(includeTail: Boolean = true): Map<String, ByteArray> {
            val paths = if (includeTail) deliveryImagePaths else listOf("first.png")
            val body = buildString {
                append("<img src='first.png' style='display:block;width:48px;height:32px;break-after:page'/>")
                repeat(5) { append("<p style='break-after:page'>首屏之后的第${it + 1}页正文</p>") }
                if (includeTail) deliveryImagePaths.drop(1).forEach { path ->
                    append("<img src='$path' style='display:block;width:48px;height:32px;break-after:page'/>")
                }
            }
            val entries = displayBoxEntries(DisplayBoxBookSpec(body, picture = displayBoxPng(160, 96))).toMutableMap()
            val items = paths.mapIndexed { index, path ->
                "<item id='image$index' href='$path' media-type='image/png'/>"
            }.joinToString("")
            entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
                .replace("</manifest>", "$items</manifest>").encodeToByteArray()
            for (path in paths) entries["OPS/$path"] = displayBoxPng(160, 96)
            return entries
        }
    }
}

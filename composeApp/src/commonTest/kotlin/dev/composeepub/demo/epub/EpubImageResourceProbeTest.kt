package dev.composeepub.demo.epub

import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpubImageResourceProbeTest {
    @Test
    fun `归档键探测不按唯一文件名误命中其他目录slim且通用资源仍能恢复`() {
        val image = pngHeader(4, 8)
        withEpubBook(entries("OPS/cover~slim.png" to image)) { book ->
            val absent = book.probeImageResource("cover~slim.png")
            assertEquals("cover~slim.png", absent.sourceKey)
            assertEquals(false, absent.entryExists)
            assertNull(absent.headerReadable)
            assertNull(absent.intrinsicSize)
            assertNull(absent.uncompressedBytes)
            assertContentEquals(image, book.readResource("cover~slim.png"))
            assertContentEquals(image, book.readResource("OPS/wrong/cover~slim.png"))

            val actual = book.probeImageResource("/OPS/cover~slim.png")
            assertEquals("OPS/cover~slim.png", actual.sourceKey)
            assertEquals(true, actual.entryExists)
            assertEquals(true, actual.headerReadable)
            assertEquals(IntSize(4, 8), actual.intrinsicSize)
            assertEquals(image.size.toLong(), actual.uncompressedBytes)
        }
    }

    @Test
    fun `探测保留完整路径的唯一大小写恢复但不跨目录恢复`() {
        val image = pngHeader(12, 8)
        withEpubBook(entries("OPS/images/Cover.png" to image)) { book ->
            val actual = book.probeImageResource("ops/IMAGES/cover.PNG")
            assertEquals("OPS/images/Cover.png", actual.sourceKey)
            assertEquals(true, actual.entryExists)
            assertEquals(IntSize(12, 8), actual.intrinsicSize)
            assertEquals(false, book.probeImageResource("OPS/wrong/Cover.png").entryExists)
            assertContentEquals(image, book.readResource("OPS/wrong/Cover.png"))
        }
    }

    @Test
    fun `精确键优先且完整路径大小写冲突仍不猜测`() {
        withEpubBook(entries(
            "OPS/images/Cover.png" to pngHeader(4, 8),
            "OPS/images/cover.png" to pngHeader(12, 8),
        )) { book ->
            assertEquals(IntSize(4, 8), book.probeImageResource("OPS/images/Cover.png").intrinsicSize)
            assertEquals(IntSize(12, 8), book.probeImageResource("OPS/images/cover.png").intrinsicSize)
            assertEquals(false, book.probeImageResource("ops/images/COVER.PNG").entryExists)
            assertEquals(false, book.probeImageResource("../../../Cover.png").entryExists)
        }
    }

    private fun entries(vararg images: Pair<String, ByteArray>): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to """
            <package version="3.0"><manifest>
              <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
            </manifest><spine><itemref idref="chapter"/></spine></package>
        """.trimIndent(),
        "OPS/chapter.xhtml" to "<html><body><img src='cover.png'/></body></html>",
    ).mapValues { (_, text) -> text.encodeToByteArray() } + images

    private fun pngHeader(width: Int, height: Int): ByteArray = ByteArray(24).also { bytes ->
        bytes[0] = 0x89.toByte()
        bytes[1] = 0x50
        bytes[2] = 0x4e
        bytes[19] = width.toByte()
        bytes[23] = height.toByte()
    }
}

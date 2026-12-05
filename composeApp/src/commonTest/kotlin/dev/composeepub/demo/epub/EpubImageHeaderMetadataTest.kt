package dev.composeepub.demo.epub

import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException

class EpubImageHeaderMetadataTest {
    @Test
    fun `PNG原始宽高不依赖像素解码`() {
        val bytes = ByteArray(24)
        bytes[0] = 0x89.toByte(); bytes[1] = 0x50; bytes[2] = 0x4e
        bytes[18] = 4; bytes[19] = 18 // 1042
        bytes[22] = 8; bytes[23] = 0xf5.toByte() // 2293
        assertEquals(IntSize(1042, 2293), readEpubImageSize(bytes))
        assertNull(readEpubImageSize(bytes.copyOf(23)))
        bytes[16] = 0x80.toByte()
        // IntSize 无法表达冻结 Dart 无符号宽度；明确回退，不溢出为负数。
        assertNull(readEpubImageSize(bytes))
    }

    @Test
    fun `GIF与BMP沿用冻结的两个16位小端尺寸`() {
        val gif = ByteArray(10)
        "GIF".encodeToByteArray().copyInto(gif)
        gif[6] = 0x34; gif[7] = 0x12; gif[8] = 0x78; gif[9] = 0x56
        assertEquals(IntSize(4660, 22136), readEpubImageSize(gif))
        val bmp = ByteArray(26)
        "BM".encodeToByteArray().copyInto(bmp)
        bmp[18] = 0x70; bmp[19] = 0x11; bmp[20] = 1; bmp[22] = 2
        assertEquals(IntSize(4464, 2), readEpubImageSize(bmp))
    }

    @Test
    fun `WebP三种冻结分支给出字面尺寸`() {
        val extended = webp("VP8X")
        extended[24] = 1; extended[27] = 2
        assertEquals(IntSize(2, 3), readEpubImageSize(extended))
        extended[24] = 0x56; extended[25] = 0x34; extended[26] = 0x12
        extended[27] = 0xcd.toByte(); extended[28] = 0xab.toByte(); extended[29] = 1
        assertEquals(IntSize(0x123457, 0x1abce), readEpubImageSize(extended))
        val lossy = webp("VP8 ")
        lossy[23] = 0x9d.toByte(); lossy[24] = 1; lossy[25] = 0x2a
        lossy[26] = 4; lossy[28] = 5
        assertEquals(IntSize(4, 5), readEpubImageSize(lossy))
        val lossless = webp("VP8L")
        lossless[20] = 0x2f; lossless[21] = 1; lossless[22] = 0x80.toByte()
        assertEquals(IntSize(2, 3), readEpubImageSize(lossless))
        lossless[20] = 0
        assertNull(readEpubImageSize(lossless))
    }

    @Test
    fun `JPEG分段前进并读取SOF而不读取完整像素`() {
        val bytes = jpeg(6)
        bytes[2] = 0xff.toByte(); bytes[3] = 0xe0.toByte()
        // 零长度坏段仍按冻结规则前进两个字节，不死循环。
        assertEquals(IntSize(600, 800), readEpubImageSize(bytes))
    }

    @Test
    fun `JPEG每轮接受调用期取消且不吞原异常`() {
        val bytes = jpeg(1000)
        val cancelled = CancellationException("停止图片头扫描")
        var checks = 0
        val caught = assertFailsWith<CancellationException> {
            readEpubImageSize(bytes) { if (++checks == 12) throw cancelled }
        }
        assertSame(cancelled, caught)
        assertEquals(12, checks)
        assertEquals(IntSize(600, 800), readEpubImageSize(bytes))
    }

    @Test
    fun `JPEG的SOF在256KiB之外时不扫描且SVG不冒充尺寸`() {
        assertEquals(IntSize(600, 800), readEpubImageSize(jpeg(EPUB_IMAGE_HEADER_BYTES - 12)))
        assertNull(readEpubImageSize(jpeg(EPUB_IMAGE_HEADER_BYTES + 1)))
        assertNull(readEpubImageSize("<svg width='600' height='800'/>".encodeToByteArray()))
        assertNull(readEpubImageSize(byteArrayOf(0, 1, 2)))
    }

    @Test
    fun `截断签名零尺寸和越界JPEG段均不抛异常`() {
        val formats = listOf(webp("VP8X"), webp("VP8 "), webp("VP8L"), jpeg(6),
            ByteArray(26).also { "BM".encodeToByteArray().copyInto(it) },
            ByteArray(10).also { "GIF".encodeToByteArray().copyInto(it) })
        for (format in formats) for (length in 0 until minOf(10, format.size)) {
            assertNull(readEpubImageSize(format.copyOf(length)))
        }
        val invalid = jpeg(6)
        invalid[2] = 0xff.toByte(); invalid[3] = 0xe1.toByte()
        invalid[4] = 0xff.toByte(); invalid[5] = 0xff.toByte()
        assertNull(readEpubImageSize(invalid))
        assertNull(readEpubImageSize(ByteArray(24).also {
            it[0] = 0x89.toByte(); it[1] = 0x50; it[2] = 0x4e
        }))
        assertNull(readEpubImageSize(jpeg(6).also { it[13] = 0; it[14] = 0 }))
    }
}

private fun webp(chunk: String): ByteArray = ByteArray(30).also {
    "RIFF".encodeToByteArray().copyInto(it)
    "WEBP".encodeToByteArray().copyInto(it, 8)
    chunk.encodeToByteArray().copyInto(it, 12)
}

private fun jpeg(offset: Int): ByteArray = ByteArray(offset + 12).also {
    it[0] = 0xff.toByte(); it[1] = 0xd8.toByte()
    it[offset] = 0xff.toByte(); it[offset + 1] = 0xc0.toByte()
    it[offset + 2] = 0; it[offset + 3] = 8; it[offset + 4] = 8
    it[offset + 5] = 3; it[offset + 6] = 0x20
    it[offset + 7] = 2; it[offset + 8] = 0x58
}

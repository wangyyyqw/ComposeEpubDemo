package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.FontStyle
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class ApplicationFontSupplyTest {
    @Test
    fun `字体按需读取并验证内容而非文件名`() {
        val bytes = applicationSfnt(1)
        var reads = 0
        val supply = ApplicationFontSupply(listOf(applicationAsset(bytes))) { reads++; bytes }
        assertEquals(0, reads)
        assertNull(supply.readFont("missing"))
        assertEquals(0, reads)
        assertContentEquals(bytes, supply.readFont("shared.ttf")?.bytes)
        assertEquals(1, reads)
        assertEquals("font/ttf", supply.readFont("shared.ttf")?.mediaType)
    }

    @Test
    fun `缺字节损坏调换和非字体不能伪装成功`() {
        val original = applicationSfnt(1)
        for (bytes in listOf(null, original.dropLast(1).toByteArray(), applicationSfnt(2))) {
            assertNull(ApplicationFontSupply(listOf(applicationAsset(original))) { bytes }.readFont("shared.ttf"))
        }
        val unsupported = "非字体".encodeToByteArray()
        assertNull(ApplicationFontSupply(listOf(applicationAsset(unsupported))) { unsupported }.readFont("shared.ttf"))
    }

    @Test
    fun `取消保留同一异常而普通读取错误可回退`() {
        val asset = applicationAsset(applicationSfnt(1))
        val error = CancellationException("取消应用字体")
        assertSame(error, assertFailsWith<CancellationException> {
            ApplicationFontSupply(listOf(asset)) { throw error }.readFont(asset.path)
        })
        assertNull(ApplicationFontSupply(listOf(asset)) { error("无法读取") }.readFont(asset.path))
    }

    @Test
    fun `共享打包清单要求真实许可且字体仍按需读取`() {
        val font = applicationSfnt(1)
        val license = "测试许可".encodeToByteArray()
        val entries = listOf(applicationAsset(font), applicationAsset(license, "LICENSE.txt", "-", 0))
        val manifest = entries.joinToString("\n") { "${it.path}\t${it.family}\t${it.weight}\tnormal\t${it.byteCount}\t${it.sha256}" }
        var fontReads = 0
        val supply = applicationFontSupply(manifest) { if (it == "LICENSE.txt") license else font.also { fontReads++ } }
        assertEquals(0, fontReads)
        assertContentEquals(font, supply.readFont("shared.ttf")?.bytes)
        assertFailsWith<IllegalStateException> { applicationFontSupply(manifest) { null } }
        assertFailsWith<IllegalStateException> { applicationFontSupply(manifest) { byteArrayOf(0) } }
    }

    @Test
    fun `来源路径重复越界和无效摘要在入口拒绝`() {
        val asset = applicationAsset(applicationSfnt(1))
        assertFailsWith<IllegalArgumentException> { ApplicationFontSupply(listOf(asset, asset)) { null } }
        for (path in listOf("../font.ttf", "/font.ttf", "..", "folder\\font.ttf")) {
            assertFailsWith<IllegalArgumentException> { asset.copy(path = path) }
        }
        assertFailsWith<IllegalArgumentException> { asset.copy(sha256 = "坏摘要") }
        assertFailsWith<IllegalArgumentException> { asset.copy(weight = 0) }
        assertEquals(FontStyle.Normal, asset.style)
    }
}

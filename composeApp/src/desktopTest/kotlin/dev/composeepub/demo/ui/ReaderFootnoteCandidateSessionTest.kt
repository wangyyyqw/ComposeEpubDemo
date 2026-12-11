package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.cssDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Image

/** 真实 ZIP 经正式 ReaderSession 入口验证脚注图片候选与读取终止语义。 */
class ReaderFootnoteCandidateSessionTest {
    @Test
    fun `ZIP直读键优先于query fragment清理后的同名诱饵`() {
        val direct = "literal#card?rev=1.png"
        val entries = packageEntries(
            manifest = item("c0", "Text/chapter.xhtml"),
            spine = ref("c0"),
            content = mapOf("OPS/Text/chapter.xhtml" to chapter()),
        ) + mapOf(direct to displayBoxPng(4, 2), "literal" to displayBoxPng(1, 4))
        val images = loadImages(entries, listOf(direct))
        assertEquals(direct, images.single().path)
        assertEquals(4, assertNotNull(images.single().bitmap).width)
        assertEquals(2, assertNotNull(images.single().bitmap).height)
    }

    @Test
    fun `按原始spine href目录顺序搜索missing nonlinear与重复槽位`() {
        val manifest = listOf(
            item("c0", "Text/chapter.xhtml"),
            item("missing", "Slots/missing/chapter.xhtml"),
            item("nonlinear", "Slots/nonlinear/chapter.xhtml"),
            item("repeat1", "Slots/repeated/chapter.xhtml"),
            item("repeat2", "Slots/repeated/chapter.xhtml"),
        ).joinToString("")
        val spine = listOf(ref("c0"), ref("missing"), ref("nonlinear", linear = false),
            ref("repeat1"), ref("repeat2")).joinToString("")
        val entries = packageEntries(manifest, spine, mapOf(
            "OPS/Text/chapter.xhtml" to chapter(),
            "OPS/Slots/nonlinear/chapter.xhtml" to chapter(),
            "OPS/Slots/repeated/chapter.xhtml" to chapter(),
            "Slots/missing/order.png" to displayBoxPng(11, 2),
            "Slots/nonlinear/order.png" to displayBoxPng(22, 2),
            "Slots/repeated/order.png" to displayBoxPng(33, 2),
            "Elsewhere/order.png" to displayBoxPng(44, 2),
            "Slots/nonlinear/nonlinear.png" to displayBoxPng(12, 2),
            "Elsewhere/nonlinear.png" to displayBoxPng(42, 2),
            "Slots/repeated/repeated.png" to displayBoxPng(13, 2),
            "Elsewhere/repeated.png" to displayBoxPng(43, 2),
        ))

        val images = loadImages(entries, listOf("order.png", "nonlinear.png", "repeated.png"))
        assertEquals(listOf(11, 12, 13), images.map { assertNotNull(it.bitmap).width })
    }

    @Test
    fun `恢复章节使用清单原始href目录而不是实际章节目录`() {
        val entries = packageEntries(
            manifest = item("c0", "Raw/chapter.xhtml") + item("c1", "Other/chapter2.xhtml"),
            spine = ref("c0") + ref("c1"),
            content = mapOf(
                // OPF href 的章节路径缺失，包恢复到 Recovered；候选目录仍来自原始 Raw href。
                "OPS/Recovered/chapter.xhtml" to chapter(),
                "OPS/Other/chapter2.xhtml" to chapter(),
                "Raw/image.png" to displayBoxPng(5, 1),
                "OPS/Recovered/image.png" to displayBoxPng(1, 5),
            ),
        )

        withOpenedSessionBook(entries) { book ->
            assertEquals("OPS/Recovered/chapter.xhtml", book.chapters.first().path)
            val images = loadImages(book, listOf("image.png"))
            assertEquals(5, assertNotNull(images.single().bitmap).width)
            assertEquals(1, assertNotNull(images.single().bitmap).height)
        }
    }

    @Test
    fun `第65个spine槽位图片不进入候选搜索`() {
        val refs = (0..64).map { index ->
            val href = when (index) {
                0 -> "Text/chapter.xhtml"
                64 -> "Late/chapter64.xhtml"
                else -> "Missing/$index/chapter$index.xhtml"
            }
            item("c$index", href)
        }
        val entries = packageEntries(
            manifest = refs.joinToString(""),
            spine = (0..64).joinToString("") { ref("c$it", linear = it != 1) },
            content = mapOf(
                "OPS/Text/chapter.xhtml" to chapter(),
                "Late/late.png" to displayBoxPng(7, 2),
                "Elsewhere/late.png" to displayBoxPng(8, 2),
            ),
        )

        val images = loadImages(entries, listOf("late.png"))
        assertNull(images.single().bitmap)
    }

    @Test
    fun `损坏deflate候选回退到下一spine目录`() {
        val entries = pairedDirectoryEntries(mapOf(
            "broken.png" to (displayBoxPng(2, 3) to displayBoxPng(6, 3)),
        ))
        val images = loadImages(entries, listOf("broken.png"), corruptDeflate = "Text/broken.png")
        assertEquals(6, assertNotNull(images.single().bitmap).width)
        assertEquals(3, assertNotNull(images.single().bitmap).height)
    }

    @Test
    fun `完整读取成功后空字节坏图IHDR与解码null均停止搜索`() {
        val nullDecodePrimary = displayBoxPng(5, 2)
        val fallback = displayBoxPng(9, 2)
        val primary = mapOf(
            "empty.png" to ByteArray(0),
            "bad.png" to byteArrayOf(0x13, 0x37, 0x42),
            "ihdr.png" to displayBoxPng().copyOfRange(0, 33),
            "decoder-null.png" to nullDecodePrimary,
        )
        val imagesByPath = buildMap {
            for ((name, bytes) in primary) {
                put("Text/$name", bytes)
                put("Other/$name", fallback)
            }
        }
        val entries = twoDirectoryEntries(imagesByPath)
        val decoded = mutableListOf<ByteArray>()
        val images = loadImages(entries, primary.keys.toList(), decoder = { bytes ->
            decoded += bytes.copyOf()
            if (bytes.contentEquals(nullDecodePrimary)) null else decode(bytes)
        })

        assertEquals(primary.keys.toList(), images.map { it.path })
        assertTrue(images.all { it.bitmap == null })
        assertEquals(listOf(primary.getValue("bad.png"), primary.getValue("ihdr.png"), nullDecodePrimary)
            .map(ByteArray::toList), decoded.map(ByteArray::toList))
    }

    @Test
    fun `owner预算拒绝首候选后不尝试仍可准入的下一候选`() {
        val allowed = displayBoxPng(6, 2)
        val entries = pairedDirectoryEntries(mapOf(
            "budget.png" to Pair(allowed + byteArrayOf(0x7f), allowed),
        ))
        var decodes = 0
        val images = loadImages(entries, listOf("budget.png"),
            decoder = { bytes -> decodes++; decode(bytes) },
            policy = ReaderImagePolicy(maxEncodedImageBytes = allowed.size.toLong()))

        assertNull(images.single().bitmap)
        assertEquals(0, decodes)
    }

    private fun loadImages(
        entries: Map<String, ByteArray>,
        paths: List<String>,
        corruptDeflate: String? = null,
        decoder: (ByteArray) -> ImageBitmap? = ::decode,
        policy: ReaderImagePolicy? = null,
    ): List<ReaderFootnoteImage> {
        var result: List<ReaderFootnoteImage> = emptyList()
        withEpubBook(entries, corruptDeflate) { book ->
            result = runBlocking {
                val directory = policy?.let { displayBoxCacheDirectory() }
                val resources = directory?.let { ReaderImageResources(it, decoder, checkNotNull(policy)) }
                val resolver = createFontFamilyResolver()
                val fonts = BookFonts(loadFont = { null })
                val sessionJob = Job(coroutineContext[Job])
                val reader = ReaderSession(book, decoder, fonts, lazyOf(resolver),
                    CoroutineScope(coroutineContext + sessionJob), imageResources = resources)
                val owner = reader.footnoteImageLease()
                try {
                    reader.setViewport(IntSize(360, 500), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
                    val page = awaitCandidatePage(reader)
                    val chapter = book.loadChapter(0)
                    reader.loadFootnoteImages(EpubFootnote(EpubLinkKind.Footnote, "测试注释", paths, chapter.root, null),
                        page, 0, reader.navigationVersion, owner)
                } finally {
                    owner?.close()
                    sessionJob.cancelAndJoin()
                    resources?.close()
                    resources?.awaitClosed()
                    fonts.close()
                    directory?.let(::removeDisplayBoxCache)
                }
            }
        }
        return result
    }

    private fun loadImages(book: dev.composeepub.demo.epub.EpubBook, paths: List<String>): List<ReaderFootnoteImage> =
        runBlocking {
            val resolver = createFontFamilyResolver()
            val fonts = BookFonts(loadFont = { null })
            val sessionJob = Job(coroutineContext[Job])
            val reader = ReaderSession(book, ::decode, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + sessionJob))
            try {
                reader.setViewport(IntSize(360, 500), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
                val page = awaitCandidatePage(reader)
                val chapter = book.loadChapter(0)
                reader.loadFootnoteImages(EpubFootnote(EpubLinkKind.Footnote, "测试注释", paths, chapter.root, null),
                    page, 0, reader.navigationVersion)
            } finally {
                sessionJob.cancelAndJoin()
                fonts.close()
            }
        }

    private fun withOpenedSessionBook(entries: Map<String, ByteArray>, block: (dev.composeepub.demo.epub.EpubBook) -> Unit) =
        withEpubBook(entries) { book -> block(book) }

    private suspend fun awaitCandidatePage(reader: ReaderSession) = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }

    private fun packageEntries(manifest: String, spine: String, content: Map<String, ByteArray>): Map<String, ByteArray> =
        mapOf(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
            "OPS/book.opf" to "<package><metadata><title>脚注候选</title></metadata><manifest>$manifest</manifest><spine>$spine</spine></package>".encodeToByteArray(),
        ) + content

    private fun twoDirectoryEntries(images: Map<String, ByteArray>): Map<String, ByteArray> = packageEntries(
        item("c0", "Text/chapter.xhtml") + item("c1", "Other/chapter.xhtml"),
        ref("c0") + ref("c1"),
        mapOf("OPS/Text/chapter.xhtml" to chapter(), "OPS/Other/chapter.xhtml" to chapter()) + images,
    )

    private fun pairedDirectoryEntries(images: Map<String, Pair<ByteArray, ByteArray>>): Map<String, ByteArray> =
        twoDirectoryEntries(buildMap {
            for ((name, pair) in images) {
                put("Text/$name", pair.first)
                put("Other/$name", pair.second)
            }
        })

    private fun item(id: String, href: String) =
        "<item id='$id' href='$href' media-type='application/xhtml+xml'/>"

    private fun ref(id: String, linear: Boolean = true) =
        "<itemref idref='$id'${if (linear) "" else " linear='no'"}/>"

    private fun chapter() = "<html><head><style>body{margin:0;font-size:16px;line-height:20px}</style></head><body><p>正文。</p></body></html>".encodeToByteArray()

    private companion object {
        fun decode(bytes: ByteArray): ImageBitmap? = runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
    }
}

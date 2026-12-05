package dev.composeepub.demo.layout

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubSpineProperties
import dev.composeepub.demo.epub.resolveEpubImageReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 期望路径及比例均为字面值；不调用生产选择函数生成断言的期望结果。 */
class FullscreenImageVariantSelectionTest {
    @Test
    fun `冻结SVG封面尺寸在fullscreen选择更接近视口的slim`() {
        val request = assertNotNull(variant())
        assertEquals("OEBPS/Images/cover.png", request.originalPath)
        assertEquals("OEBPS/Images/cover~slim.png", request.slimPath)
        // 冻结 fullscreen_svg_variant_chapter_test.dart:46–47 的原始图片尺寸。
        assertEquals("OEBPS/Images/cover~slim.png", request.select {
            when (it) {
                "OEBPS/Images/cover.png" -> IntSize(1042, 1498)
                "OEBPS/Images/cover~slim.png" -> IntSize(1042, 2293)
                else -> null
            }
        })
    }

    @Test
    fun `候选存在但比例更差时保留原图`() {
        val request = assertNotNull(variant(viewport = IntSize(200, 100)))
        assertEquals("OEBPS/Images/cover.png", request.select {
            if (it == "OEBPS/Images/cover~slim.png") IntSize(100, 200) else IntSize(200, 100)
        })
    }

    @Test
    fun `比例等距或完全相同均保留原图`() {
        val request = assertNotNull(variant(viewport = IntSize(100, 100)))
        assertEquals("OEBPS/Images/cover.png", request.select {
            if (it == "OEBPS/Images/cover~slim.png") IntSize(50, 100) else IntSize(150, 100)
        })
        assertEquals("OEBPS/Images/cover.png", request.select { IntSize(100, 100) })
    }

    @Test
    fun `slim比例仅有极小优势时仍严格选择slim而不加容差`() {
        val request = assertNotNull(variant(viewport = IntSize(1_000_000_001, 1_000_000_000)))
        assertEquals("OEBPS/Images/cover~slim.png", request.select {
            if (it == "OEBPS/Images/cover~slim.png") IntSize(1_000_000_001, 1_000_000_000) else IntSize(1, 1)
        })
    }

    @Test
    fun `slim无可读尺寸时保留原图且不探测原图`() {
        val reads = mutableListOf<String>()
        val request = assertNotNull(variant())
        assertEquals("OEBPS/Images/cover.png", request.select {
            reads.add(it)
            if (it == "OEBPS/Images/cover.png") IntSize(1042, 1498) else null
        })
        assertEquals(listOf("OEBPS/Images/cover~slim.png"), reads)
    }

    @Test
    fun `两者均无可读尺寸时仍返回原图路径`() {
        assertEquals("OEBPS/Images/cover.png", assertNotNull(variant()).select { null })
    }

    @Test
    fun `原图无可读尺寸且slim有尺寸时直接选slim`() {
        val reads = mutableListOf<String>()
        val request = assertNotNull(variant(viewport = IntSize(200, 100)))
        assertEquals("OEBPS/Images/cover~slim.png", request.select {
            reads.add(it)
            if (it == "OEBPS/Images/cover~slim.png") IntSize(10, 1000) else null
        })
        assertEquals(listOf("OEBPS/Images/cover~slim.png", "OEBPS/Images/cover.png"), reads)
    }

    @Test
    fun `fitwindow及其与fullscreen并存时均不准备slim`() {
        assertNull(variant(chapter = chapter(properties = listOf("duokan-page-fitwindow"))))
        assertNull(variant(chapter = chapter(properties = listOf("duokan-page-fullscreen", "duokan-page-fitwindow"))))
    }

    @Test
    fun `未标fullscreen的固定页和自动reflow均不准备slim`() {
        val fixed = chapter(layout = EpubLayoutType.FixedPage, properties = emptyList())
        val automatic = chapter(properties = emptyList())
        assertNull(variant(chapter = fixed))
        assertNull(variant(chapter = automatic))
        // 即使调用方误把全屏属性与自动模式组合，也不能把自动页变成变体页。
        assertNull(fullscreenImageVariant(chapter(), decision(FullPageImageDecisionMode.AutomaticReflow),
            "OEBPS/Images/cover.png", IntSize(200, 400)))
    }

    @Test
    fun `三个固定模式优先使用扩展比例而非视口比例`() {
        for (layout in listOf(EpubLayoutType.FixedPage, EpubLayoutType.ComicsFrame, EpubLayoutType.TransverseComic)) {
            val request = assertNotNull(variant(chapter = chapter(layout = layout, pageSize = IntSize(400, 200))))
            assertEquals(2.0, request.targetAspectRatio)
            assertEquals("OEBPS/Images/cover.png", request.select {
                if (it == "OEBPS/Images/cover~slim.png") IntSize(100, 200) else IntSize(200, 100)
            })
        }
    }

    @Test
    fun `固定模式无有效扩展比例时回退视口比例`() {
        for (pageSize in listOf(null, IntSize(0, 200), IntSize(400, 0))) {
            val request = assertNotNull(variant(chapter = chapter(layout = EpubLayoutType.FixedPage, pageSize = pageSize)))
            assertEquals(0.5, request.targetAspectRatio)
            assertEquals("OEBPS/Images/cover~slim.png", request.select {
                if (it == "OEBPS/Images/cover~slim.png") IntSize(100, 200) else IntSize(200, 100)
            })
        }
    }

    @Test
    fun `显式OPF模式不借用扩展比例`() {
        val request = assertNotNull(variant(chapter = chapter(pageSize = IntSize(400, 200))))
        assertEquals(0.5, request.targetAspectRatio)
        assertEquals("OEBPS/Images/cover~slim.png", request.select {
            if (it == "OEBPS/Images/cover~slim.png") IntSize(100, 200) else IntSize(200, 100)
        })
    }

    @Test
    fun `vertical comic的显式OPF回退仍用视口且无标记不选变体`() {
        val vertical = chapter(layout = EpubLayoutType.VerticalComic, pageSize = IntSize(400, 200))
        val request = assertNotNull(variant(chapter = vertical))
        assertEquals(0.5, request.targetAspectRatio)
        assertEquals("OEBPS/Images/cover~slim.png", request.select {
            if (it == "OEBPS/Images/cover~slim.png") IntSize(100, 200) else IntSize(200, 100)
        })
        assertNull(variant(chapter = vertical.copy(spineProperties = EpubSpineProperties())))
    }

    @Test
    fun `多看左右跨页标记允许候选而标准spread不触发`() {
        for (property in listOf("duokan-page-fullscreen-spread-left", "duokan-page-fullscreen-spread-right")) {
            assertEquals("OEBPS/Images/cover~slim.png", assertNotNull(variant(chapter = chapter(
                properties = listOf(property),
            ))).slimPath)
        }
        assertNull(variant(chapter = chapter(properties = listOf("page-spread-left"))))
        assertNull(variant(chapter = chapter(properties = listOf("page-spread-right"))))
    }

    @Test
    fun `已为slim或文件名无点时不生成候选`() {
        assertNull(variant(source = "../Images/cover~slim.png"))
        assertNull(variant(source = "../Images/cover"))
        assertNull(variant(source = "../Images.v1/cover"))
    }

    @Test
    fun `只按最后一个点插入且保留大小写和冻结特殊文件名语义`() {
        assertEquals("OEBPS/Images/cover.v2~slim.PNG", assertNotNull(variant(source = "../Images/cover.v2.PNG")).slimPath)
        assertEquals("OEBPS/Images/cover~SLIM~slim.png", assertNotNull(variant(source = "../Images/cover~SLIM.png")).slimPath)
        assertEquals("OEBPS/Images/~slim.cover", assertNotNull(variant(source = "../Images/.cover")).slimPath)
        assertEquals("OEBPS/Images/cover~slim.", assertNotNull(variant(source = "../Images/cover.")).slimPath)
    }

    @Test
    fun `候选从已解析来源构造而不重复章目录或携带query和fragment`() {
        val request = assertNotNull(variant(source = "../Images/%E5%B0%81%20%E9%9D%A2.PNG?rev=1#crop"))
        assertEquals("OEBPS/Images/封 面.PNG", request.originalPath)
        assertEquals("OEBPS/Images/封 面~slim.PNG", request.slimPath)
    }

    @Test
    fun `远程原键只查询已有候选元数据且缺失时保留URL`() {
        val reads = mutableListOf<String>()
        val request = assertNotNull(variant(source = "https://example.invalid/cover.png"))
        assertEquals("https://example.invalid/cover~slim.png", request.slimPath)
        assertEquals("https://example.invalid/cover.png", request.select { reads.add(it); null })
        assertEquals(listOf("https://example.invalid/cover~slim.png"), reads)
    }

    @Test
    fun `没有扩展名的data载荷不构造候选`() {
        assertNull(variant(source = "data:image/png;base64,iVBORw0KGgo="))
    }

    @Test
    fun `原图未解析时保留原src且不误命中规范包内路径的slim`() {
        // 冻结 book_resources.dart:388 在资源索引未命中时原样返回 src。
        val request = assertNotNull(fullscreenImageVariant(chapter(), decision(FullPageImageDecisionMode.ExplicitOpfFlag),
            "../Images/cover.png", IntSize(200, 400)))
        val reads = mutableListOf<String>()
        assertEquals("../Images/cover.png", request.originalPath)
        assertEquals("../Images/cover~slim.png", request.slimPath)
        assertEquals("../Images/cover.png", request.select {
            reads.add(it)
            if (it == "OEBPS/Images/cover~slim.png") IntSize(100, 200) else null
        })
        assertEquals(listOf("../Images/cover~slim.png"), reads)
    }

    @Test
    fun `目标比例使用原视口而不套整页块最小宽高`() {
        val request = assertNotNull(variant(viewport = IntSize(40, 20)))
        assertEquals(2.0, request.targetAspectRatio)
        assertEquals("OEBPS/Images/cover.png", request.select {
            if (it == "OEBPS/Images/cover~slim.png") IntSize(100, 100) else IntSize(200, 100)
        })
    }

    @Test
    fun `目标视口高度以一为分母下限`() {
        assertEquals(2.0, assertNotNull(variant(viewport = IntSize(2, 0))).targetAspectRatio)
    }
}

private fun variant(
    chapter: EpubChapter = chapter(),
    source: String = "../Images/cover.png",
    viewport: IntSize = IntSize(200, 400),
): FullscreenImageVariant? {
    val image = StyledElement("img", mapOf("src" to source), CssStyle(), emptyList())
    val root = StyledElement("body", emptyMap(), CssStyle(), listOf(image))
    val decision = decideFullPageImage(chapter, root, viewport.width.toFloat()) ?: return null
    return fullscreenImageVariant(chapter, decision, assertNotNull(resolveEpubImageReference(chapter.path, source)).key, viewport)
}

private fun chapter(
    layout: EpubLayoutType = EpubLayoutType.Reflow,
    properties: List<String> = listOf("duokan-page-fullscreen"),
    pageSize: IntSize? = null,
): EpubChapter = EpubChapter(
    spineIndex = 0,
    path = "OEBPS/Text/chapter.xhtml",
    root = EpubElement("html", emptyMap(), emptyList()),
    styleSheets = emptyList(),
    spineProperties = EpubSpineProperties(properties),
    layoutExtension = EpubLayoutExtension(layout = layout, pageWidth = pageSize?.width?.toDouble(), pageHeight = pageSize?.height?.toDouble()),
)

private fun decision(mode: FullPageImageDecisionMode) = FullPageImageDecision(
    image = StyledElement("img", mapOf("src" to "../Images/cover.png"), CssStyle(), emptyList()),
    contain = false,
    horizontalAlignment = FullPageImageAlignment.Center,
    mode = mode,
)

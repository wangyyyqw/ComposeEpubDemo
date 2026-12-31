package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubImageMetadata
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.EpubSpineProperties
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FullPageImagePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bitmap = ImageBitmap(300, 100)
    private val smallBitmap = ImageBitmap(30, 10)

    @Test
    fun 水平自动外边距只放行有封面语义的独立图片() {
        val portrait = ImageBitmap(860, 1188)
        val paper = Rect(-10f, -83f, 710f, 1517f)
        fun book(margin: String, label: String = "封面"): EpubChapter {
            val image = EpubElement("img", mapOf("src" to "a.jpg", "alt" to label), emptyList())
            val heading = EpubElement("h1", mapOf("title" to label), listOf(image))
            return chapter(listOf(heading), stylesheet = """
                h1 { text-align:center; margin:0; padding:0; duokan-bleed:lefttopright }
                img { display:block; width:100%; height:auto; max-width:100%; margin:$margin }
            """.trimIndent())
        }
        val page = paginate(book("0 auto")) { portrait }.single()
        assertTrue(page.isStandaloneImage && !page.isCssFullPageImage)
        val rect = page.images.single().bitmapDestination(portrait, paper)
        assertEquals(paper.center, rect.center)
        assertEquals(612f, rect.width, .01f)
        assertEquals(612f * 1188 / 860, rect.height, .01f)
        for (ordinary in listOf(book("0 auto", "插图"), book("8px auto"), book("0 auto 0 0"), book("0 5%"))) {
            assertNull(decideFullPageImage(ordinary, styleChapter(ordinary), 364))
        }
    }

    @Test
    fun 首章封面替代文字允许普通块和Flex包裹低分辨率竖图() {
        val portrait = ImageBitmap(428, 571)
        val paper = Rect(-10f, -83f, 710f, 1517f)
        val paths = EpubResourcePaths(listOf("OPS/reader.jpg", "OPS/shelf.jpg"), declaredCoverPath = "OPS/shelf.jpg")
        val reader = CssReaderStyle(fontSize = 20f, paragraphSpacing = 10f)
        fun page(display: String, alt: String = "封面", index: Int = 0, extra: String = ""): ReaderPage {
            val art = EpubElement("img", mapOf("src" to "reader.jpg", "alt" to alt), emptyList())
            val row = EpubElement("div", emptyMap(), listOf(art))
            val section = EpubElement("section", emptyMap(), listOf(row))
            val script = EpubElement("script", mapOf("src" to "common.js"), emptyList())
            val css = "img { display:inline } div { display:$display; justify-content:center } $extra"
            val book = chapter(listOf(section, script), stylesheet = css).copy(spineIndex = index, resourcePaths = paths)
            val root = prepareChapterStyles(book, readerStyle = reader).root
            return paginateChapter(book, root, 364, 713, measurer, imageFor = { portrait }).first()
        }
        for (display in listOf("block", "flex")) {
            val cover = page(display)
            assertTrue(cover.isStandaloneImage && !cover.isCssFullPageImage, display)
            val image = cover.images.single()
            assertEquals("OPS/reader.jpg", image.resourcePath)
            val rect = image.bitmapDestination(portrait, paper)
            assertEquals(paper.center, rect.center)
            assertEquals(612f, rect.width, .01f)
            assertEquals(612f * 571 / 428, rect.height, .01f)
            assertFalse(page(display, alt = "插图").fullPageArtwork)
            assertFalse(page(display, index = 1).fullPageArtwork)
            assertFalse(page(display, extra = "div { margin-top:10px }").fullPageArtwork)
            assertFalse(page(display, extra = "img { width:40% }").fullPageArtwork)
        }
    }

    @Test
    fun 多看左右全屏卷封优先同名窄版且解码回退仍按指定方向覆盖() {
        val original = "OPS/plate.jpg"
        val slim = "OPS/plate~slim.jpg"
        val paper = Rect(-20f, -50f, 380f, 750f)
        val image = EpubElement("img", mapOf("src" to "plate.jpg", "alt" to "cover"), emptyList())
        for (side in listOf("left", "right")) {
            val book = chapter(listOf(EpubElement("div", emptyMap(), listOf(image))),
                "duokan-page-fullscreen-spread-$side").copy(spineIndex = 7,
                resourcePaths = EpubResourcePaths(listOf(original, slim), declaredCoverPath = "OPS/other.jpg"))
            val root = styleChapter(book)
            val decision = assertNotNull(decideFullPageImage(book, root))
            val variant = assertNotNull(fullscreenImageVariant(book, decision, original, IntSize(360, 700), paper))
            fun page(size: IntSize, narrow: ImageBitmap?, useVariant: Boolean = true) = paginateChapterWithImageMetadata(
                book, root, 360, 700, measurer, checkCancellation = {}, paperBounds = paper,
                fullscreenVariant = variant.takeIf { useVariant }, imageMetadataFor = {
                    EpubImageMetadata(it, true, true, if (it == slim) IntSize(55, 100) else size)
                }, imageFor = { if (it == slim) narrow else ImageBitmap(50, 100) },
            ).single()
            fun checkSpread(page: ReaderPage, path: String, width: Float) {
                assertTrue(page.isStandaloneImage && page.isCssFullPageImage)
                val image = page.images.single()
                assertEquals(path, image.resourcePath)
                val rect = image.bitmapDestination(ImageBitmap(50, 100), paper)
                assertEquals(paper.height, rect.height, .01f)
                assertEquals(width, rect.width, .01f)
                if (side == "left") assertEquals(paper.left, rect.left, .01f)
                else assertEquals(paper.right, rect.right, .01f)
            }
            checkSpread(page(IntSize(50, 100), ImageBitmap(55, 100)), slim, 440f)
            checkSpread(page(IntSize(823, 1186), null), original, 800f * 823 / 1186)
            checkSpread(page(IntSize(2160, 3132), null, useVariant = false), original, 800f * 2160 / 3132)
        }
    }

    @Test
    fun 多看全屏声明封面按整纸保留比例决定悬浮且普通插图不变() {
        val path = "OPS/plate.jpeg"
        val flags = EpubSpineProperties(listOf("duokan-page-fullscreen"))
        val paper = Rect(-20f, -50f, 380f, 750f)
        fun page(size: IntSize, declared: Boolean = true): ReaderPage {
            val paths = EpubResourcePaths(listOf(path), declaredCoverPath = path.takeIf { declared })
            val book = svgTitlePage().copy(spineProperties = flags, resourcePaths = paths)
            return paginateChapterWithImageMetadata(book, styleChapter(book), 360, 700, measurer,
                checkCancellation = {}, paperBounds = paper, imageMetadataFor = { EpubImageMetadata(it, true, true, size) },
                imageFor = { ImageBitmap(50, 100) }).single()
        }
        val floating = page(IntSize(561, 799))
        assertTrue(floating.isStandaloneImage && !floating.isCssFullPageImage)
        val rect = floating.images.single().bitmapDestination(ImageBitmap(50, 100), paper)
        assertEquals(340f, rect.width, .01f)
        assertEquals(340f * 799 / 561, rect.height, .01f)
        assertEquals(paper.center, rect.center)
        assertTrue(page(IntSize(50, 92)).isCssFullPageImage)
        assertTrue(page(IntSize(46, 100)).isCssFullPageImage)
        assertFalse(page(IntSize(50, 91)).isCssFullPageImage)
        assertFalse(page(IntSize(45, 100)).isCssFullPageImage)
        val illustration = page(IntSize(561, 799), declared = false)
        assertTrue(illustration.fullPageArtwork && !illustration.isStandaloneImage)
    }

    @Test
    fun 多看全屏非主封面仅在窄图成功解码时隐藏阅读状态栏() {
        val original = "OPS/plate.jpeg"
        val slim = "OPS/plate~slim.jpeg"
        val book = svgTitlePage().copy(
            spineProperties = EpubSpineProperties(listOf("duokan-page-fullscreen")),
            resourcePaths = EpubResourcePaths(listOf(original, slim), declaredCoverPath = "OPS/other.jpg"),
        )
        val root = styleChapter(book)
        val decision = assertNotNull(decideFullPageImage(book, root))
        val paper = Rect(0f, 0f, 720f, 1600f)
        val variant = assertNotNull(fullscreenImageVariant(book, decision, original, IntSize(360, 700), paper))
        fun page(decoded: ImageBitmap?) = paginateChapterWithImageMetadata(
            book, root, 360, 700, measurer, checkCancellation = {}, paperBounds = paper,
            fullscreenVariant = variant, imageMetadataFor = {
                EpubImageMetadata(it, true, true, if (it == slim) IntSize(1080, 2400) else IntSize(1000, 1333))
            }, imageFor = { if (it == slim) decoded else ImageBitmap(75, 100) },
        ).single()
        val narrow = ImageBitmap(45, 100)
        val selected = page(narrow)
        assertTrue(selected.hidesReaderStatus)
        assertFalse(selected.isStandaloneImage)
        assertEquals(slim, selected.images.single().resourcePath)
        assertEquals(paper, selected.images.single().bitmapDestination(narrow, paper))
        val fallback = page(null)
        assertEquals(original, fallback.images.single().resourcePath)
        assertFalse(fallback.hidesReaderStatus)
    }

    @Test
    fun 多看全屏封面优先窄版并在解码失败后重新判断原图() {
        val original = "OPS/plate.jpeg"
        val slim = "OPS/plate~slim.png"
        val paths = EpubResourcePaths(listOf(original, slim), declaredCoverPath = original)
        val book = svgTitlePage().copy(resourcePaths = paths,
            spineProperties = EpubSpineProperties(listOf("duokan-page-fullscreen")))
        val root = styleChapter(book)
        val decision = assertNotNull(decideFullPageImage(book, root))
        val paper = Rect(0f, 0f, 720f, 1600f)
        val variant = assertNotNull(fullscreenImageVariant(book, decision, original, IntSize(360, 700), paper))
        val narrow = ImageBitmap(45, 100)
        fun page(size: IntSize, decoded: ImageBitmap?, slimSize: IntSize = IntSize(720, 1280)) =
            paginateChapterWithImageMetadata(
                book, root, 360, 700, measurer, checkCancellation = {}, paperBounds = paper,
                fullscreenVariant = variant, imageMetadataFor = {
                    EpubImageMetadata(it, true, true, if (it == slim) slimSize else size)
                }, imageFor = { if (it == slim) decoded else ImageBitmap(50, 100) },
            ).single()
        for (height in listOf(1280, 1472, 1600, 1920)) {
            val chosen = page(IntSize(720, 960), narrow, IntSize(720, height))
            assertTrue(chosen.isStandaloneImage && chosen.isCssFullPageImage)
            val image = chosen.images.single()
            assertEquals(slim, image.resourcePath)
            assertEquals(paper, image.bitmapDestination(narrow, paper))
            assertEquals(Rect(0f, 0f, 360f, 700f), image.drawRect ?: image.rect)
        }
        val fallback = page(IntSize(561, 799), null)
        assertEquals(original, fallback.images.single().resourcePath)
        assertTrue(fallback.isStandaloneImage && !fallback.isCssFullPageImage)
        assertTrue(page(IntSize(720, 1472), null).isCssFullPageImage)
    }

    @Test
    fun 单图容器不注入阅读段距且封面与普通图均保留作者边距() {
        val row = EpubElement("div", emptyMap(), listOf(img("900", src = "art.jpg")))
        val portrait = ImageBitmap(600, 900)
        fun page(file: String, css: String = ""): ReaderPage {
            val book = chapter(listOf(row), stylesheet = "img { display:inline } $css")
                .copy(path = "OPS/$file.xhtml", spineIndex = 1)
            val reader = CssReaderStyle(paragraphSpacing = 10f)
            val root = prepareChapterStyles(book, readerStyle = reader).root
            return paginateChapter(book, root, 364, 713, measurer, imageFor = { portrait }).single()
        }
        assertTrue(page("x1cover").isStandaloneImage)
        assertFalse(page("x1cover", "div { margin-top:10px }").fullPageArtwork)
        val ordinary = page("art")
        assertFalse(ordinary.fullPageArtwork)
        assertEquals(0f, ordinary.images.single().contentRect.top, .01f)
        assertEquals(10f, page("art", "div { margin-top:10px }").images.single().contentRect.top, .01f)
    }

    @Test
    fun 章节文件名标注的独立大竖图按版心宽度判断悬浮封面() {
        fun book(file: String, width: String?, height: String? = null) =
            chapter(listOf(EpubElement("div", emptyMap(), listOf(img(width, height, "art.jpg")))))
                .copy(path = "OPS/$file.xhtml", spineIndex = 1)
        val portrait = ImageBitmap(600, 900)
        val paper = Rect(0f, 0f, 720f, 1600f)
        for (item in listOf(book("x1cover", "900"), book("Vol-2-Cover", "170"), book("内封", null))) {
            val page = paginate(item) { portrait }.single()
            assertTrue(page.isStandaloneImage && !page.isCssFullPageImage)
            val rect = page.images.single().bitmapDestination(portrait, paper)
            assertEquals(612f, rect.width, .001f)
            assertEquals(918f, rect.height, .001f)
            assertEquals(paper.center, rect.center)
        }
        for (item in listOf(book("discover", "900"), book("illustration", "900"),
            book("x1cover", "169"), book("x1cover", "900", "120"))) {
            assertFalse(paginate(item) { portrait }.first().fullPageArtwork)
        }
        val cover = book("x1cover", "900")
        assertFalse(paginate(cover) { ImageBitmap(900, 600) }.first().fullPageArtwork)
        assertFalse(paginate(cover) { ImageBitmap(300, 450) }.first().fullPageArtwork)
    }

    @Test
    fun 双上限独立图片按声明资源或首章封面语义悬浮() {
        val css = "body { background:#fff; text-align:center } img { max-width:100%; max-height:100% }"
        val paths = EpubResourcePaths(listOf("OPS/a.jpg", "OPS/other/a.jpg"), declaredCoverPath = "OPS/a.jpg")
        val marked = EpubElement("img", mapOf("src" to "a.jpg", "alt" to "Cover Image"), emptyList())
        val cover = ImageBitmap(600, 800)
        val paper = Rect(-10f, -83f, 710f, 1517f)
        for (book in listOf(
            chapter(listOf(img(src = "a.jpg")), stylesheet = css).copy(resourcePaths = paths),
            chapter(listOf(marked), stylesheet = css),
        )) {
            val page = paginate(book) { cover }.single()
            assertTrue(page.isStandaloneImage && !page.isCssFullPageImage)
            val rect = page.images.single().bitmapDestination(cover, paper)
            assertEquals(612f, rect.width, .001f)
            assertEquals(816f, rect.height, .001f)
            assertEquals(paper.center, rect.center)
        }
        for (book in listOf(
            chapter(listOf(img(src = "other/a.jpg")), stylesheet = css),
            chapter(listOf(img(src = "other/a.jpg")), stylesheet = css.substringAfter("}")),
            chapter(listOf(marked, EpubText("图注")), stylesheet = css),
            chapter(listOf(marked), stylesheet = css + "img { max-height:90% }"),
            chapter(listOf(marked), stylesheet = css + "img { border:1px solid red }"),
        )) {
            val ordinary = book.copy(resourcePaths = paths)
            assertNull(decideFullPageImage(ordinary, styleChapter(ordinary)))
        }
    }

    @Test
    fun 首章标题包裹的独立封面保留原图比例并按整纸缩放居中() {
        val art = EpubElement("img", mapOf("src" to "art.jpg", "alt" to "封面"), emptyList())
        val heading = EpubElement("h1", emptyMap(), listOf(art))
        val frame = EpubElement("div", mapOf("data-wr-bd" to "1"), listOf(heading))
        val section = EpubElement("section", mapOf("class" to "readerChapterContent"), listOf(frame))
        val script = EpubElement("script", mapOf("src" to "scripts/common.js"), emptyList())
        val book = chapter(listOf(section, script), stylesheet = "body{line-height:1.8;font-size:16px}").copy(
            resourcePaths = EpubResourcePaths(listOf("OPS/art.jpg", "OPS/book.jpg")),
        )
        val cover = ImageBitmap(428, 617)
        for (size in listOf(16f, 20f, 24f)) {
            val root = prepareChapterStyles(book, readerStyle = CssReaderStyle(fontSize = size)).root
            val page = paginate(book, root) { cover }.single()
            assertTrue(page.isStandaloneImage && !page.isCssFullPageImage)
            val image = page.images.single()
            assertEquals("OPS/art.jpg", image.resourcePath)
            assertNotNull(image.cfi)
            val paper = Rect(-10f, -83f, 710f, 1517f)
            val rect = image.bitmapDestination(cover, paper)
            assertEquals(612f, rect.width, .001f)
            assertEquals(612f * 617f / 428f, rect.height, .001f)
            assertEquals(paper.center, rect.center)
        }
        assertFalse(paginate(book) { ImageBitmap(800, 400) }.first().fullPageArtwork)
        assertFalse(paginate(book) { null }.first().fullPageArtwork)
        for (css in listOf("img{width:40%}", "h1{border:1px solid red}", "img{object-fit:cover}",
            "h1::after{content:'图注'}", "div{padding:4px}")) {
            assertNull(decideFullPageImage(book, styleChapter(chapter(listOf(section), stylesheet = css))), css)
        }
        val volume = chapter(listOf(heading.copy(attributes = mapOf("title" to "卷封"))))
            .copy(spineIndex = 1, resourcePaths = book.resourcePaths)
        assertFalse(paginate(volume) { cover }.first().fullPageArtwork)
        assertTrue(paginate(volume) { ImageBitmap(600, 900) }.single().isStandaloneImage)
    }

    @Test
    fun 通栏单图按包含块等比布局() {
        val chapter = titlePage()
        val portrait = ImageBitmap(600, 900)
        for (size in listOf(16f, 20f, 24f)) {
            val root = prepareChapterStyles(chapter, readerStyle = CssReaderStyle(fontSize = size)).root
            val page = paginate(chapter, root) { portrait }.single()
            val image = page.images.single()
            assertFalse(page.fullPageArtwork)
            assertTrue(image.contentRect.width < page.viewportWidth)
            assertEquals(2f / 3f, image.contentRect.width / image.contentRect.height, .001f)
            assertNotNull(image.cfi)
        }
    }

    @Test
    fun 空标题上下边距折叠后普通SVG按版心等比缩放() {
        val heading = EpubElement("h2", mapOf("title" to "插图"), emptyList())
        val image = EpubElement("image", mapOf("width" to "2000", "height" to "3000",
            "xlink:href" to "plate.jpeg"), emptyList())
        val svg = EpubElement("svg", mapOf("width" to "100%", "height" to "100%",
            "viewBox" to "0 0 2000 3000", "preserveAspectRatio" to "xMidYMid meet"), listOf(image))
        val book = chapter(listOf(heading, EpubElement("div", emptyMap(), listOf(svg))),
            stylesheet = "body{margin:0 5pt}h2{font-size:1.25em;margin:.67em 0}div{text-align:center}")
        val portrait = ImageBitmap(200, 300)
        for (size in listOf(16f, 20f, 24f)) {
            val root = prepareChapterStyles(book, baseFontSize = 16f, readerStyle = CssReaderStyle(fontSize = size)).root
            for (width in listOf(320, 364)) {
                val page = paginateChapter(book, root, width, 713, measurer, imageFor = { portrait }).single()
                assertFalse(page.fullPageArtwork)
                val rect = page.images.single().contentRect
                assertEquals(13.4f, rect.top, .01f)
                assertEquals(width / 2f, rect.center.x, .01f)
                assertEquals(width - 10f * 96 / 72, rect.width, .01f)
                assertEquals(rect.width * 1.5f, rect.height, .01f)
            }
        }
    }

    @Test
    fun 普通SVG不因内嵌图的原始尺寸改变版心() {
        val paper = Rect(-10f, -83.2f, 374f, 770.13f)
        val sampled = ImageBitmap(500, 722)
        for (book in listOf(svgTitlePage(), svgTitlePage(svg = mapOf("preserveAspectRatio" to "none")),
            svgTitlePage(image = mapOf("width" to "100%", "height" to "100%")))) {
            val page = paginateChapterWithImageMetadata(
                book, styleChapter(book), 364, 715, measurer, checkCancellation = {}, paperBounds = paper,
                layoutContract = ChapterLayoutContract.FrozenPublication,
                imageMetadataFor = { EpubImageMetadata(it, true, true, IntSize(1000, 1443)) },
                imageFor = { sampled },
            ).single()
            val image = page.images.single()
            assertEquals("OPS/plate.jpeg", image.resourcePath)
            assertFalse(page.fullPageArtwork)
            assertNull(image.fullPagePaint)
            assertNotNull(image.cfi)
        }
    }

    @Test
    fun 声明封面允许SVG内两种图片标签使用小尺寸竖图() {
        val paths = EpubResourcePaths(listOf("OPS/art.jpg", "OPS/other/art.jpg"), declaredCoverPath = "OPS/art.jpg")
        val portrait = ImageBitmap(518, 751)
        val paper = Rect(-10f, -83f, 710f, 1517f)
        for ((tag, key) in listOf("img" to "src", "image" to "href", "image" to "xlink:href")) {
            fun book(src: String, width: String = "518"): EpubChapter {
                val art = EpubElement(tag, mapOf(key to src, "width" to width, "height" to "751"), emptyList())
                val frame = EpubElement("svg", mapOf("width" to "100%", "height" to "100%",
                    "viewBox" to "0 0 518 751", "preserveAspectRatio" to "none"), listOf(art))
                return chapter(listOf(frame), stylesheet = "img { display:inline }").copy(resourcePaths = paths)
            }
            val chapter = book("art.jpg")
            val page = paginate(chapter) { portrait }.single()
            assertTrue(page.isStandaloneImage && !page.isCssFullPageImage, key)
            val rect = page.images.single().bitmapDestination(portrait, paper)
            assertEquals(612f, rect.width, .001f)
            assertEquals(612f * 751 / 518, rect.height, .001f)
            assertEquals(paper.center, rect.center)
            assertFalse(paginate(chapter) { ImageBitmap(751, 518) }.first().fullPageArtwork)
            for (ordinary in listOf(book("other/art.jpg"), book("art.jpg", "400"), chapter.copy(resourcePaths = null))) {
                assertNull(decideFullPageImage(ordinary, styleChapter(ordinary)), key)
            }
        }
    }

    @Test
    fun 只有占满视框且指向声明资源的SVG单图才作为封面() {
        val paths = EpubResourcePaths(listOf("OPS/plate.jpeg", "OPS/other/plate.jpeg"), declaredCoverPath = "OPS/plate.jpeg")
        val portrait = ImageBitmap(600, 800)
        val paper = Rect(-10f, -83f, 710f, 1517f)
        for (book in listOf(svgTitlePage(), svgTitlePage(svg = mapOf("preserveAspectRatio" to "none")),
            svgTitlePage(image = mapOf("width" to "100%", "height" to "100%")))) {
            val page = paginate(book.copy(resourcePaths = paths)) { portrait }.single()
            assertTrue(page.isStandaloneImage && !page.isCssFullPageImage)
            val image = page.images.single()
            assertNotNull(image.cfi)
            assertEquals("OPS/plate.jpeg", image.resourcePath)
            val rect = image.bitmapDestination(portrait, paper)
            assertEquals(612f, rect.width, .001f)
            assertEquals(816f, rect.height, .001f)
            assertEquals(paper.center, rect.center)
        }
        val missing = paginate(svgTitlePage().copy(resourcePaths = paths)) { null }.single()
        assertFalse(missing.isStandaloneImage)
    }

    @Test
    fun 窄版直引仅同目录声明封面铺满整纸() {
        val original = "OPS/plate.jpeg"
        val paper = Rect(-10f, -80f, 350f, 720f)
        val portrait = ImageBitmap(1080, 2400)
        for (src in listOf("plate~slim.jpeg", "plate~slim.png", "other/plate~slim.jpeg", "extra~slim.jpeg")) {
            val key = "OPS/$src"
            val book = svgTitlePage(image = mapOf("xlink:href" to src)).copy(
                resourcePaths = EpubResourcePaths(listOf(original, key), declaredCoverPath = original))
            val page = paginate(book) { portrait }.single()
            val image = page.images.single()
            assertEquals(key, image.resourcePath)
            assertEquals(src.startsWith("plate~slim."), page.isCssFullPageImage)
            if (page.isCssFullPageImage) assertEquals(paper, image.bitmapDestination(portrait, paper))
            else {
                assertNull(image.fullPagePaint)
                val rect = image.bitmapDestination(portrait, paper)
                assertEquals(.45f, rect.width / rect.height, .001f)
            }
        }
    }

    @Test
    fun 窄版直引普通插图保留比例和对齐() {
        val portrait = ImageBitmap(1080, 2400)
        fun image(fit: String): ReaderImage {
            val book = svgTitlePage(image = mapOf("xlink:href" to "plate~slim.jpeg", "preserveAspectRatio" to fit))
            val page = paginate(book) { portrait }.single()
            assertFalse(page.fullPageArtwork)
            return page.images.single()
        }
        val centered = image("xMidYMid meet")
        val rect = centered.bitmapDestination(portrait, null)
        assertEquals(centered.contentRect.height * .45f, rect.width, .01f)
        assertEquals(centered.contentRect.center.x, rect.center.x, .01f)
        val fill = image("none")
        assertEquals(fill.contentRect, fill.bitmapDestination(portrait, null))
        val crop = image("xMaxYMax slice")
        assertEquals(crop.contentRect.bottom, crop.bitmapDestination(portrait, null).bottom, .01f)
        assertTrue(crop.bitmapDestination(portrait, null).height > crop.contentRect.height)
    }

    @Test
    fun 直接引用已声明的窄版封面也拉伸铺满整纸() {
        val path = "OPS/plate~slim.jpeg"
        val book = svgTitlePage(image = mapOf("xlink:href" to "plate~slim.jpeg")).copy(
            resourcePaths = EpubResourcePaths(listOf(path), declaredCoverPath = path))
        val bitmap = ImageBitmap(72, 128)
        val page = paginate(book) { bitmap }.single()
        val paper = Rect(-10f, -80f, 374f, 720f)
        assertTrue(page.isCssFullPageImage)
        assertEquals(paper, page.images.single().bitmapDestination(bitmap, paper))
    }

    @Test
    fun 声明封面优先同目录窄版拉伸铺满整纸且解码失败恢复悬浮() {
        val original = "OPS/plate.jpeg"
        val slim = "OPS/plate~slim.png"
        val paths = EpubResourcePaths(listOf(original, slim), declaredCoverPath = original)
        val book = svgTitlePage().copy(resourcePaths = paths)
        val root = styleChapter(book)
        val decision = assertNotNull(decideFullPageImage(book, root))
        val viewport = IntSize(364, 713)
        val paper = Rect(-10f, -80f, 374f, 720f)
        val variant = assertNotNull(fullscreenImageVariant(book, decision, original, viewport, paper))
        val source = ImageBitmap(75, 100)
        val narrow = ImageBitmap(54, 119)
        fun image(decoded: ImageBitmap?) = paginateChapterWithImageMetadata(
            book, root, viewport.width, viewport.height, measurer, checkCancellation = {}, paperBounds = paper,
            layoutContract = ChapterLayoutContract.FrozenPublication, fullscreenVariant = variant,
            imageMetadataFor = { EpubImageMetadata(it, true, true, if (it == slim) IntSize(540, 1200) else IntSize(750, 1000)) },
            imageFor = { if (it == slim) decoded else source },
        ).single().images.single()
        val selected = image(narrow)
        assertEquals(slim, selected.resourcePath)
        assertEquals(paper, selected.bitmapDestination(narrow, paper))
        val fallback = image(null)
        assertEquals(original, fallback.resourcePath)
        assertEquals(paper.width * .85f, fallback.bitmapDestination(source, paper).width, .01f)
        assertEquals(fallback.cfi, selected.cfi)
    }

    @Test
    fun 独立单图只在窄版匹配且可解码时整页等比绘制() {
        val original = "OPS/plate.jpeg"
        val slim = "OPS/plate~slim.png"
        val paths = EpubResourcePaths(listOf(original, slim))
        val source = ImageBitmap(75, 100)
        val narrow = ImageBitmap(45, 100)
        val viewport = IntSize(360, 720)
        val paper = Rect(-20f, -40f, 380f, 760f)
        val html = chapter(listOf(EpubElement("img", mapOf("src" to "plate.jpeg"), emptyList())))
        val wide = chapter(listOf(EpubElement("img", mapOf("src" to "plate.jpeg", "width" to "85%"), emptyList())))
        for (book in listOf(svgTitlePage(), html, wide).map { it.copy(resourcePaths = paths) }) {
            val root = styleChapter(book)
            val decision = assertNotNull(decideFullPageImage(book, root))
            val variant = assertNotNull(fullscreenImageVariant(book, decision, original, viewport, paper))
            assertEquals(original, variant.copy(targetAspectRatio = .8).select {
                if (it == slim) IntSize(45, 100) else IntSize(75, 100)
            })
            fun page(decoded: ImageBitmap?) = paginateChapterWithImageMetadata(
                book, root, viewport.width, viewport.height, measurer, checkCancellation = {}, paperBounds = paper,
                layoutContract = ChapterLayoutContract.FrozenPublication, fullscreenVariant = variant,
                imageMetadataFor = { EpubImageMetadata(it, true, true, IntSize(if (it == slim) 450 else 750, 1000)) },
                imageFor = { if (it == slim) decoded else source },
            ).single()
            val full = page(narrow)
            assertTrue(full.fullPageArtwork)
            val image = full.images.single()
            assertEquals(slim, image.resourcePath)
            val rect = image.bitmapDestination(narrow, paper)
            assertEquals(400f, rect.width, .01f)
            assertEquals(400f / .45f, rect.height, .01f)
            val fallback = page(null)
            assertFalse(fallback.fullPageArtwork)
            assertEquals(original, fallback.images.single().resourcePath)
        }
        val captioned = svgTitlePage(caption = "说明").copy(resourcePaths = paths)
        assertNull(decideFullPageImage(captioned, styleChapter(captioned)))
    }

    @Test
    fun SVG局部插图偏移裁切图注不进入独立扉页() {
        val portrait = ImageBitmap(1000, 1443)
        val paths = EpubResourcePaths(listOf("OPS/plate.jpeg", "OPS/other/plate.jpeg"), declaredCoverPath = "OPS/plate.jpeg")
        for (book in listOf(
            svgTitlePage(image = mapOf("width" to "950")), svgTitlePage(image = mapOf("height" to "1200")),
            svgTitlePage(image = mapOf("x" to "12")), svgTitlePage(image = mapOf("transform" to "scale(.9)")),
            svgTitlePage(svg = mapOf("width" to "90%")), svgTitlePage(svg = mapOf("height" to "85%")),
            svgTitlePage(image = mapOf("preserveAspectRatio" to "none")),
            svgTitlePage(image = mapOf("xlink:href" to "other/plate.jpeg")),
            svgTitlePage(image = mapOf("xlink:href" to "missing/plate.jpeg")),
            svgTitlePage(svg = mapOf("preserveAspectRatio" to "xMidYMid slice")),
            svgTitlePage(svg = mapOf("viewBox" to "10 0 1000 1443")),
            svgTitlePage(caption = "图注"),
        )) assertTrue(paginate(book.copy(resourcePaths = paths)) { portrait }.none { it.fullPageArtwork })
        assertFalse(paginate(svgTitlePage()) { ImageBitmap(300, 433) }.first().fullPageArtwork)
    }

    private fun svgTitlePage(
        svg: Map<String, String> = emptyMap(), image: Map<String, String> = emptyMap(), caption: String = "",
    ): EpubChapter {
        val art = EpubElement("image", mapOf("width" to "1000", "height" to "1443",
            "xlink:href" to "plate.jpeg") + image, emptyList())
        val frame = EpubElement("svg", mapOf("width" to "100%", "height" to "100%",
            "viewBox" to "0 0 1000 1443", "preserveAspectRatio" to "xMidYMid meet") + svg, listOf(art))
        return chapter(listOf(EpubElement("div", emptyMap(), listOf(frame, EpubText(caption))))).copy(
            spineIndex = 1, resourcePaths = EpubResourcePaths(listOf("OPS/plate.jpeg", "OPS/cover.jpg")),
        )
    }

    @Test
    fun 连续通栏竖图按可用空间分页并保留原图顺序() {
        val book = pictureSequence()
        val first = ImageBitmap(985, 1284)
        val second = ImageBitmap(823, 1107)
        val pages = paginate(book) { if (it.endsWith("first.jpg")) first else second }
        assertTrue(pages.none { it.fullPageArtwork || it.preserveScrollViewport })
        val images = pages.flatMap { it.images }
        assertEquals(listOf(first, second), images.map { it.bitmap })
        for (image in images) {
            val bitmap = assertNotNull(image.bitmap)
            assertEquals(bitmap.width.toFloat() / bitmap.height, image.contentRect.width / image.contentRect.height, .001f)
            assertNotNull(image.cfi)
        }
    }

    @Test
    fun 连续图片夹有正文链接装饰或不合格图片时整章保留文流() {
        val portrait = ImageBitmap(600, 900)
        for (book in listOf(
            pictureSequence(caption = "图注"), pictureSequence(link = true), pictureSequence(gallery = true),
            pictureSequence("img{width:50%}"), pictureSequence("div{border:1px solid red}"),
            pictureSequence("div::after{content:'说明'}"), pictureSequence(),
        )) assertTrue(paginate(book) { portrait }.none { it.fullPageArtwork })
        for (other in listOf(null, ImageBitmap(300, 400), ImageBitmap(900, 600))) {
            val pages = paginate(pictureSequence()) { if (it.endsWith("first.jpg")) portrait else other }
            assertTrue(pages.none { it.fullPageArtwork })
        }
    }

    private fun pictureSequence(
        extra: String = "", caption: String = "", link: Boolean = false, gallery: Boolean = false,
    ): EpubChapter {
        val first = img(src = "https://example.org/first.jpg")
        val second = img(src = "https://example.org/second.jpg")
        val content = if (link) EpubElement("a", mapOf("href" to "#next"), listOf(second)) else second
        val attributes = if (gallery) mapOf("class" to "duokan-image-gallery") else emptyMap()
        return chapter(listOf(
            EpubElement("div", attributes, listOf(first)), EpubText("\n  "),
            EpubElement("div", emptyMap(), listOf(content, EpubText(caption))),
        ), stylesheet = "div{text-align:center;margin:1em 0}img{display:inline;width:100%}$extra")
    }

    @Test
    fun 小图长图和带正文或装饰的图保留原排版() {
        val portrait = ImageBitmap(600, 900)
        for (chapter in listOf(titlePage(), titlePage("img{width:60%}"),
            titlePage("div{box-shadow:0 2px 4px black}"), titlePage(text = "说明"))) {
            assertFalse(paginate(chapter) { portrait }.first().fullPageArtwork)
        }
        for (image in listOf(ImageBitmap(599, 900), ImageBitmap(600, 1201), ImageBitmap(900, 600))) {
            assertFalse(paginate(titlePage()) { image }.first().fullPageArtwork)
        }
    }

    private fun titlePage(extra: String = "", text: String = ""): EpubChapter {
        val frame = EpubElement("div", emptyMap(), listOf(img(src = "title.jpg"), EpubText(text)))
        val css = "body{margin:0 5pt}div{text-align:center}img{width:100%;height:auto}$extra"
        return chapter(listOf(frame), stylesheet = css).copy(resourcePaths = EpubResourcePaths(listOf("OPS/title.jpg")))
    }

    @Test
    fun 双百分百单图在整纸等比居中并保留来源和原始比例() {
        val frame = EpubElement("div", emptyMap(), listOf(img(src = "art.png")))
        val css = "html,body,div,img{width:100%;height:100%}div{position:relative;display:flex;" +
            "justify-content:center;align-items:center}img{object-fit:fill}"
        val book = chapter(listOf(frame), stylesheet = css).copy(spineIndex = 5)
        val page = paginate(book) { bitmap }.single()
        val image = page.images.single()
        assertTrue(page.fullPageArtwork && page.isCssFullPageImage)
        assertEquals("OPS/art.png", image.resourcePath)
        assertNotNull(image.cfi)
        assertTrue(assertNotNull(image.fullPagePaint).contain)
        assertEquals(Rect(0f, 100f, 300f, 200f), image.bitmapDestination(bitmap, Rect(0f, 0f, 300f, 300f)))
        assertEquals(Rect(30f, 0f, 330f, 100f), image.bitmapDestination(bitmap, Rect(0f, 0f, 360f, 100f)))
        val missing = paginate(book) { null }.single()
        assertFalse(missing.fullPageArtwork)
        assertTrue(missing.images.single().drawMissingPlaceholder)
    }

    @Test
    fun 双百分百图片保留受限容器和作者装饰() {
        val frame = EpubElement("div", emptyMap(), listOf(img()))
        val css = "html,body,div,img{width:100%;height:100%}"
        for (extra in listOf("div{height:50%}", "div{padding:8px}", "div{width:70%}", "img{max-height:80%}",
            "img{border-radius:8px}", "img{position:absolute}", "div{position:relative;left:1em}",
            "div::after{content:'说明'}", "div{background:red}", "img{height:auto}")) {
            val chapter = chapter(listOf(frame), stylesheet = css + extra)
            assertNull(decideFullPageImage(chapter, styleChapter(chapter)), extra)
        }
    }

    @Test
    fun `fixedPage单图默认contain忽略作者尺寸并保留有效图片CFI命中`() {
        val chapter = chapter(
            listOf(img(width = "0", height = "0")),
            layout = EpubLayoutExtension(layout = EpubLayoutType.FixedPage),
        )

        val page = paginate(chapter, imageFor = { smallBitmap }).single()
        val image = page.images.single()
        val index = ChapterCfiIndex(chapter)

        assertEquals("", page.sourceText)
        assertEquals(0, page.firstOffset)
        assertEquals(0, page.endOffset)
        assertTrue(page.lines.isEmpty())
        assertTrue(page.backgrounds.isEmpty())
        assertTrue(page.textSlices.isEmpty())
        assertEquals(0, image.anchorOffset)
        assertEquals("OPS/cover.png", image.resourcePath)
        assertEquals(200f, image.rect.width, 0.01f)
        assertEquals(200f / 3f, image.rect.height, 0.01f)
        assertEquals((200f - image.rect.height) / 2f, image.rect.top, 0.01f)
        assertEquals(image.cfi, page.firstCfi)
        assertEquals(image.cfi, page.endCfi)
        assertEquals(DocumentPoint(listOf(0, 0), null), index.resolve(assertNotNull(image.cfi)))
        assertEquals(image.cfi, page.hitTest(image.rect.center, index)?.cfi)
    }

    @Test
    fun `fullscreen横图以中心裁切到视口比例`() {
        val page = paginate(chapter(listOf(img()), "duokan-page-fullscreen"), imageFor = { bitmap }).single()
        val image = page.images.single()

        assertEquals(0f, image.rect.left)
        assertEquals(0f, image.rect.top)
        assertEquals(200f, image.rect.width)
        assertEquals(200f, image.rect.height)
        assertEquals(Rect(-200f, 0f, 400f, 200f), image.drawRect)
    }

    @Test
    fun `fullscreenspread左右标记分别贴齐源图裁切边`() {
        val left = paginate(chapter(listOf(img()), "duokan-page-fullscreen-spread-left"), imageFor = { bitmap })
            .single().images.single().drawRect
        val right = paginate(chapter(listOf(img()), "duokan-page-fullscreen-spread-right"), imageFor = { bitmap })
            .single().images.single().drawRect

        assertEquals(Rect(0f, 0f, 600f, 200f), left)
        assertEquals(Rect(-400f, 0f, 200f, 200f), right)
    }

    @Test
    fun `fitWindow与fullscreen并存时contain优先`() {
        val page = paginate(
            chapter(listOf(img()), "duokan-page-fullscreen duokan-page-fitwindow"),
            imageFor = { bitmap },
        ).single()

        assertEquals(200f, page.images.single().rect.width, 0.01f)
        assertTrue(page.images.single().rect.top > 0f)
    }

    @Test
    fun `稳定页观察器一次提交图片页并标记完成`() {
        val chapter = chapter(listOf(img()), "duokan-page-fullscreen")
        val published = mutableListOf<Pair<List<ReaderPage>, Boolean>>()

        val pages = paginateChapterWithCancellation(
            chapter = chapter,
            styledRoot = styleChapter(chapter),
            viewportWidth = 200,
            viewportHeight = 200,
            textMeasurer = measurer,
            checkCancellation = {},
            onStablePages = { added, complete -> published += added to complete },
            imageFor = { bitmap },
        )

        assertEquals(1, published.size)
        assertEquals(true, published.single().second)
        assertEquals(1, published.single().first.size)
        assertSame(pages.single(), published.single().first.single())
    }

    @Test
    fun `fixed layout多图和可见正文回退`() {
        val fixed = EpubLayoutExtension(layout = EpubLayoutType.FixedPage)
        val twoImages = chapter(listOf(img(), img()), layout = fixed)
        val textAndImage = chapter(listOf(EpubText("保留正文"), img()), layout = fixed)

        val multiple = paginate(twoImages, imageFor = { bitmap })
        val mixed = paginate(textAndImage, imageFor = { bitmap })

        assertEquals("", multiple.joinToString("") { it.sourceText })
        assertEquals(2, multiple.sumOf { it.images.size })
        assertTrue(multiple.flatMap { it.images }.all { it.cfi != null && it.domPath != null })
        assertEquals("保留正文", mixed.joinToString("") { it.sourceText })
        assertTrue(mixed.any { page -> page.lines.any { it.sourceRuns.isNotEmpty() } })
        assertEquals(1, mixed.sumOf { it.images.size })
    }

    @Test
    fun `reflow显式整页标记带正文仍整页显示并吞掉正文`() {
        val marked = chapter(listOf(EpubText("源引擎会吞掉的正文"), img()), "duokan-page-fullscreen")

        val page = paginate(marked, imageFor = { bitmap }).single()

        assertEquals("", page.sourceText)
        assertTrue(page.lines.isEmpty())
        assertEquals(1, page.images.size)
        assertEquals(0f, page.images.single().rect.left)
        assertEquals(0f, page.images.single().rect.top)
        assertEquals(200f, page.images.single().rect.width)
        assertEquals(200f, page.images.single().rect.height)
        assertNotNull(page.images.single().cfi)
    }

    @Test
    fun `fixed layout忽略画廊和HTML及CSS尺寸约束`() {
        val fixed = chapter(
            listOf(EpubElement("div", mapOf("class" to "duokan-image-gallery"), listOf(img("100", "50")))),
            layout = EpubLayoutExtension(layout = EpubLayoutType.ComicsFrame),
            stylesheet = "img { width: 20px; height: 10px; margin: 3px; transform: translateX(1px); position:absolute; }",
        )
        val explicit = chapter(
            listOf(EpubElement("div", mapOf("class" to "duokan-image-gallery"), listOf(img("100", "50")))),
            properties = "duokan-page-fullscreen",
            stylesheet = "img { width: 20px; height: 10px; margin: 3px; transform: translateX(1px); position:absolute; }",
        )

        val page = paginate(fixed, imageFor = { bitmap }).single()
        val explicitPage = paginate(explicit, imageFor = { bitmap }).single()

        assertEquals("", page.sourceText)
        assertEquals(1, page.images.size)
        assertEquals(0f, page.images.single().rect.left)
        assertEquals(200f, page.images.single().rect.width)
        assertEquals(200f / 3f, page.images.single().rect.height, 0.01f)
        assertEquals("", explicitPage.sourceText)
        assertEquals(1, explicitPage.images.size)
        assertEquals(200f, explicitPage.images.single().rect.width)
        assertEquals(200f, explicitPage.images.single().rect.height)
    }

    @Test
    fun `fixed fullscreen整页按spread左右裁切并且fitWindow仍contain`() {
        val layout = EpubLayoutExtension(layout = EpubLayoutType.TransverseComic)
        val left = paginate(
            chapter(listOf(img()), "duokan-page-fullscreen-spread-left", layout),
            imageFor = { bitmap },
        ).single().images.single()
        val right = paginate(
            chapter(listOf(img()), "duokan-page-fullscreen-spread-right", layout),
            imageFor = { bitmap },
        ).single().images.single()
        val fitWindow = paginate(
            chapter(listOf(img()), "duokan-page-fullscreen-spread-left duokan-page-fitwindow", layout),
            imageFor = { bitmap },
        ).single().images.single()

        assertEquals(Rect(0f, 0f, 600f, 200f), left.drawRect)
        assertEquals(Rect(-400f, 0f, 200f, 200f), right.drawRect)
        assertNull(fitWindow.drawRect)
    }

    @Test
    fun `未声明整页时单图保留普通文流`() {
        val page = paginate(chapter(listOf(img())), imageFor = { bitmap }).single()
        val authoredFullbleed = paginate(
            chapter(
                listOf(img()),
                stylesheet = "img { width: 100%; height: 100%; max-width: 100%; float: left; }",
            ),
            imageFor = { bitmap },
        ).single()
        val cancellingPercentMargins = paginate(
            chapter(listOf(img()), stylesheet = "img { margin: 5% -5% -5% 5%; }"),
            imageFor = { bitmap },
        ).single()

        assertEquals("", page.sourceText)
        assertEquals(1, page.images.size)
        assertEquals(200f, page.images.single().rect.width, 0.01f)
        assertEquals(200f / 3f, page.images.single().rect.height, 0.01f)
        assertEquals(0f, page.images.single().rect.top, .01f)
        assertFalse(authoredFullbleed.fullPageArtwork)
        assertFalse(cancellingPercentMargins.fullPageArtwork)
    }

    @Test
    fun `画廊类不自动产生整页单图`() {
        val htmlGallery = paginate(
            chapter(listOf(img()), htmlAttributes = mapOf("class" to "duokan-image-gallery")),
            imageFor = { bitmap },
        ).single().images.single()
        val bodyGallery = paginate(
            chapter(listOf(img()), bodyAttributes = mapOf("class" to "duokan-image-gallery")),
            imageFor = { bitmap },
        ).single().images.single()
        val divGallery = paginate(
            chapter(listOf(EpubElement(
                "div",
                mapOf("class" to "duokan-image-gallery"),
                listOf(img()),
            ))),
            imageFor = { bitmap },
        ).single().images.single()

        assertNull(htmlGallery.fullPagePaint)
        assertEquals(0f, bodyGallery.rect.top, 0.01f)
        assertEquals(0f, divGallery.rect.top, 0.01f)
    }

    @Test
    fun `fixed分析在hidden祖先处剪枝且不计其显式可见后代正文`() {
        val fixed = chapter(
            listOf(
                img(),
                EpubElement(
                    "div",
                    mapOf("class" to "hidden"),
                    listOf(EpubElement("span", mapOf("class" to "shown"), listOf(EpubText("hidden branch text")))),
                ),
            ),
            layout = EpubLayoutExtension(layout = EpubLayoutType.FixedPage),
            stylesheet = ".hidden { visibility: hidden } .shown { visibility: visible }",
        )

        val page = paginate(fixed, imageFor = { bitmap }).single()

        assertEquals("", page.sourceText)
        assertEquals(1, page.images.size)
        assertEquals(200f, page.images.single().rect.width)
    }

    @Test
    fun `reflow自动整页被HTML尺寸CSS布局画廊多图和正文阻止`() {
        val cases = listOf(
            chapter(listOf(img(width = "100"))),
            chapter(listOf(img()), stylesheet = "img { width: 100px; }"),
            chapter(listOf(img()), stylesheet = "img { max-height: 100%; }"),
            chapter(listOf(img()), stylesheet = "img { transform: translateX(1px); }"),
            chapter(listOf(img()), stylesheet = "img { margin-left: 1px; }"),
            chapter(listOf(img()), stylesheet = "img { margin-left: 1%; }"),
            chapter(listOf(img()), stylesheet = "img { margin: 0 10% 0 0; }"),
            chapter(listOf(img()), stylesheet = "img { position: relative; }"),
            chapter(listOf(img()), stylesheet = "img { position: absolute; }"),
            chapter(listOf(img()), stylesheet = "img { position: fixed; }"),
            chapter(listOf(img()), stylesheet = "img { position: sticky; }"),
            chapter(listOf(EpubElement("div", mapOf("class" to "duokan-image-gallery"), listOf(img())))),
        )

        cases.forEach { candidate ->
            val page = paginate(candidate, imageFor = { bitmap }).first()
            assertEquals(0f, page.images.single().rect.top, 0.01f)
        }

        val textAndImage = paginate(chapter(listOf(EpubText("正文"), img())), imageFor = { bitmap }).single()
        assertEquals("正文", textAndImage.sourceText)
        assertTrue(textAndImage.lines.any { it.sourceRuns.isNotEmpty() })

        val multiple = paginate(chapter(listOf(img(), img())), imageFor = { bitmap }).single()
        assertEquals(2, multiple.images.size)
        assertEquals(0f, multiple.images.first().rect.top)
        assertTrue(multiple.images.all { it.rect.height < 200f })
    }

    @Test
    fun `vertical comic仅在额外声明全屏时启用整页`() {
        val vertical = EpubLayoutExtension(layout = EpubLayoutType.VerticalComic)
        val explicit = chapter(listOf(img()), "duokan-page-fullscreen", vertical)
        val automatic = chapter(listOf(img()), layout = vertical)

        val explicitPage = paginate(explicit, imageFor = { bitmap }).single()
        val automaticPage = paginate(automatic, imageFor = { bitmap }).single()

        assertEquals(200f, explicitPage.images.single().rect.width)
        assertEquals(200f, explicitPage.images.single().rect.height)
        assertFalse(automaticPage.fullPageArtwork)
    }

    @Test
    fun `固定版和普通版缺资源回退且显式全屏保留空背景页`() {
        val fixed = chapter(listOf(img()), layout = EpubLayoutExtension(layout = EpubLayoutType.FixedPage))
        val fixedPathMissing = chapter(
            listOf(img(src = "https://")),
            layout = EpubLayoutExtension(layout = EpubLayoutType.TransverseComic),
        )
        val marked = chapter(listOf(img()), "duokan-page-fullscreen")
        val automatic = chapter(listOf(img()))

        val fixedFallback = paginate(fixed, imageFor = { null }).single()
        val fixedPathFallback = paginate(fixedPathMissing, imageFor = { error("invalid image path must not load") }).single()
        val markedBlank = paginate(marked, imageFor = { null }).single()
        val automaticBlank = paginate(automatic, imageFor = { null }).single()
        val markedPathMissing = paginate(
            chapter(listOf(img(src = "https://")), "duokan-page-fullscreen"),
            imageFor = { error("invalid image path must not load") },
        ).single()
        val automaticPathMissing = paginate(
            chapter(listOf(img(src = "https://"))),
            imageFor = { error("invalid image path must not load") },
        ).single()

        assertEquals(1, fixedFallback.images.size)
        assertNull(fixedFallback.images.single().bitmap)
        assertTrue(fixedFallback.images.single().drawMissingPlaceholder)
        assertEquals(1, fixedPathFallback.images.size)
        assertNull(fixedPathFallback.images.single().resourcePath)
        assertTrue(fixedPathFallback.images.single().drawMissingPlaceholder)
        for (page in listOf(automaticBlank, automaticPathMissing)) {
            assertFalse(page.fullPageArtwork)
            assertTrue(page.images.single().drawMissingPlaceholder)
        }
        listOf(markedBlank, markedPathMissing).forEach { page ->
            val image = page.images.single()
            assertEquals("", page.sourceText)
            assertNull(image.bitmap)
            assertFalse(image.drawMissingPlaceholder)
            assertEquals(0f, image.rect.left)
            assertEquals(0f, image.rect.top)
            assertEquals(200f, image.rect.width)
            assertEquals(200f, image.rect.height)
            assertNotNull(image.cfi)
        }
        assertNull(markedPathMissing.images.single().resourcePath)
        assertNull(automaticPathMissing.images.single().resourcePath)
        assertEquals(
            DocumentPoint(listOf(0, 0), null),
            ChapterCfiIndex(marked).resolve(markedBlank.images.single().cfi!!),
        )
    }

    @Test
    fun `reflow顯式fullscreen优先整页且fitWindow继续contain`() {
        val fullscreen = paginate(chapter(listOf(EpubText("正文"), img()), "duokan-page-fullscreen"), imageFor = { bitmap })
            .single().images.single()
        val fitWindow = paginate(
            chapter(listOf(img()), "duokan-page-fullscreen duokan-page-fitwindow"),
            imageFor = { bitmap },
        ).single().images.single()

        assertNotNull(fullscreen.drawRect)
        assertNull(fitWindow.drawRect)
        assertEquals(200f, fitWindow.rect.width, 0.01f)
        assertEquals(200f / 3f, fitWindow.rect.height, 0.01f)
    }

    @Test
    fun `缺少原文图片CFI仍生成整页且不伪造CFI`() {
        val explicitChapter = chapter(listOf(img(src = "https://")), "duokan-page-fullscreen")
        val automaticChapter = chapter(listOf(img(src = "https://")))
        fun withoutImagePath(chapter: EpubChapter): StyledElement {
            val styled = styleChapter(chapter)
            val body = styled.children.filterIsInstance<StyledElement>().single()
            val image = body.children.filterIsInstance<StyledElement>().single().copy(sourcePath = null)
            return styled.copy(children = listOf(body.copy(children = listOf(image))))
        }

        val page = paginate(explicitChapter, withoutImagePath(explicitChapter), imageFor = { null }).single()
        val automaticPage = paginate(automaticChapter, withoutImagePath(automaticChapter), imageFor = { null }).single()

        assertEquals("", page.sourceText)
        assertEquals(1, page.images.size)
        assertNull(page.firstCfi)
        assertNull(page.images.single().cfi)
        assertNull(page.images.single().domPath)
        assertNull(page.images.single().resourcePath)
        assertNull(page.images.single().bitmap)
        assertFalse(page.images.single().drawMissingPlaceholder)
        assertEquals("", automaticPage.sourceText)
        assertNull(automaticPage.firstCfi)
        assertNull(automaticPage.images.single().cfi)
        assertNull(automaticPage.images.single().resourcePath)
        assertNull(automaticPage.images.single().bitmap)
        assertTrue(automaticPage.images.single().drawMissingPlaceholder)
        assertEquals(0f, automaticPage.images.single().rect.top)
    }

    @Test
    fun `object data图像正式整页分页且备用内容叶不参与扫描`() {
        val chapter = chapter(listOf(EpubElement(
            "object",
            mapOf("data" to "cover.png"),
            listOf(EpubText("备用正文"), EpubElement("img", mapOf("src" to "backup.png"), emptyList())),
        )), "duokan-page-fitwindow")
        val requestedPaths = mutableListOf<String>()

        val page = paginate(chapter) { path -> requestedPaths += path; bitmap }.single()

        assertEquals(listOf("OPS/cover.png"), requestedPaths)
        assertEquals("", page.sourceText)
        assertEquals(1, page.images.size)
        assertEquals("OPS/cover.png", page.images.single().resourcePath)
        assertSame(bitmap, page.images.single().bitmap)
        assertTrue(page.images.single().rect.top > 0f)
        assertNotNull(page.images.single().cfi)
    }

    @Test
    fun `不可定位的图片节点仍生成整页并保留空CFI`() {
        val chapter = chapter(listOf(img()), "duokan-page-fullscreen")
        val styled = styleChapter(chapter)
        val body = styled.children.filterIsInstance<StyledElement>().single()
        val image = body.children.filterIsInstance<StyledElement>().single().copy(sourcePath = listOf(99))
        val unlocatable = styled.copy(children = listOf(body.copy(children = listOf(image))))

        val page = paginate(chapter, unlocatable, imageFor = { bitmap }).single()

        assertEquals("", page.sourceText)
        assertEquals(1, page.images.size)
        assertNull(page.images.single().cfi)
        assertNotNull(page.images.single().drawRect)
    }

    private fun paginate(chapter: EpubChapter, imageFor: (String) -> ImageBitmap?): List<ReaderPage> = paginateChapter(
        chapter,
        styleChapter(chapter),
        viewportWidth = 200,
        viewportHeight = 200,
        textMeasurer = measurer,
        imageFor = imageFor,
    )

    private fun paginate(
        chapter: EpubChapter,
        styledRoot: StyledElement,
        imageFor: (String) -> ImageBitmap?,
    ): List<ReaderPage> = paginateChapter(
        chapter,
        styledRoot,
        viewportWidth = 200,
        viewportHeight = 200,
        textMeasurer = measurer,
        imageFor = imageFor,
    )

    private fun chapter(
        children: List<EpubNode>,
        properties: String? = null,
        layout: EpubLayoutExtension = EpubLayoutExtension.none,
        stylesheet: String? = null,
        htmlAttributes: Map<String, String> = emptyMap(),
        bodyAttributes: Map<String, String> = emptyMap(),
    ): EpubChapter {
        val path = "OPS/full-page.xhtml"
        return EpubChapter(
            spineIndex = 0,
            path = path,
            root = EpubElement("html", htmlAttributes, listOf(EpubElement("body", bodyAttributes, children))),
            styleSheets = listOf(EpubStyleSheet(
                path,
                "html,body { margin:0; padding:0 } img { display:block } ${stylesheet.orEmpty()}",
            )),
            spineProperties = EpubSpineProperties(properties?.split(Regex("\\s+")) ?: emptyList()),
            layoutExtension = layout,
        )
    }

    private fun img(width: String? = null, height: String? = null, src: String = "cover.png"): EpubElement = EpubElement(
        "img",
        buildMap {
            put("src", src)
            width?.let { put("width", it) }
            height?.let { put("height", it) }
        },
        emptyList(),
    )
}

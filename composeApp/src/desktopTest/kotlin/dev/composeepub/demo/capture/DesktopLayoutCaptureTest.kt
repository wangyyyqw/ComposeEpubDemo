package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.DEFAULT_LINE_HEIGHT
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.prepareStyledChapter
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.resolveBlockMargins
import dev.composeepub.demo.css.resolveBoxWidth
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubTocEntry
import dev.composeepub.demo.epub.EpubTocSource
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderBackground
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.analyzeFullPageImageTree
import dev.composeepub.demo.layout.applyProseSpacingDefaults
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.BookFontResolution
import dev.composeepub.demo.ui.BookFonts
import dev.composeepub.demo.ui.FrozenFontRequest
import dev.composeepub.demo.ui.ReaderImageResources
import dev.composeepub.demo.ui.drawPaperPage
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import dev.composeepub.demo.ui.sampleDesktopFullPage
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

private const val INSET = 16
private const val DPR = 3
private const val BASE_FONT_SIZE = 16f
private const val LINE_HEIGHT = 1.6f
private const val TRIM_TEXT_EDGES = true
private val cssDensity = Density(1f, 1f)

/** 采集与正式桌面会话共用的正文投影树；不在 CaptureStyles 中重新推导计算值。 */
internal fun captureProjectedChapter(styled: StyledChapter): StyledChapter = styled.copy(
    root = applyProseSpacingDefaults(styled.root),
)

/** 采集分页的唯一入口：正式 contract、图片元数据与真实 bitmap 解码均在此接线。 */
internal fun EpubBook.paginateCaptureChapter(
    chapter: EpubChapter,
    projected: StyledChapter,
    size: IntSize,
    measurer: TextMeasurer,
    fontFamilyFor: (List<String>) -> FontFamily? = { null },
): List<ReaderPage> {
    val directory = Files.createTempDirectory("epub-capture-images-").toFile()
    return try {
        val resources = ReaderImageResources(directory.absolutePath.toPath(), sampleFullPage = ::sampleDesktopFullPage, decodeImage = { bytes ->
            runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
        })
        val worker = Mutex()
        runBlocking {
            try {
                val images = resources.prepareWithMetadata(chapter, projected, size, DPR.toFloat(),
                    probeArchive = { path -> worker.withLock { probeImageResource(path) } },
                    readArchive = { path -> worker.withLock { readResource(path, resources.archiveImageByteLimit) } })
                paginateChapterWithImageMetadata(
                    chapter, projected.root, size.width, size.height, measurer,
                    fontFamilyFor = fontFamilyFor, trimTextEdges = TRIM_TEXT_EDGES,
                    checkCancellation = {}, imageMetadataFor = images.metadata::get,
                    fullscreenVariant = images.fullscreenVariant,
                    layoutContract = ChapterLayoutContract.FrozenPublication,
                    paperBounds = Rect(-INSET.toFloat(), -INSET.toFloat(),
                        size.width + INSET.toFloat(), size.height + INSET.toFloat()),
                ) { path -> images.bitmaps[path] }
            } finally {
                resources.close()
                withContext(NonCancellable) { resources.awaitClosed() }
            }
        }
    } finally {
        directory.deleteRecursively()
    }
}

private class CaptureViewport {
    val width = checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_WIDTH")).toInt()
    val height = checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_HEIGHT")).toInt()
    val author = System.getenv("COMPOSE_EPUB_CAPTURE_STYLE_MODE") == "author"
    val readerStyle = if (author) null else CssReaderStyle(
        fontSize = checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONT_SIZE")).toFloat(),
        lineHeightMultiplier = LINE_HEIGHT,
    )
    val baseLineHeight = DEFAULT_LINE_HEIGHT.takeIf { author }
    val pageSize = Size((width + INSET * 2).toFloat(), (height + INSET * 2).toFloat())
}

class DesktopLayoutCaptureTest {
    @Test
    fun `正式采集准备选择精确slim且拒绝仅大小写候选并保留实际解码路径`() {
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        for (candidate in listOf("OPS/cover~slim.png", "OPS/COVER~SLIM.PNG")) {
            val exact = candidate == "OPS/cover~slim.png"
            val expected = if (exact) candidate else "OPS/cover.png"
            val entries = mapOf(
                "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
                "OPS/book.opf" to ("<package><manifest><item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/></manifest>" +
                    "<spine><itemref idref='c' properties='duokan-page-fullscreen'/></spine></package>").encodeToByteArray(),
                "OPS/chapter.xhtml" to "<html><body><svg><image href='cover.png'/></svg></body></html>".encodeToByteArray(),
                "OPS/cover.png" to captureImagePng(12, 8, 0xff386641.toInt()),
                candidate to captureImagePng(4, 8, 0xff7353a5.toInt()),
            )
            withEpubBook(entries) { book ->
                val chapter = book.loadChapter(0)
                val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
                val projected = captureProjectedChapter(styled)
                assertSame(assertNotNull(styled.resourcePaths), projected.resourcePaths)
                assertNotNull(book.readResource("OPS/cover~slim.png"))
                val pages = book.paginateCaptureChapter(chapter, projected, IntSize(100, 200), measurer)
                val image = pages.single().images.single()
                assertEquals(expected, image.resourcePath)
                val bitmap = assertNotNull(image.bitmap)
                assertEquals(if (exact) IntSize(4, 8) else IntSize(12, 8), IntSize(bitmap.width, bitmap.height))
                val capture = captureChapter(chapter, pages) { _, _ -> }
                val captured = (capture["pages"] as List<*>).single() as Map<*, *>
                assertEquals(listOf(expected), (captured["objects"] as List<*>).map { (it as Map<*, *>)["ref"] })
                assertEquals(listOf(mapOf("ref" to expected, "decoded" to true)), captured["images"])
            }
        }
    }

    @Test
    fun `采集整纸作者底色覆盖边距且半透明背景只合成一次`() {
        val output = File.createTempFile("epub-capture-paper-", ".png")
        try {
            for ((background, expected) in listOf(
                null to 0xFFFFFFFF.toInt(),
                Color(0xFF123456) to 0xFF123456.toInt(),
                Color(0x80FF0000) to 0xFFFF7F7F.toInt(),
            )) {
                val page = ReaderPage(
                    spineIndex = 0, chapterPath = "paper.xhtml", viewportWidth = 40, viewportHeight = 30,
                    firstOffset = 0, endOffset = 0, sourceText = "", firstCfi = null, endCfi = null,
                    lines = emptyList(), images = emptyList(), textSlices = emptyList(),
                    backgrounds = listOf(ReaderBackground(Color.Green, Rect(4f, 4f, 8f, 8f))),
                    authorPageBackground = background,
                )
                paintPng(page, output, Size(72f, 62f))
                val image = checkNotNull(ImageIO.read(output))
                assertEquals(216, image.width)
                assertEquals(186, image.height)
                for ((x, y) in listOf(0 to 0, 215 to 0, 0 to 185, 215 to 185, 108 to 93)) {
                    assertEquals(expected, image.getRGB(x, y), "作者背景 $background，像素 ($x,$y)")
                }
                assertEquals(0xFF00FF00.toInt(), image.getRGB(66, 66), "内容背景仍覆盖纸底")
            }
        } finally {
            output.delete()
        }
    }

    @Test
    fun capture() {
        val inputs = System.getenv("COMPOSE_EPUB_CAPTURE_INPUTS") ?: return
        val output = File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_OUT")))
        val fonts = CaptureFonts(File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONTS"))))
        val viewport = CaptureViewport()
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            val measurer = TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr)
            for (input in inputs.lineSequence()) {
                val file = File(input)
                captureBook(file, File(output, file.nameWithoutExtension), fonts, measurer, viewport)
            }
        } finally {
            fonts.close()
            Locale.setDefault(originalLocale)
        }
    }
}

private fun captureImagePng(width: Int, height: Int, color: Int): ByteArray =
    Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(color)
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
        }
    }

private fun captureBook(input: File, output: File, fonts: CaptureFonts, measurer: TextMeasurer, viewport: CaptureViewport) {
    check(output.mkdir()) { "无法创建采集目录 $output" }
    fonts.requests.clear()
    fonts.identities.clear()
    val book = EpubBook.open(input.absolutePath.toPath())
    val layout = try {
        bookLayout(input, book, viewport, fonts, captureChapters(book, output, fonts, measurer, viewport))
    } finally {
        book.close()
    }
    File(output, "layout.json").writeText(encodeJson(layout) + "\n")
}

private fun captureChapters(
    book: EpubBook,
    output: File,
    fonts: CaptureFonts,
    measurer: TextMeasurer,
    viewport: CaptureViewport,
): List<CaptureJson> = book.chapters.indices.map { index ->
    val chapter = book.loadChapter(index)
    val styled = prepareStyledChapter(
        chapter, readerStyle = viewport.readerStyle, baseFontSize = BASE_FONT_SIZE,
        baseLineHeight = viewport.baseLineHeight, loadResource = book::readResource, popupContext = null,
        checkCancellation = {}, viewport = CssViewport(IntSize(viewport.width, viewport.height)),
    )
    val projected = captureProjectedChapter(styled)
    fonts.withChapter(styled, book::readFont) { resolve ->
        val pages = book.paginateCaptureChapter(chapter, projected, IntSize(viewport.width, viewport.height), measurer,
            fontFamilyFor = resolve)
        val styles = CaptureStyles(projected, fonts::resolutionFor, resolve as? FontRunResolver, viewport.width,
            fonts.embeddedNames(book.opfPath, styled, index))
        val warnings = chapter.captureLayoutWarnings(projected, viewport.width)
        val record = captureChapter(chapter, pages, styles, warnings) { page, name ->
            paintPng(page, File(output, name), viewport.pageSize)
        }
        if (viewport.author) record + ("authorNodes" to captureAuthorNodes(styled.root, pages, viewport.width.toFloat())) else record
    }
}

private data class AuthorBox(
    val contentWidth: Float, val borderWidth: Float, val left: Float?, val margin: List<Float>, val insetLeft: Float,
)

/** 作者计算值取自级联结果；宽度只在规则已知的普通横排块中使用正式盒求解器。 */
private fun captureAuthorNodes(root: StyledElement, pages: List<ReaderPage>, width: Float): List<CaptureJson> = buildList {
    val lines = linkedMapOf<List<Int>, CaptureJson>()
    for ((pageIndex, page) in pages.withIndex()) for (line in capturePaintedLines(page)) {
        val owner = line.sourceRuns.firstOrNull()?.domPath?.dropLast(1) ?: continue
        lines.putIfAbsent(owner, mapOf("page" to pageIndex, "x" to line.rect.left, "y" to line.rect.top,
            "width" to line.rect.width, "height" to line.rect.height))
    }
    fun visit(node: StyledElement, path: String, box: AuthorBox?) {
        add(mapOf("path" to path, "tag" to node.tag, "class" to node.attributes["class"].orEmpty(),
            "domPath" to node.sourcePath, "text" to node.children.filterIsInstance<StyledText>().joinToString("") { it.text },
            "css" to authorFields(node.style), "horizontalBox" to box?.fields(), "firstTextLine" to lines[node.sourcePath]))
        val children = node.children.filterIsInstance<StyledElement>().filter { it.source == StyledElementSource.Document }
        for ((index, child) in children.withIndex()) {
            val childBox = box?.let { child.style.authorBox(it.contentWidth, it.left?.plus(it.insetLeft)) }
            visit(child, "$path/${child.tag}[${index + 1}]", childBox)
        }
    }
    val body = if (root.tag == "body") root else root.children.filterIsInstance<StyledElement>().firstOrNull { it.tag == "body" }
    if (body != null) {
        val parent = if (root === body) AuthorBox(width, width, 0f, emptyList(), 0f) else root.style.authorBox(width, 0f)
        visit(body, "body", parent?.let { body.style.authorBox(it.contentWidth, it.left?.plus(it.insetLeft)) })
    }
}

private fun CssStyle.authorBox(containing: Float, origin: Float?): AuthorBox? {
    if (display != CssDisplay.Block || float != CssFloat.None || position in setOf(CssPosition.Absolute, CssPosition.Fixed) ||
        writingMode != CssWritingMode.HorizontalTb || aspectRatio != null || columnWidth != null || (columnCount ?: 1) > 1 ||
        transforms.isNotEmpty()) return null
    val content = resolveBoxWidth(containing)
    val outer = content + padding.left.resolve(containing) + padding.right.resolve(containing) + border.horizontal
    val resolved = resolveBlockMargins(containing, outer, replaced = false)
    val margins = listOf(resolved.top, resolved.right, resolved.bottom, resolved.left).map { it.resolve(containing) }
    val left = if (position == CssPosition.Static) origin?.plus(margins[3]) else null
    return AuthorBox(content, outer, left, margins, padding.left.resolve(containing) + border.left.effectiveWidth)
}

private fun AuthorBox.fields(): CaptureJson = mapOf(
    "contentWidth" to contentWidth, "borderWidth" to borderWidth, "left" to left, "usedMargin" to margin,
)

private fun authorFields(css: CssStyle): CaptureJson = mapOf(
    "fontSize" to css.fontSize, "lineHeight" to css.lineHeight, "fontFamilies" to css.fontFamilies,
    "fontWeight" to css.fontWeight, "fontStyle" to if (css.italic) "italic" else "normal",
    "direction" to css.direction.authorToken(), "writingMode" to css.writingMode.authorToken(),
    "whiteSpace" to css.whiteSpace.authorToken(), "textAlign" to css.textAlign.authorToken(),
    "display" to css.display.authorToken(), "boxSizing" to css.boxSizing.authorToken(),
    "colorArgb" to (css.color ?: capturePalette.text.toArgb().toUInt()).toLong(),
    "backgroundArgb" to (css.backgroundColor ?: 0u).toLong(),
    "padding" to listOf(css.padding.top, css.padding.right, css.padding.bottom, css.padding.left)
        .map { length -> length.resolveOrNull(0f).takeIf { length.calculation == null && length.unit.name == "Px" } },
    "border" to listOf(css.border.top, css.border.right, css.border.bottom, css.border.left).map { it.effectiveWidth },
)

private fun Enum<*>.authorToken(): String = name.replace(Regex("(?<=[a-z])([A-Z])"), "-$1").lowercase(Locale.ROOT)

/** 章节只记录固定版布局降级，图片解码诊断由实际绘制页持有。 */
internal fun EpubChapter.captureLayoutWarnings(styled: StyledChapter, width: Int): List<String> {
    val layout = layoutExtension.layout
    if (layout == EpubLayoutType.Reflow) return emptyList()
    if (layout == EpubLayoutType.VerticalComic) return listOf(
        "E_DUOKAN_VERTICAL_COMIC_UNSUPPORTED: vertical-comic 暂不支持连续纵向画布，已回退到普通可读路径",
    )
    val analysis = analyzeFullPageImageTree(styled.root, rendered = true, viewportWidth = width.toFloat())
    val source = analysis.imageSource
    val single = analysis.imageCount == 1 && !source.isNullOrEmpty()
    if (single && resourcePaths != null && resourcePaths.resolve(path, source) == null) {
        return listOf("E_DUOKAN_IMAGE_MISSING: ${layout.token} 单图资源不可用：$source")
    }
    if (single && !analysis.hasText) return emptyList()
    return listOf("E_DUOKAN_FIXED_LAYOUT_UNSUPPORTED: ${layout.token} 章节不是单图无正文页" +
        "（图片 ${analysis.imageCount}，正文 ${analysis.hasText}），已回退")
}

private fun bookLayout(
    input: File,
    book: EpubBook,
    viewport: CaptureViewport,
    fonts: CaptureFonts,
    chapters: List<CaptureJson>,
): CaptureJson {
    return mapOf(
        "schemaVersion" to 1,
        "sourceCoordinates" to "chapter-anchor-utf16",
        "engine" to mapOf(
            "runner" to "compose-desktop-skia",
            "checkoutHead" to System.getenv("COMPOSE_EPUB_CAPTURE_HEAD"),
            "productionSourceSha256" to System.getenv("COMPOSE_EPUB_CAPTURE_SOURCE_SHA256"),
            "captureSourceSha256" to System.getenv("COMPOSE_EPUB_CAPTURE_TOOL_SHA256"),
            "javaRuntime" to System.getProperty("java.runtime.version"),
            "os" to System.getProperty("os.name"),
            "osVersion" to System.getProperty("os.version"),
            "arch" to System.getProperty("os.arch"),
            "fontRequests" to fonts.requests.values.toList(),
            "embeddedFontIdentities" to fonts.identities.toList(),
        ),
        "input" to mapOf("name" to input.name, "sha256" to input.sha256()),
        "config" to captureConfig(viewport, fonts.records),
        "book" to book.captureBookReport(input, chapters.map { it.getValue("index") as Int }),
        // 保留阅读器额外提供的书名和章节引用，不与冻结导入报告混用。
        "bookMetadata" to mapOf(
            "title" to book.title,
            "chapterRefs" to book.chapters.map { chapter -> mapOf("path" to chapter.path, "title" to chapter.title) },
        ),
        "chapters" to chapters,
    )
}

internal fun EpubBook.captureBookReport(input: File, spineIndexes: List<Int>): CaptureJson = mapOf(
    "opfPath" to opfPath,
    "language" to language,
    "spineCount" to chapters.size,
    "tocSource" to tocSource.name.lowercase(Locale.ROOT),
    "toc" to toc.map { tocEntry(it, spineIndexes) },
    "warnings" to captureImportWarnings(input),
)

/** 依冻结导入顺序读取归档、目录、布局扩展与清单诊断。只访问 ZIP 目录，不解码资源。 */
private fun EpubBook.captureImportWarnings(input: File): List<String> = buildList {
    ZipFile(input).use { zip ->
        val first = zip.entries().nextElement().name
        if (first != "mimetype") add("mimetype 不是第一个条目（实际：$first），不符合 OCF")
        if (zip.getEntry("mimetype")?.method == ZipEntry.DEFLATED) add("mimetype 被压缩（deflate），不符合 OCF")
    }
    if (tocSource == EpubTocSource.Spine) add("未找到可用目录，使用 spine 兜底")
    addAll(layoutExtension.warnings)
    if (missingResourceCount > 0) add("E_RESOURCE_MISSING: $missingResourceCount 个图片/字体资源缺失")
    if (resourceRepairCount > 0) add("E_RESOURCE_REPAIRED: 已自动修复 $resourceRepairCount 处引用")
}

private fun tocEntry(entry: EpubTocEntry, spineIndexes: List<Int>): CaptureJson = mapOf(
    "title" to entry.title,
    "spine" to entry.target?.chapterIndex?.let(spineIndexes::getOrNull),
    // 只对有跳转目标的目录项检查实际完成采集的章节，分组标题不推断缺章。
    "missing" to entry.target?.let { it.chapterIndex !in spineIndexes.indices },
    "fragment" to entry.target?.fragment,
    "children" to entry.children.map { tocEntry(it, spineIndexes) },
)

private fun captureConfig(viewport: CaptureViewport, fonts: List<CaptureJson>): CaptureJson = mapOf(
    "pageWidth" to viewport.pageSize.width,
    "pageHeight" to viewport.pageSize.height,
    "contentWidth" to viewport.width,
    "contentHeight" to viewport.height,
    "insets" to List(4) { INSET },
    "dpr" to DPR,
    "textScale" to 1,
    "locale" to "zh-CN",
    "orientation" to if (viewport.width > viewport.height) "landscape" else "portrait",
    "trimTextEdges" to TRIM_TEXT_EDGES,
    "baseFontSize" to BASE_FONT_SIZE,
    "baseFontFamilies" to viewport.readerStyle?.defaultFontFamilies.orEmpty(),
    "baseLineHeight" to viewport.baseLineHeight,
    "overrides" to viewport.readerStyle?.let { reader -> mapOf(
        "fontSize" to reader.fontSize, "lineHeight" to reader.lineHeightMultiplier,
        "justifyUnspecifiedProse" to reader.justifyUnspecifiedProse,
    ) }.orEmpty(),
    "fonts" to fonts,
    "defaultFallback" to FrozenFontRequest.defaultChain,
    "sansFallback" to FrozenFontRequest.sansChain,
    "paperArgb" to capturePalette.background.toArgb().toUInt().toLong(),
) + if (viewport.author) mapOf("styleMode" to "author-css") else emptyMap()

internal class CaptureFonts(directory: File) {
    val requests = linkedMapOf<List<String>, CaptureJson>()
    val identities = mutableListOf<CaptureJson>()
    private var activeLease: BookFonts.ChapterLease? = null
    private val faces = listOf("builtin_song" to "SourceHanSerifSC", "builtin_hei" to "SourceHanSansSC")
        .flatMap { (family, stem) ->
            listOf(FontWeight.Normal to "Regular", FontWeight.Bold to "Bold").map { (weight, face) ->
                Face(family, weight, File(directory, "$stem-$face.otf"))
            }
        }

    // 仅替换验收输入，章节字体解析、组链与释放均走正式 macOS 后端。
    private val supply = ApplicationFontSupply(faces.map { face ->
        ApplicationFontAsset(face.file.name, face.family, face.weight.weight, FontStyle.Normal,
            face.file.length(), face.file.sha256())
    }) { path -> faces.firstOrNull { it.file.name == path }?.file?.readBytes() }
    private val platform = desktopReaderFontPlatform(supply)
    val resolver = platform.createResolver()
    private val production = platform.bookFonts(lazyOf(resolver))

    val records = faces.map { face ->
        mapOf("family" to face.family, "weight" to face.weight.weight, "file" to face.file.name, "sha256" to face.file.sha256())
    }

    fun <T> withChapter(chapter: StyledChapter, readFont: (String) -> EpubFont?, block: ((List<String>) -> FontFamily?) -> T): T {
        val lease = production.chapterLease(chapter, readFont)
        activeLease = lease
        return try {
            fun trackedResolve(names: List<String>, resolve: () -> FontFamily?): FontFamily? {
                val resolved = resolve()
                val request = lease.resolutions.first { it.declared.map(String::lowercase) == names.map(String::lowercase) }
                requests[names.toList()] = mapOf(
                    "declared" to names, "requested" to request.requested, "loadedFamilies" to request.loaded,
                    "unresolved" to request.unresolved, "unattempted" to request.unattempted,
                    "chainLimitation" to request.chainLimitation,
                    "variants" to request.variants.map { variant -> mapOf(
                        "weight" to variant.weight, "style" to if (variant.style == FontStyle.Italic) "italic" else "normal",
                        "requested" to variant.requested, "loadedFamilies" to variant.loaded, "unresolved" to variant.unresolved,
                        "systemFamilies" to variant.systems.map { mapOf("requested" to it.requested, "resolved" to it.resolved) },
                    ) },
                    "mode" to "production-desktop-application-supply", "supply" to "m0-four-sourcehan-files",
                    "glyphVerdict" to "unsupported",
                )
                return resolved ?: names.composeFamily()
            }
            val original = lease.resolve as? FontRunResolver
            if (original == null) {
                block { names -> trackedResolve(names) { lease.resolve(names) } }
            } else {
                block(object : FontRunResolver by original {
                    override fun invoke(names: List<String>): FontFamily? =
                        trackedResolve(names) { original(names) }

                    override fun resolve(names: List<String>, stretch: Float): FontFamily? =
                        trackedResolve(names) { original.resolve(names, stretch) }
                })
            }
        } finally {
            activeLease = null
            lease.close()
        }
    }

    fun embeddedNames(opf: String?, chapter: StyledChapter, index: Int): Map<String, CaptureFontNames> {
        val names = CaptureFontNames.collect(opf, chapter, checkNotNull(activeLease))
        for ((family, mapping) in names) for (face in mapping.faces) {
            identities += mapOf(
                "chapter" to index, "family" to family, "weight" to face.key.weight.weight,
                "style" to face.key.style.toString().lowercase(), "path" to face.key.path,
                "sha256" to face.digest, "decoded" to face.decoded, "familyAlias" to mapping.family,
                "faceAlias" to face.alias, "dataAlias" to face.data,
            )
        }
        return names
    }

    fun close() = production.close()

    fun resolutionFor(family: FontFamily): BookFontResolution? = checkNotNull(activeLease).resolutionFor(family)

    private data class Face(val family: String, val weight: FontWeight, val file: File)
}

internal fun paintPng(page: ReaderPage, output: File, size: Size) {
    val paint = prepareReaderPagePaint(page, capturePalette)
    Surface.makeRasterN32Premul(size.width.toInt() * DPR, size.height.toInt() * DPR).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), size) {
            scale(DPR.toFloat(), pivot = Offset.Zero) {
                drawPaperPage(page, 0f, Offset(INSET.toFloat(), INSET.toFloat()), paint)
            }
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { output.writeBytes(it.bytes) }
        }
    }
}

private fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        var count = input.read(buffer)
        while (count != -1) {
            digest.update(buffer, 0, count)
            count = input.read(buffer)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

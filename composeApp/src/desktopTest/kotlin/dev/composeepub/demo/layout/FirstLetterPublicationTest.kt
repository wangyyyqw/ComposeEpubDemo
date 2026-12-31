package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.hitTest
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.math.abs

/** ::first-letter 作为原文首字 run 参与公开排版入口，不创建伪元素节点。 */
class FirstLetterPublicationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 左浮动首字按行高和右外边距绕排且后续恢复全宽() {
        val text = "首" + "甲乙丙丁戊己庚辛壬癸".repeat(8)
        val css = "p:first-letter{float:left;font-size:40px;line-height:.9;margin-right:.2em;color:red}"
        val pages = paginate(chapter(text, css), 180, 140)
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val lines = pages.first().lines
        val cap = lines.first()
        assertEquals("首", cap.textLayout.layoutInput.text.text)
        assertEquals(36f, cap.rect.height, .01f)
        for (line in lines.slice(1..2)) assertEquals(cap.rect.right + 8f, line.rect.left, .01f)
        assertEquals(0f, lines[3].rect.left, .01f)
        assertTrue(pages.all { it.firstCfi != null && it.endCfi != null })
    }

    @Test
    fun `首字作者颜色字号行高进入首行run且原文不变`() {
        val text = "首字样式应附着原文首字符并继续排版。"
        val page = paginate(chapter(text, "p::first-letter{color:#ff0000;font-size:32px;line-height:40px}"), 320, 240).single()
        assertEquals(text, page.sourceText)
        val first = page.lines.first().textLayout.layoutInput
        assertTrue(first.text.text.startsWith("首"))
        val style = first.text.spanStyles.lastOrNull { it.start <= 0 && it.end >= 1 }
        assertEquals(Color.Red, style?.item?.color)
        assertTrue(style?.item?.fontSize?.let(::isThirtyTwoPx) == true)
        assertTrue(page.lines.first().rect.height >= 20f)
        val paint = first.text.getStringAnnotations(ReaderPaintAnnotation, 0, 1)
            .lastOrNull()?.item?.let(ReaderPaintStyle::decode)
        assertEquals(Color.Red.toArgb().toUInt(), paint?.color)
        assertTrue(page.lines.none { it.textLayout.layoutInput.text.text == "::first-letter" })
    }

    @Test
    fun `单双冒号级联仅首字生效且组合字符保持原文连续`() {
        val text = " \u0065\u0301clair 首字"
        val css = "p:first-letter{color:#0000ff;font-size:28px} p::first-letter{color:#ff0000}"
        val page = paginate(chapter(text, css), 320, 240).single()
        assertEquals(text.replace(" ", ""), page.sourceText.replace(" ", ""))
        val input = page.lines.first().textLayout.layoutInput
        val first = input.text.spanStyles.lastOrNull { it.item.color == Color.Red }
        assertEquals(Color.Red, first?.item?.color)
        assertTrue((first?.end ?: 0) > (first?.start ?: 0))
        assertEquals(1, page.lines.sumOf { line -> line.textLayout.layoutInput.text.text.count { it == 'e' } })
    }

    @Test
    fun `组合字作者标记run仍由首字规则覆盖`() {
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText("e"),
            EpubElement("span", mapOf("style" to "color:blue;font-weight:bold"), listOf(EpubText("\u0301"))),
            EpubText("字后续正文"),
        ))
        val chapter = EpubChapter(0, "OPS/first-letter-split-mark.xhtml", EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet("OPS/first-letter-split-mark.xhtml",
            "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:20px}p::first-letter{color:#ff0000;font-size:32px}")))
        val page = paginate(chapter, 320, 240).single()
        assertEquals("e\u0301字后续正文", page.sourceText)
        val first = page.lines.first().textLayout.layoutInput.text
        assertTrue(first.spanStyles.any { it.start == 0 && it.end >= 2 && it.item.color == Color.Red })
    }

    @Test
    fun `组合字base作者run保留而mark由首字规则覆盖`() {
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubElement("span", mapOf("style" to "color:blue"), listOf(EpubText("e"))),
            EpubElement("span", mapOf("style" to "color:green"), listOf(EpubText("\u0301"))),
            EpubText("字后续正文"),
        ))
        val path = "OPS/first-letter-split-base.xhtml"
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:20px}p::first-letter{color:#ff0000;font-size:32px}")))
        val page = paginate(chapter, 320, 240).single()
        val first = page.lines.first().textLayout.layoutInput.text
        assertEquals("e\u0301字后续正文", page.sourceText)
        assertTrue(first.spanStyles.any { it.start == 0 && it.end == 1 && it.item.color == Color.Blue })
        assertTrue(first.spanStyles.any { it.start == 1 && it.end >= 2 && it.item.color == Color.Red })
    }

    @Test
    fun `reader17下rem首字按根字号34且无显式行高随阅读行高`() {
        val text = "首字与后续正文都应完整保留，山川草木甲乙丙丁。"
        val pages = paginate(
            chapter(text, "p::first-letter{font-size:2rem;color:#ff0000}"),
            320, 240, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f),
        )
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val line = pages.flatMap { it.lines }.first { it.textLayout.layoutInput.text.text.startsWith("首") }
        val style = line.textLayout.layoutInput.text.spanStyles.lastOrNull { it.start <= 0 && it.end >= 1 }
        assertTrue(style?.item?.fontSize?.let { abs(if (it.isSp) it.value - 34f else it.value * 17f - 34f) < .01f } == true)
        assertTrue(abs(line.rect.height - 54.4f) < .25f)
    }

    @Test
    fun `initial-letter与首字规则只消费一次并保持CFI端点`() {
        val text = "首字下沉与显式首字规则同时存在时仍只保留一个首字。".repeat(8)
        val chapter = chapter(text, "p{initial-letter:2} p::first-letter{font-size:17px;color:#ff0000}")
        val pages = paginate(chapter, 320, 80, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "首" }
        assertTrue(abs(cap.rect.height - 54.4f) < .25f)
        val capStyle = cap.textLayout.layoutInput.text.spanStyles.lastOrNull { it.start <= 0 && it.end >= 1 }
        assertTrue(capStyle?.item?.fontSize?.value?.let { abs(it - 18.0625f) < .01f } == true)
        assertTrue(pages.all { it.firstCfi != null && it.endCfi != null })
    }

    @Test
    fun `组合字簇首字下沉消费完整e加组合标记并保持原文CFI`() {
        val text = "e\u0301字与后续正文完整保留，山川草木甲乙丙丁。"
        val chapter = chapter(text, "p{initial-letter:2} p::first-letter{font-size:32px;line-height:40px;color:#ff0000}")
        val pages = paginate(chapter, 320, 240, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "e\u0301" }
        assertTrue(cap.textLayout.layoutInput.text.spanStyles.any { it.start == 0 && it.end >= 2 })
        assertTrue(pages.all { it.firstCfi != null && it.endCfi != null })
    }

    @Test
    fun `reader字号覆盖不冒充首字显式字号`() {
        val text = "首字下沉与reader字号覆盖应保留默认比例，山川草木甲乙丙丁。"
        val reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f)
        val defaultCap = dropCapFontSize(chapter(text, "p{initial-letter:2;font-size:20px}"), reader)
        val decoratedCap = dropCapFontSize(
            chapter(text, "p{initial-letter:2;font-size:20px}p::first-letter{color:#ff0000}"), reader,
        )
        assertEquals(defaultCap, decoratedCap, .01f)
        assertTrue(defaultCap > 40f)
    }

    @Test
    fun `下沉首字采用段落样式而非作者行内显式字号与粗体`() {
        val text = "首字下沉后正文继续完整显示，山川草木甲乙丙丁。"
        val path = "OPS/first-letter-authored-cap.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubElement("span", mapOf("style" to "font-size:14px;font-weight:bold"), listOf(EpubText("首"))),
            EpubText(text.drop(1)),
        ))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0;font-weight:400}body{font-size:16px;line-height:20px}p{initial-letter:2}")))
        val pages = paginate(chapter, 320, 240)
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "首" }
        val style = cap.textLayout.layoutInput.text.spanStyles.single().item
        assertEquals(34f, style.fontSize.value, .01f)
        assertEquals(400, style.fontWeight?.weight)
    }

    @Test
    fun `生成前缀不会把首字作者样式错误投影到生成内容或正文`() {
        val text = "首字与后续正文都应完整保留，山川草木甲乙丙丁。"
        val pages = paginate(chapter(text, "p::before{content:'前'}p::first-letter{font-size:32px;color:#ff0000}"), 320, 240,
            CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val input = pages.first().lines.first().textLayout.layoutInput
        assertTrue(input.text.text.startsWith("前首"))
        assertTrue(input.text.spanStyles.none { it.item.color == Color.Red })
    }

    @Test
    fun `嵌套粗体首字保留行内作者样式且不错误投影首字规则`() {
        val path = "OPS/first-letter-nested.xhtml"
        val text = "  首字后续内容"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText("  "),
            EpubElement("span", mapOf("style" to "font-weight:bold"), listOf(EpubText("首"))),
            EpubText("字后续内容"),
        ))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path, "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px} p::first-letter{color:#ff0000;font-size:24px}")))
        val page = paginate(chapter, 320, 240).single()
        assertEquals(text.replace(" ", ""), page.sourceText.replace(" ", ""))
        val first = page.lines.first().textLayout.layoutInput
        assertTrue(first.text.text.contains("首"))
        assertTrue(first.text.spanStyles.none { it.item.color == Color.Red })
        assertTrue(first.text.spanStyles.any { it.item.fontWeight?.weight == 700 })
        assertTrue(page.sourceText.replace(" ", "").contains("首字后续内容"))
    }

    @Test
    fun `保留空白片段后的块级正文不跨边界投影首字规则`() {
        val path = "OPS/first-letter-whitespace.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubElement("span", mapOf("style" to "white-space:pre"), listOf(EpubText(" "))),
            EpubElement("span", mapOf("style" to "display:block"), listOf(EpubText("块级空白前缀"))),
            EpubText("首字后续内容"),
        ))
        for (initial in listOf("", "p{initial-letter:2}")) {
            val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
                EpubElement("body", emptyMap(), listOf(paragraph)),
            )), listOf(EpubStyleSheet(path,
                "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:20px}$initial" +
                    "p::first-letter{color:#ff0000;font-size:24px}")))
            val page = paginate(chapter, 320, 240).single()
            val source = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
            assertEquals("块级空白前缀首字后续内容", source)
            assertEquals(source, page.sourceText)
            val cfi = ChapterCfiIndex(chapter)
            assertEquals("首字后续内容".length, assertNotNull(cfi.resolve(assertNotNull(page.endCfi))).offset)
            assertTrue(page.lines.none { line -> line.textLayout.layoutInput.text.spanStyles.any { it.item.color == Color.Red } })
            assertTrue(page.lines.all { it.rect.height < 30f })
        }
    }

    @Test
    fun `生成前缀独立片段后的块级正文不重试首字或下沉`() {
        val path = "OPS/first-letter-prefix-block.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText("原首段"),
            EpubElement("span", mapOf("style" to "display:block"), listOf(EpubText("块级子项"))),
            EpubText("续接原文内容"),
        ))
        for (initial in listOf("", "p{initial-letter:2}")) {
            val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
                EpubElement("body", emptyMap(), listOf(paragraph)),
            )), listOf(EpubStyleSheet(path,
                "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:20px}$initial" +
                    "p::before{content:'前'}p::first-letter{color:#ff0000;font-size:32px}")))
            val page = paginate(chapter, 320, 240).single()
            assertEquals("原首段块级子项续接原文内容", page.sourceText)
            assertTrue(page.lines.none { line -> line.textLayout.layoutInput.text.spanStyles.any { it.item.color == Color.Red } })
            assertTrue(page.lines.all { it.rect.height < 30f })
        }
    }

    @Test
    fun `组合字拆run首字下沉采用合成样式并保留两段来源和CFI`() {
        val path = "OPS/first-letter-split-drop.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubElement("span", mapOf("style" to "color:blue"), listOf(EpubText("e"))),
            EpubElement("span", mapOf("style" to "color:green"), listOf(EpubText("\u0301"))),
            EpubText("字后续正文完整保留。"),
        ))
        val controls = listOf(
            Triple("", Color.Black, 46.24f),
            Triple("p::first-letter{color:red}", Color.Red, 46.24f),
            Triple("p::first-letter{color:red;font-size:32px}", Color.Red, 34f),
        )
        for ((pseudo, color, fontSize) in controls) {
            val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
                EpubElement("body", emptyMap(), listOf(paragraph)),
            )), listOf(EpubStyleSheet(path,
                "html,body,p{margin:0;padding:0;font-weight:300;color:black}" +
                    "body{font-size:16px;line-height:1.6}p{initial-letter:2}$pseudo")))
            val pages = paginate(chapter, 320, 240, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
            val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "e\u0301" }
            val cfi = ChapterCfiIndex(chapter)
            assertEquals("e\u0301字后续正文完整保留。", pages.joinToString("") { it.sourceText })
            assertEquals(2, cap.sourceRuns.size)
            val first = assertNotNull(cfi.resolve(assertNotNull(cap.firstCfi)))
            val end = assertNotNull(cfi.resolve(assertNotNull(cap.endCfi)))
            assertEquals(cap.sourceRuns.first().domPath, first.sourcePath)
            assertEquals(0, first.offset)
            assertEquals(cap.sourceRuns.last().domPath, end.sourcePath)
            assertEquals(1, end.offset)
            assertEquals(cap.firstCfi, cfi.pointAt(first.sourcePath, first.offset))
            assertEquals(cap.endCfi, cfi.pointAt(end.sourcePath, end.offset))
            val capStyle = cap.textLayout.layoutInput.text.spanStyles.single()
            assertEquals(0, capStyle.start)
            assertEquals(2, capStyle.end)
            assertEquals(color, capStyle.item.color)
            assertEquals(fontSize, capStyle.item.fontSize.value, .01f)
            assertEquals(300, capStyle.item.fontWeight?.weight)
            assertEquals(54.4f, cap.rect.height, .25f)
        }
    }

    @Test
    fun `组合字非下沉仅颜色伪元素保留作者base及默认字号`() {
        val path = "OPS/first-letter-split-color.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubElement("span", mapOf("style" to "color:blue"), listOf(EpubText("e"))),
            EpubElement("span", mapOf("style" to "color:green"), listOf(EpubText("\u0301"))),
            EpubText("字后续正文完整保留。"),
        ))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:1.6}p::first-letter{color:red}")))
        val page = paginate(chapter, 320, 240, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f)).single()
        val input = page.lines.first().textLayout.layoutInput
        val text = input.text
        assertEquals("e\u0301字后续正文完整保留。", page.sourceText)
        for ((offset, color) in listOf(0 to Color.Blue, 1 to Color.Red)) {
            val style = assertNotNull(text.spanStyles.lastOrNull { it.start <= offset && offset < it.end })
            assertEquals(color, style.item.color)
            val size = style.item.fontSize
            val usedSize = if (size.isEm) size.value * input.style.fontSize.value
                else if (size.isSp) size.value else input.style.fontSize.value
            assertEquals(17f, usedSize, .01f)
        }
    }

    @Test
    fun `首字之后图片与inline-block在跨页下沉中保留原文对象和CFI`() {
        val path = "OPS/first-letter-objects.xhtml"
        val first = "首字对象测试内容继续延伸，山川草木甲乙丙丁。"
        val tail = "跨页续读仍保留正文和来源。".repeat(10)
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText(first.take(2)),
            EpubElement("img", mapOf("src" to "after.png", "width" to "12", "height" to "12"), emptyList()),
            EpubElement("span", mapOf("style" to "display:inline-block;width:12px;height:12px"), emptyList()),
            EpubText(first.drop(2) + tail),
        ))
        val text = first.take(2) + '\uFFFC' + first.drop(2) + tail
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px} " +
                "p{initial-letter:2} p::first-letter{color:#ff0000;font-size:24px}")))
        val pages = paginateChapter(chapter, styleChapter(chapter), 72, 40, measurer,
            trimTextEdges = false, imageFor = { ImageBitmap(12, 12) })
        val cfi = ChapterCfiIndex(chapter)

        assertTrue(pages.size > 1)
        assertEquals(text, pages.joinToString("") { it.sourceText })
        assertEquals(1, pages.sumOf { it.images.size })
        assertEquals(1, pages.sumOf { it.inlineBoxes.size })
        val imagePage = pages.single { it.images.isNotEmpty() }
        val image = imagePage.images.single()
        assertNotNull(cfi.resolve(assertNotNull(image.cfi)))
        assertEquals(image.cfi, imagePage.hitTest(image.rect.center, cfi)?.cfi)
        assertTrue(pages.flatMap { it.lines }.all { line ->
            line.firstCfi?.let { cfi.resolve(it) } != null && line.endCfi?.let { cfi.resolve(it) } != null
        })
        val cap = pages.flatMap { it.lines }.first { line ->
            line.textLayout.layoutInput.text.spanStyles.any { it.item.color == Color.Red }
        }
        assertTrue(cap.textLayout.layoutInput.text.text.startsWith("首"))
    }

    @Test
    fun `首字前置图片不把后续正文误认作first-letter或initial-letter`() {
        val path = "OPS/first-letter-leading-image.xhtml"
        val text = "正文紧接段首图片并跨页保留位置。".repeat(8)
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubElement("img", mapOf("src" to "before.png", "width" to "12", "height" to "12"), emptyList()),
            EpubText(text),
        ))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px} " +
                "p{initial-letter:2} p::first-letter{color:#ff0000;font-size:24px}")))
        val pages = paginateChapter(chapter, styleChapter(chapter), 96, 48, measurer,
            trimTextEdges = false, imageFor = { ImageBitmap(12, 12) })
        assertTrue(pages.size > 1)
        assertEquals('\uFFFC' + text, pages.joinToString("") { it.sourceText })
        assertEquals(1, pages.sumOf { it.images.size })
        assertTrue(pages.flatMap { it.lines }.none { line ->
            line.textLayout.layoutInput.text.spanStyles.any { it.item.color == Color.Red }
        })
        val cfi = ChapterCfiIndex(chapter)
        for (page in pages) {
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
        }
    }

    @Test
    fun `首字符的作者样式之后新block首字不再重复匹配伪元素`() {
        val path = "OPS/first-letter-authored-flush.xhtml"
        val first = EpubElement("span", mapOf("style" to "font-weight:bold"), listOf(EpubText("首")))
        val second = EpubElement("span", mapOf("style" to "display:block"), listOf(EpubText("次块正文")))
        val paragraph = EpubElement("p", emptyMap(), listOf(first, second))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px} " +
                "p::first-letter{color:#ff0000;font-size:24px}")))
        val page = paginate(chapter, 320, 240).single()
        assertEquals("首次块正文", page.sourceText)
        val capLine = page.lines.single { it.textLayout.layoutInput.text.text.contains("首") }
        assertTrue(capLine.textLayout.layoutInput.text.spanStyles.any { it.item.fontWeight?.weight == 700 })
        assertTrue(capLine.textLayout.layoutInput.text.spanStyles.none { it.item.color == Color.Red })
        assertTrue(page.lines.none { line ->
            line.textLayout.layoutInput.text.text.contains("次块正文") &&
                line.textLayout.layoutInput.text.spanStyles.any { it.item.color == Color.Red }
        })
    }

    @Test
    fun `初字下沉对象在首字符后跨页后保留对象几何和CFI`() {
        val path = "OPS/initial-letter-object.xhtml"
        val text = "沉字后有图和行内盒，后续内容继续跨页保留。".repeat(8)
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText(text.take(1)),
            EpubElement("img", mapOf("src" to "after.png", "width" to "10", "height" to "10"), emptyList()),
            EpubElement("span", mapOf("style" to "display:inline-block;width:10px;height:10px"), emptyList()),
            EpubText(text.drop(1)),
        ))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px} p{initial-letter:2}")))
        val pages = paginateChapter(chapter, styleChapter(chapter), 88, 48, measurer,
            trimTextEdges = false, imageFor = { ImageBitmap(10, 10) })
        val cfi = ChapterCfiIndex(chapter)
        assertTrue(pages.size > 1)
        assertEquals(text.take(1) + '\uFFFC' + text.drop(1), pages.joinToString("") { it.sourceText })
        assertEquals(1, pages.sumOf { it.images.size })
        assertEquals(1, pages.sumOf { it.inlineBoxes.size })
        val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == text.take(1) }
        assertTrue(cap.rect.height > 30f)
        val objectPage = pages.first()
        val firstBody = objectPage.lines[1]
        val placeholders = firstBody.textLayout.layoutInput.placeholders
        assertEquals(2, placeholders.size)
        assertTrue(placeholders.all { it.start >= firstBody.layoutStart && it.end <= firstBody.layoutEnd })
        assertEquals(cap.rect.right + 4f, firstBody.layoutOrigin.x, .01f)
        val image = objectPage.images.single()
        val box = objectPage.inlineBoxes.single()
        val imageSlot = assertNotNull(firstBody.textLayout.placeholderRects[0])
        val boxSlot = assertNotNull(firstBody.textLayout.placeholderRects[1])
        // 无外边距对象只消费一次正文行原点；再次平移局部矩形会偏离真实占位。
        assertEquals(firstBody.layoutOrigin.x + imageSlot.left, image.rect.left, .01f)
        assertEquals(firstBody.layoutOrigin.x + boxSlot.left, box.rect.left, .01f)
        for ((anchor, bounds) in listOf(image.cfi to image.rect, box.cfi to box.rect)) {
            assertNotNull(cfi.resolve(assertNotNull(anchor)))
            assertEquals(anchor, assertNotNull(objectPage.hitTest(bounds.center, cfi)).cfi)
        }
        for (page in pages) {
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
        }
    }

    @Test
    fun 多看段首浮动字按指定行数下沉且不重复计入原文() {
        for ((word, count) in listOf("two" to 2, "three" to 3)) {
            val text = "正文连续排版并保留原文。".repeat(10)
            val cap = EpubElement("span", emptyMap(), listOf(EpubText("首")))
            val paragraph = EpubElement("p", emptyMap(), listOf(cap, EpubText(text)))
            val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(paragraph))))
            val css = "span{float:left;font-size:${count}em;duokan-drop-caps-style:duokan-${word}-line-caps;margin-bottom:-.25em}"
            val pages = paginate(chapter("", css).copy(root = root), 320, 120)
            val letter = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "首" }
            assertEquals(20f * count, letter.rect.height, .25f)
            assertEquals("首$text", pages.joinToString("") { it.sourceText })
            assertTrue(pages.all { it.firstCfi != null && it.endCfi != null })
        }
    }

    private fun paginate(
        chapter: EpubChapter,
        width: Int,
        height: Int,
        reader: CssReaderStyle? = null,
    ): List<ReaderPage> = paginateChapter(
        chapter,
        if (reader == null) styleChapter(chapter) else styleChapter(chapter, reader, baseFontSize = 16f),
        width,
        height,
        measurer,
        trimTextEdges = false,
    )

    private fun dropCapFontSize(chapter: EpubChapter, reader: CssReaderStyle): Float =
        paginate(chapter, 320, 240, reader).flatMap { it.lines }
            .single { it.textLayout.layoutInput.text.text == "首" }
            .textLayout.layoutInput.text.spanStyles.single().item.fontSize.value

    private fun chapter(text: String, css: String): EpubChapter {
        val path = "OPS/first-letter.xhtml"
        val body = EpubElement("body", emptyMap(), listOf(EpubElement("p", emptyMap(), listOf(EpubText(text)))))
        val base = "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px}"
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, base + css)))
    }

    private fun isThirtyTwoPx(size: androidx.compose.ui.unit.TextUnit, relativeBase: Float = 16f): Boolean =
        (size.isSp && kotlin.math.abs(size.value - 32f) < .01f) ||
            (size.isEm && kotlin.math.abs(size.value * relativeBase - 32f) < .01f)
}

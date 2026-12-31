package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.resolveEpubPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertSame

class CssCalculationTest {
    @Test
    fun 比较函数按所在盒宽和字号重算并允许上下限倒置() {
        val style = styleChapter(chapter("""
            html { font-size:20px }
            p { --inset:clamp(12px, 1em, 24px); font-size:clamp(14px, 75%, 18px);
                width:min(420px, 100% - 2 * var(--inset)); line-height:max(1, 1.5, 1.2);
                text-indent:calc(min(60%, 180px) - 8px); letter-spacing:clamp(2px, 1px, 0px) }
        """.trimIndent())).paragraph().style
        assertEquals(15f, style.fontSize)
        assertEquals(22.5f, style.lineHeight)
        assertEquals(290f, style.resolveBoxWidth(320f))
        assertEquals(420f, style.resolveBoxWidth(600f))
        assertEquals(112f, style.textIndentLength.resolve(200f))
        assertEquals(172f, style.textIndentLength.resolve(600f))
        assertEquals(2f, style.letterSpacing)
    }

    @Test
    fun 比较函数拒绝无效参数且保留上一条声明() {
        for (bad in listOf("min()", "clamp(1px,2px)", "max(1px,)", "max(2px, 1)",
            "min(30px, 6px + 1)", "clamp(1px, 2px, 3px, 4px)", "max(1px) + min(2px)")) {
            val style = styleChapter(chapter("p{width:42px;width:$bad}")).paragraph().style
            assertEquals(CssLength(42f), style.width, bad)
        }
    }

    @Test
    fun 背景定位比较函数保留非线性和零剩余空间() {
        val style = styleChapter(chapter("""
            p { font-size:16px; background-position:right clamp(8px, 50%, 5em) top max(5px, 10%) }
        """.trimIndent())).paragraph().style
        val position = style.backgroundPosition
        assertEquals(-8f, position.x.resolve(0f))
        assertEquals(50f, position.x.resolve(100f))
        assertEquals(320f, position.x.resolve(400f))
        assertEquals(5f, position.y.resolve(0f))
        assertEquals(30f, position.y.resolve(300f))
    }

    @Test
    fun 长度计算支持符号指数嵌套和可约分的单位() {
        for ((raw, expected) in listOf(
            "calc(12px / 2 / 3)" to 2f,
            "calc(1px * 2px / 1px)" to 2f,
            "calc(1in + 6pt + 1pc)" to 120f,
            " \tCaLc(1IN + 6pT + 1Pc)\n" to 120f,
            "calc(+1px)" to 1f, "calc(1e2px)" to 100f,
            "calc(calc(2px + 3px))" to 5f, "calc((1px + 2px)*2)" to 6f,
            "calc(-3px + 10px)" to 7f, "calc(100% - 2px)" to 298f,
        )) assertEquals(expected, cssMeasure(raw)!!.length(16f, 16f).resolve(300f), raw)
        for (raw in listOf("calc(10px / 0)", "calc(1px +)", "calc(1vh)")) assertNull(cssMeasure(raw), raw)
    }

    @Test
    fun 无效量纲和缺少空格的加减不覆盖之前的宽度() {
        for (value in listOf(
            "2 + 3 * 4", "(2 + 3) * 4", "-(-2px + 3px) * 4", "2px * 3px", "10px + 5",
            "10px / 2px", "100% -2px", "100%- 2px", "0", "40px + 0",
        )) {
            val style = styleChapter(chapter("p {width:70px;width:calc($value)}")).paragraph().style
            assertEquals(CssLength(70f), style.width, value)
        }
    }

    @Test
    fun 计算出的无单位行高按子元素字号继承而长度保持定值() {
        fun heights(value: String): Pair<Float?, Float?> {
            val root = styleChapter(chapter("body{font-size:20px;line-height:calc($value)}p{font-size:30px}"))
            val body = root.children.single() as StyledElement
            return body.style.lineHeight to root.paragraph().style.lineHeight
        }
        for (value in listOf("1 + .5", "3 / 2", "1.5px / 1px", "1em / 10px - .5")) {
            assertEquals(30f to 45f, heights(value), value)
        }
        assertEquals(20f to 20f, heights("2em / 2"))
        assertEquals(25f to 25f, heights("100% + 5px"))
        assertEquals(0f to 0f, heights("-1"))
        assertEquals(1.5f to 1.5f, heights("1.5 * 1px"))
    }

    @Test
    fun `字体根字号ex与百分比在正确基准混合求值且原长度等值不变`() {
        val length = cssMeasure("calc(1em + 1rem + 2ex + 10%)")!!.length(20f, 16f)
        assertEquals(86f, length.resolve(300f))
        assertEquals(66f, length.resolve(100f))
        assertNull(length.resolveOrNull(0f))
        assertEquals(20f, cssMeasure("2ex")!!.length(20f, 16f).value)
        assertEquals(CssLength(2f), CssLength(2f, CssLengthUnit.Px))
        assertEquals(CssLength(2f), CssLength(2f).copy())
        assertEquals(CssLength(50f, CssLengthUnit.Percent), cssMeasure("50%")!!.length(20f, 16f))
    }

    @Test
    fun `尺寸缩进行高字距和变量走正式样式入口并保留原文`() {
        val source = chapter("""
            html { font-size:20px; }
            p { --space:calc(1em + 2ex); font-size:calc(50% + 2px);
                width:calc(100% - 20px); height:calc(50% - 10px);
                padding:var(--space); text-indent:calc((100% - 40px) / 2);
                line-height:calc(150% + 2px); letter-spacing:calc(10% + 1px);
                word-spacing:calc(10% + 1px); }
        """.trimIndent())
        val original = source.root
        val styled = styleChapter(source).paragraph()
        assertEquals(12f, styled.style.fontSize)
        assertEquals(20f, styled.style.lineHeight)
        assertEquals(2.2f, styled.style.letterSpacing, .001f)
        assertEquals(0f, styled.style.wordSpacing)
        assertEquals(24f, styled.style.padding.left.value)
        assertEquals(130f, styled.style.textIndentLength.resolve(300f))
        assertEquals(280f, styled.style.resolveBoxWidth(300f))
        assertEquals(240f, styled.style.resolveBoxHeight(300f, 1f, 500f))
        assertEquals(1f, styled.style.resolveBoxHeight(300f, 1f))
        assertEquals(listOf(StyledText("前😀后", listOf(0, 0, 0))), styled.children)
        assertSame(original, source.root)
    }

    @Test
    fun `非法声明保留旧赢家但变量替换无效重置且实际基准除零回退auto`() {
        val styled = styleChapter(chapter("""
            p { width:70px; width:calc(10px / 0); padding:4px; padding:calc(-1px); }
        """.trimIndent())).paragraph().style
        assertEquals(CssLength(70f), styled.width)
        assertEquals(0f, styled.padding.left.value)
        val invalid = styleChapter(chapter("p { --bad:calc(10px / 0); width:70px; width:var(--bad); }")).paragraph().style
        assertNull(invalid.width)
        val dynamic = styleChapter(chapter("p { width:calc(10px * 1px / (100% - 50px)); }")).paragraph().style
        assertEquals(50f, dynamic.resolveBoxWidth(50f))
    }

    @Test
    fun `变量中的图片使用章目录而字面回退使用样式表目录`() {
        val root = styleChapter(chapter("""
            :root { --pic:url(pic.png); }
            p { background-image:var(--pic); border-image:var(--missing,url(frame.png) 10); }
        """.trimIndent())).paragraph().style
        assertEquals("pic.png", root.backgroundImageUrl)
        assertEquals("OPS/text/pic.png", resolveEpubPath("OPS/text/c.xhtml", root.backgroundImageUrl!!))
        assertEquals("/OPS/css/frame.png", root.borderImage!!.url)
    }

    @Test
    fun `计算解析可取消且恢复后字面结果一致`() {
        val raw = "calc(" + "1px + ".repeat(1000) + "1px)"
        val failure = IllegalStateException("取消计算解析")
        var work = 0
        assertSame(failure, assertFails { parseCssCalculation(raw) { if (++work == 100) throw failure } })
        assertEquals(100, work)
        assertEquals(1001f, parseCssCalculation(raw)!!.evaluate(16f, 16f, 300f))
    }

    @Test
    fun `背景变换按文档根字号求值且百分比推迟至绘制`() {
        val style = styleChapter(chapter("""
            html { font-size:30px; }
            p { font-size:20px; background-size:calc(1em + 2ex) calc(1rem + 4px);
                background-position:calc(1ex + 2px) calc(2ex);
                transform:translate(calc(1em + 1rem), calc(2ex)) translateX(calc(50% - 1px)) translateY(-2ex);
                transform-origin:calc(1em + 2ex) calc(1rem + 4px); }
        """.trimIndent())).paragraph().style
        val size = style.backgroundSize as CssBackgroundSize.Explicit
        assertEquals(40f, size.width!!.value)
        assertEquals(34f, size.height!!.value)
        assertEquals(12f, style.backgroundPosition.x.value)
        assertEquals(20f, style.backgroundPosition.y.value)
        assertEquals(50f, style.transforms[0].x!!.value)
        assertEquals(20f, style.transforms[0].y!!.value)
        assertEquals(99f, style.transforms[1].x!!.resolve(200f))
        assertEquals(-20f, style.transforms[2].y!!.value)
        assertEquals(40f, style.transformOriginX.value)
        assertEquals(34f, style.transformOriginY.value)
        val uppercase = styleChapter(chapter("p { background-size:CALC(50% + 1PX); transform:translateX(CaLc(50% - 1pX)); }")).paragraph().style
        assertEquals(101f, (uppercase.backgroundSize as CssBackgroundSize.Explicit).width!!.resolve(200f))
        assertEquals(99f, uppercase.transforms.single().x!!.resolve(200f))
    }

    @Test
    fun 变换背景与裁剪使用同一文档字号并按各轴求值() {
        val style = styleChapter(chapter("""
            html { font-size:30px }
            p { font-size:20px; background-size:calc(50% + 1rem) calc(1rem + 4px);
                background-position:calc(1rem - 1em) -1rem;
                transform:translate(calc(50% - 1rem),calc(25% + 1em));
                clip-path:inset(1rem 1em 5% 0) }
        """.trimIndent())).paragraph().style
        val size = style.backgroundSize as CssBackgroundSize.Explicit
        assertEquals(130f, size.width!!.resolve(200f))
        assertEquals(34f, size.height!!.resolve(80f))
        assertEquals(10f, style.backgroundPosition.x.value)
        assertEquals(-30f, style.backgroundPosition.y.value)
        assertEquals(70f, style.transforms.single().x!!.resolve(200f))
        assertEquals(40f, style.transforms.single().y!!.resolve(80f))
        val clip = requireNotNull(style.clipPath)
        assertEquals(30f, clip.insetTop.value)
        assertEquals(20f, clip.insetRight.value)
        assertEquals(4f, clip.insetBottom.resolve(80f))
    }

    @Test
    fun `字号继承和零基准属性不共享百分比解算规则`() {
        val parent = ComputedCss(CssStyle(fontSize = 20f, wordSpacing = 7f), null)
        fun computed(text: String): CssStyle {
            val cascade = CssCascade()
            cascade.add(parseCssDeclarations(text), CssOrigin.Author)
            return CssStyleComputer(cascade, parent, 24f, 16f).compute().style
        }
        val style = computed("font-size:calc(50% + 1rem + 2ex); line-height:calc(100% + 2px); word-spacing:calc(10% + 1px)")
        assertEquals(54f, style.fontSize)
        assertEquals(56f, style.lineHeight)
        assertEquals(7f, style.wordSpacing)
        assertEquals(0f, computed("word-spacing:initial").wordSpacing)
        assertEquals(7f, computed("word-spacing:inherit").wordSpacing)
        assertEquals(20f, computed("column-width:calc(1ex + 10px)").columnWidth!!.value)
        assertNull(computed("column-width:calc(10% + 10px)").columnWidth)
        assertNull(computed("flex-basis:calc(10% + 10px)").flexBasis)
        assertEquals(CssLength(26f), computed("flex-basis:calc(1rem + 1ex)").flexBasis)
    }

    @Test
    fun `负ex和负emrem在标识符扫描前按当前字体转换并可与calc混用`() {
        val style = styleChapter(chapter("""
            html { font-size:40px; }
            p { font-size:32px; background-position:-2ex calc(-1em + 1rem);
                transform:translateX(-2ex) translate(-1em, -1rem) translate(calc(-1ex - 2px), -2ex); }
        """.trimIndent())).paragraph().style
        assertEquals(CssLength(-32f), style.backgroundPosition.x)
        assertEquals(CssLength(8f), style.backgroundPosition.y)
        assertEquals(CssLength(-32f), style.transforms[0].x)
        assertEquals(CssLength(-32f), style.transforms[1].x)
        assertEquals(CssLength(-40f), style.transforms[1].y)
        assertEquals(CssLength(-18f), style.transforms[2].x)
        assertEquals(CssLength(-32f), style.transforms[2].y)
        val standalone = styleChapter(chapter("p { font-size:32px; background-position:-2EX -1Em; transform:translate(-1Em,-1rEm); }")).paragraph().style
        assertEquals(CssLength(-32f), standalone.backgroundPosition.x)
        assertEquals(CssLength(-32f), standalone.backgroundPosition.y)
        assertEquals(CssLength(-32f), standalone.transforms.single().x)
        assertEquals(CssLength(-DEFAULT_FONT_SIZE), standalone.transforms.single().y)
    }

    @Test
    fun `正式准备取消后重试得到相同计算样式且完成对象不持有回调`() {
        val source = chapter("p { --space:calc(1em + 2ex); padding:var(--space); width:calc(100% - 20px); }")
        val expected = prepareChapterStyles(source)
        val error = IllegalStateException("取消样式计算")
        var work = 0
        assertSame(error, assertFails {
            prepareChapterStylesWithCancellation(source, 18f, 1.6f, null, { null }) {
                if (++work == 100) throw error
            }
        })
        var completed = false
        val actual = prepareChapterStylesWithCancellation(source, 18f, 1.6f, null, { null }) { check(!completed) }
        completed = true
        assertEquals(expected, actual)
        assertEquals(280f, actual.root.paragraph().style.width!!.resolve(300f))
    }

    @Test
    fun 逻辑定位按书写模式与方向映射四边() {
        val expected = listOf(
            listOf(5f, 4f, 8f, 12f), listOf(5f, 12f, 8f, 4f),
            listOf(12f, 5f, 4f, 8f), listOf(4f, 5f, 12f, 8f),
            listOf(12f, 8f, 4f, 5f), listOf(4f, 8f, 12f, 5f),
        )
        val modes = listOf("horizontal-tb", "vertical-rl", "vertical-lr")
        val actual = modes.flatMap { mode ->
            listOf("ltr", "rtl").map { direction ->
                val css = "p{writing-mode:$mode;direction:$direction;inset-inline:12px 4px;inset-block:5px 8px}"
                val offsets = requireNotNull(styleChapter(chapter(css)).paragraph().style.positionOffsets)
                listOf(offsets.top, offsets.right, offsets.bottom, offsets.left).map { it?.value }
            }
        }
        assertEquals(expected, actual)
    }

    @Test
    fun 逻辑定位支持变量优先级及跨方向继承() {
        val css = """
            body { direction:rtl; right:15px; --start:-7px }
            p { direction:ltr; inset:4px; inset-inline-start:inherit; inset-block:var(--start) auto;
                right:9px!important; inset-inline-end:12px }
        """.trimIndent()
        val offsets = requireNotNull(styleChapter(chapter(css)).paragraph().style.positionOffsets)
        assertEquals(CssPositionOffsets(CssLength(-7f), CssLength(9f), null, CssLength(15f)), offsets)
    }

    private fun chapter(css: String) = EpubChapter(0, "OPS/text/c.xhtml",
        EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(
            EpubElement("p", emptyMap(), listOf(EpubText("前😀后"))),
        )))), listOf(EpubStyleSheet("OPS/css/s.css", css)))

    private fun StyledElement.paragraph() = (children.single() as StyledElement).children.single() as StyledElement
}

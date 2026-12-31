package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.resolveEpubImageReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BackgroundImageCssTest {
    @Test
    fun `background-image 解析 url 并保留大小写`() {
        val style = styled(".box { background-image: url('../Images/BackGround.PNG') }").find("div").style
        assertEquals("/Images/BackGround.PNG", style.backgroundImageUrl)
        assertNull(style.backgroundGradient)
    }

    @Test
    fun `body 背景图长属性进入计算样式`() {
        val style = styled("body { background-image: url(tile.png) }").find("body").style
        assertEquals("/OPS/tile.png", style.backgroundImageUrl)
    }

    @Test
    fun `background 简写解析颜色 url 重复与尺寸位置`() {
        val style = styled(
            ".box { background: #eeeeee url(bg.png) no-repeat right bottom / cover }",
        ).find("div").style
        assertEquals(0xFFEEEEEEu, style.backgroundColor)
        assertEquals("/OPS/bg.png", style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Cover, style.backgroundSize)
        assertEquals(100f, style.backgroundPosition.x.value)
        assertEquals(100f, style.backgroundPosition.y.value)
    }

    @Test
    fun `background 简写允许尺寸后跟重复关键字`() {
        val style = styled(
            ".box { background: #ffffff url(bg.png) center / cover no-repeat }",
        ).find("div").style
        assertEquals("/OPS/bg.png", style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Cover, style.backgroundSize)
        assertEquals(50f, style.backgroundPosition.x.value)
        assertEquals(50f, style.backgroundPosition.y.value)
    }

    @Test
    fun `background-repeat 与 background-size 长属性`() {
        val style = styled(
            ".box { background-image: url(a.png); background-repeat: repeat-x; " +
                "background-size: 50% 20px; background-position: 10px 25% }",
        ).find("div").style
        assertEquals(CssBackgroundRepeat.RepeatX, style.backgroundRepeat)
        val size = style.backgroundSize as CssBackgroundSize.Explicit
        assertEquals(50f, size.width?.value)
        assertEquals(CssLengthUnit.Percent, size.width?.unit)
        assertEquals(20f, size.height?.value)
        assertEquals(10f, style.backgroundPosition.x.value)
        assertEquals(25f, style.backgroundPosition.y.value)
        assertEquals(CssLengthUnit.Percent, style.backgroundPosition.y.unit)
    }

    @Test
    fun `background-position 单值 center 与边缘坐标`() {
        val center = styled(".box { background-position: center }").find("div").style
        assertEquals(50f, center.backgroundPosition.x.value)
        assertEquals(50f, center.backgroundPosition.y.value)
        val edge = styled(".box { background-position: right bottom }").find("div").style
        assertEquals(100f, edge.backgroundPosition.x.value)
        assertEquals(100f, edge.backgroundPosition.y.value)
        val axis = styled(".box { background-position-x: 25%; background-position-y: 5px }").find("div").style
        assertEquals(25f, axis.backgroundPosition.x.value)
        assertEquals(5f, axis.backgroundPosition.y.value)
    }

    @Test
    fun `background 简写重置重复尺寸与位置`() {
        val style = styled(
            ".box { background-image: url(a.png); background-repeat: no-repeat; " +
                "background-size: cover; background-position: center; background: red }",
        ).find("div").style
        assertEquals(0xFFFF0000u, style.backgroundColor)
        assertNull(style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.Repeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Auto, style.backgroundSize)
        assertEquals(0f, style.backgroundPosition.x.value)
        assertEquals(0f, style.backgroundPosition.y.value)
    }

    @Test
    fun `多层图片保持前后顺序且非法尺寸不覆盖已有值`() {
        val multi = styled(
            ".box { background-image: url(a.png); background-image: url(a.png), url(b.png) }",
        ).find("div").style
        assertEquals("/OPS/a.png", multi.backgroundImageUrl)
        assertEquals(listOf("/OPS/a.png", "/OPS/b.png"), multi.backgroundLayers.map { it.url })
        val invalid = styled(
            ".box { background-image: url(a.png); background-size: 10px 20px 30px }",
        ).find("div").style
        assertEquals(CssBackgroundSize.Auto, invalid.backgroundSize)
        assertEquals("/OPS/a.png", invalid.backgroundImageUrl)
    }

    @Test
    fun `外部样式表与嵌套导入按各自目录解析背景图`() {
        val css = """
            body { background-image: url(../images/tile.png) }
            .box { background: url(../images/tile.png) no-repeat }
        """.trimIndent()
        val imports = mapOf(
            "OPS/styles/nested/entry.css" to "@import '../../themes/deep/background.css';",
            "OPS/themes/deep/background.css" to css,
        )
        val cases = listOf(
            Triple(css, "/OPS/images/tile.png", emptyList()),
            Triple("@import 'nested/entry.css';", "/OPS/themes/images/tile.png", imports.keys.toList()),
        )
        for ((source, expected, expectedRequests) in cases) {
            val chapter = chapter(source, "OPS/styles/background.css").copy(path = "OPS/chapter.xhtml")
            val requests = mutableListOf<String>()
            val root = prepareChapterStyles(chapter, loadResource = { path ->
                requests += path
                assertNotNull(imports[path], path).encodeToByteArray()
            }).root
            assertEquals(expectedRequests, requests)
            for (tag in listOf("body", "div")) {
                val url = assertNotNull(root.find(tag).style.backgroundImageUrl)
                assertEquals(expected, url, "$source / $tag")
                assertEquals(expected.removePrefix("/"), resolveEpubImageReference(chapter.path, url)?.key)
            }
        }
    }

    @Test
    fun `内联背景按章节目录解析并保留根路径与外部地址语义`() {
        val data = "data:image/png;base64,AbCd+/=="
        val http = "HTTP://Images.example/Tile%20Name.PNG?Token=AbC#Crop"
        val https = "https://Images.example/Tile%20Name.PNG?Token=AbC#Crop"
        val cases = listOf(
            Triple(
                "images/Tile%20Name.PNG?Version=AbC#Crop",
                "/OPS/text/images/Tile Name.PNG", "OPS/text/images/Tile Name.PNG",
            ),
            Triple(
                "/OPS/Images/Root%2520-%25-%23-%3F.PNG?Version=AbC#Crop",
                "/OPS/Images/Root%2520-%25-%23-%3F.PNG", "OPS/Images/Root%20-%-#-?.PNG",
            ),
            Triple(data, data, data),
            Triple(http, http, http.substringBefore('#')),
            Triple(https, https, https.substringBefore('#')),
        )
        for ((raw, expected, expectedKey) in cases) {
            for (property in listOf("background-image", "background")) {
                val chapter = chapter(
                    ".box { background-image: url(ignored.png) }", "OPS/styles/background.css",
                    inlineStyle = "$property: url('$raw')",
                ).copy(path = "OPS/text/chapter.xhtml")
                val style = styleChapter(chapter).find("div").style
                val url = assertNotNull(style.backgroundImageUrl)
                assertEquals(expected, url, "$property / $raw")
                assertNull(style.backgroundGradient)
                assertEquals(expectedKey, resolveEpubImageReference(chapter.path, url)?.key)
            }
        }
    }

    @Test
    fun `缺少来源路径的背景声明保留原始地址`() {
        val raw = "../Images/Tile%20Name.PNG?Version=AbC#Crop"
        for (property in listOf("background-image", "background")) {
            val image = parseCssDeclarations("$property: url('$raw')")
                .single { it.property == CssProperty.BackgroundImage }.value as CssBackgroundImage
            assertEquals(raw, image.url, property)
        }
    }

    @Test
    fun `反序中心边缘位置与四方向原写法等价`() {
        val directions = listOf("left", "right", "top", "bottom")
        for (direction in directions) {
            val expected = styled(".box { background-position: $direction center }").find("div").style.backgroundPosition
            for (declaration in listOf(
                "background-position: CENTER $direction",
                "background: white url(tile.png) no-repeat center $direction / 18px 10px",
            )) {
                assertEquals(expected, styled(".box { $declaration }").find("div").style.backgroundPosition, declaration)
            }
        }
    }

    @Test
    fun `双轴重复长属性和斜线两侧简写归一为已有四模式`() {
        val cases = listOf(
            "repeat repeat" to CssBackgroundRepeat.Repeat,
            "repeat no-repeat" to CssBackgroundRepeat.RepeatX,
            "no-repeat repeat" to CssBackgroundRepeat.RepeatY,
            "no-repeat no-repeat" to CssBackgroundRepeat.NoRepeat,
        )
        for ((axes, expected) in cases) {
            val declarations = listOf(
                "background-repeat: $axes",
                "background-repeat: ${axes.uppercase().replace(" ", "  /*轴*/  ")}",
                "background: white url(tile.png) $axes 7px 3px / 18px 10px",
                "background: white url(tile.png) 7px 3px / 18px 10px $axes",
            )
            for (declaration in declarations) {
                assertEquals(expected, styled(".box { $declaration }").find("div").style.backgroundRepeat, declaration)
            }
        }
    }

    @Test
    fun `非法双轴与分隔重复字段不覆盖已有背景`() {
        for (value in listOf("repeat repeat repeat", "repeat-x no-repeat", "repeat-y repeat", "repeat invalid")) {
            val style = styled(".box { background-repeat: no-repeat; background-repeat: $value }").find("div").style
            assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat, value)
        }
        for (value in listOf(
            "repeat url(new.png) no-repeat", "repeat red no-repeat", "repeat repeat repeat",
            "repeat-x no-repeat", "repeat 7px 3px / 18px 10px no-repeat",
        )) {
            val style = styled(".box { background: blue url(old.png) no-repeat; background: $value }").find("div").style
            assertEquals("/OPS/old.png", style.backgroundImageUrl, value)
            assertEquals(0xFF0000FFu, style.backgroundColor, value)
            assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat, value)
        }
    }

    @Test
    fun `多层简写独立解析渐变图像盒子与颜色且保留资源路径`() {
        val style = styled("""
            .box { background: linear-gradient(red, rgba(0,0,0,.4)) left top / 40px auto no-repeat content-box,
                url('../Images/Rose,1.PNG') right 20px center / cover round space border-box padding-box #123456; }
        """.trimIndent()).find("div").style
        val (top, bottom) = style.backgroundLayers
        assertNotNull(top.gradient)
        assertEquals(CssBackgroundClip.ContentBox, top.clip)
        assertEquals(CssBackgroundOrigin.ContentBox, top.origin)
        assertEquals(CssBackgroundRepeat.NoRepeat, top.repeat)
        assertEquals(CssBackgroundSize.Explicit(CssLength(40f), null), top.size)
        assertEquals("/Images/Rose,1.PNG", bottom.url)
        assertEquals(CssBackgroundSize.Cover, bottom.size)
        assertEquals(CssBackgroundRepeat.RoundSpace, bottom.repeat)
        assertEquals(180f, bottom.position.x.resolve(200f))
        assertEquals(CssBackgroundClip.PaddingBox, bottom.clip)
        assertEquals(CssBackgroundOrigin.BorderBox, bottom.origin)
        assertEquals(0xFF123456u, style.backgroundColor)
    }

    @Test
    fun `长属性分轴覆盖并按图层数循环且可显式继承`() {
        val root = styled("""
            body {
                background-image: url(one.png), none, url(three.png);
                background-repeat: round, space no-repeat;
                background-position: left top, right bottom;
                background-position-x: 25%;
                background-origin: content-box, padding-box;
                background-clip: border-box, text;
            }
            .box { background: inherit; background-size: contain; }
        """.trimIndent())
        val layers = root.find("div").style.backgroundLayers
        assertEquals(listOf("/OPS/one.png", null, "/OPS/three.png"), layers.map { it.url })
        assertEquals(listOf(CssBackgroundRepeat.Round, CssBackgroundRepeat.SpaceNoRepeat, CssBackgroundRepeat.Round),
            layers.map { it.repeat })
        assertEquals(CssBackgroundClip.Text, layers[1].clip)
        assertEquals(CssBackgroundOrigin.ContentBox, layers[2].origin)
        assertEquals(listOf(25f, 25f, 25f), layers.map { it.position.x.resolve(100f) })
        assertEquals(listOf(0f, 100f, 0f), layers.map { it.position.y.resolve(100f) })
        assertEquals(List(3) { CssBackgroundSize.Contain }, layers.map { it.size })
    }

    @Test
    fun `背景函数紧接注释后保留双轴平铺词边界`() {
        val style = styled(".box {background:url(a.png)/* 相邻 */space round}").find("div").style
        assertEquals("/OPS/a.png", style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.SpaceRound, style.backgroundRepeat)
    }

    @Test
    fun `无图父元素保留各轴的计算长度与独立列表周期`() {
        val node = styled("""
            body {font-size:20px; background-position-x:1em,30%,70%; background-position-y:2em,4px}
            .box {font-size:10px; background-image:url(a),url(b),url(c); background-position:inherit}
        """.trimIndent())
        val layers = node.find("div").style.backgroundLayers
        assertEquals(listOf(20f, 30f, 70f), layers.map { it.position.x.value })
        assertEquals(listOf(40f, 4f, 40f), layers.map { it.position.y.value })
    }

    @Test
    fun `错误的分轴值与边缘组合不会覆盖先前定位`() {
        val style = styled(".box {background-position:20% 30%; background-position:right 2px left;" +
            "background-position-x:right 10px; background-position-y:bottom 1em}").find("div").style
        assertEquals(20f, style.backgroundPosition.x.value)
        assertEquals(30f, style.backgroundPosition.y.value)
    }

    @Test
    fun `三四值边缘定位按实际剩余空间计算并保留负偏移`() {
        for (position in listOf("right 20px center", "center right 20px", "calc(100% - 20px) center")) {
            val style = styled(".box {background-position:$position}").find("div").style
            assertEquals(-20f, style.backgroundPosition.x.resolve(0f), position)
            assertEquals(300f, style.backgroundPosition.x.resolve(320f), position)
            assertEquals(100f, style.backgroundPosition.y.resolve(200f), position)
        }
        val style = styled(".box {font-size:20px; background-position:bottom 2em right 10%}").find("div").style
        assertEquals(180f, style.backgroundPosition.x.resolve(200f))
        assertEquals(60f, style.backgroundPosition.y.resolve(100f))
    }

    @Test
    fun `任一背景层非法时整条简写失效`() {
        for (bad in listOf("red, url(b)", "url(a), url(b) / cover", "url(a), bogus", "url(a), url(b) left right 2px")) {
            val style = styled(".box {background:blue url(old); background:$bad}").find("div").style
            assertEquals("/OPS/old", style.backgroundImageUrl, bad)
            assertEquals(0xFF0000FFu, style.backgroundColor, bad)
        }
    }

    @Test
    fun `多看出血识别连写方向与别名并保留级联和非继承语义`() {
        val root = styled("body {duokan-bleed:LeFtTopRight} .box {background:url(tile.png)}")
        assertEquals(CssBleed(left = true, right = true, top = true), root.find("body").style.bleed)
        assertEquals(CssBleed(), root.find("div").style.bleed)
        assertEquals(false, root.find("div").style.hasDeclaredBleed)
        val alias = styled(".box {-duokan-bleed:both!important;duokan-bleed:none}").find("div").style
        assertEquals(CssBleed(true, true, true, true), alias.bleed)
        val reset = styled(".box {duokan-bleed:all; -duokan-bleed:auto}").find("div").style
        assertEquals(CssBleed(), reset.bleed)
        assertEquals(true, reset.hasDeclaredBleed)
    }

    @Test
    fun 多看出血只接受完整方向而不按子串误判() {
        for (invalid in listOf("small", "bright", "leftover", "top-leftover", "left right unknown", "none top")) {
            val style = styled(".box{duokan-bleed:bottom;-duokan-bleed:$invalid!important}").find("div").style
            assertEquals(CssBleed(bottom = true), style.bleed, invalid)
        }
        assertEquals(false, styled(".box{duokan-bleed:bad}").find("div").style.hasDeclaredBleed)
        val spaced = styled(".box{--s:top right;duokan-bleed:var(--s)}").find("div").style
        assertEquals(CssBleed(right = true, top = true), spaced.bleed)
    }

    @Test
    fun `圆角保留独立双轴半径与单角覆盖`() {
        val style = styled(".box {font-size:20px; border-radius:1em 20% 3px/5% 8px; border-top-right-radius:0}")
            .find("div").style
        val clip = assertNotNull(style.borderRadiusClip)
        assertEquals(listOf(20f, 0f, 3f, 40f), clip.insetRadiiX.map { it.resolve(200f) })
        assertEquals(listOf(5f, 0f, 5f, 8f), clip.insetRadiiY.map { it.resolve(100f) })
        assertEquals(false, styled(".box {border-radius:0}").find("div").style.hasBorderRadius)
    }

    @Test
    fun 双向横竖排按块轴和行内轴确定四角且椭圆半径不互换() {
        val modes = listOf("horizontal-tb" to listOf(1, 2, 4, 3), "vertical-rl" to listOf(3, 1, 2, 4),
            "vertical-lr" to listOf(1, 3, 4, 2))
        for ((mode, ltr) in modes) for (rtl in listOf(false, true)) {
            val css = """.box { writing-mode:$mode; direction:${if (rtl) "rtl" else "ltr"};
                --edge:1px 11px; border-start-start-radius:var(--edge); border-start-end-radius:2px 12px;
                border-end-start-radius:3px 13px; border-end-end-radius:4px 14px }"""
            val clip = assertNotNull(styled(css).find("div").style.borderRadiusClip)
            val values = if (!rtl) ltr else ltr.map { if (it % 2 == 1) it + 1 else it - 1 }
            assertEquals(values, clip.insetRadiiX.map { it.value.toInt() })
            assertEquals(values.map { it + 10 }, clip.insetRadiiY.map { it.value.toInt() })
        }
    }

    @Test
    fun 逻辑圆角和物理圆角按声明次序及重要性竞争() {
        val css = """.box { writing-mode:vertical-rl; border-start-start-radius:10px!important;
            border-radius:2px; border-end-end-radius:3px; border-bottom-left-radius:5px }"""
        val clip = assertNotNull(styled(css).find("div").style.borderRadiusClip)
        assertEquals(listOf(2f, 10f, 2f, 5f), clip.insetRadiiX.map { it.value })
    }

    private fun styled(css: String): StyledElement =
        styleChapter(chapter(css), baseFontSize = 16f, baseLineHeight = null)

    private fun chapter(css: String, sheetPath: String = "OPS/background.css", inlineStyle: String? = null): EpubChapter {
        val attributes = mapOf("class" to "box") + if (inlineStyle == null) emptyMap() else mapOf("style" to inlineStyle)
        val box = EpubElement("div", attributes, listOf(EpubText("背景")))
        return EpubChapter(
            0, "OPS/background.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet(sheetPath, css)),
        )
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}

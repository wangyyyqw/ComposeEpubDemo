# EpubFlux 排版与渲染引擎 API 使用指南

[快速接入](快速接入.md) · [返回首页](../README.md)

本文适用于 `0.2.0-rc.5`。从旧候选包升级时，请先核对[重新编译要求](快速接入.md#从旧候选版升级)。已有 `0.1.0` 项目请先阅读[从首版迁移](快速接入.md#从首版迁移)。

## 新接入推荐入口

接入 `epubflux-engine` 后，应用可以直接打开 EPUB，按指定尺寸排版并绘制页面。需要现成的阅读界面时，可选用配套的 `epub-compose`。两种方式共用 `EpubReadingRequest`，宿主按书保存原文 CFI 字符串即可。

以下入口的 Kotlin 公开签名只使用库主包和通用平台类型。已有项目仍可继续使用 `withBook`、`rememberEpubSession` 和会话版 `EpubReader`。

### 自建分页界面

```kotlin
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.read
import okio.Path

suspend fun readPage(engine: EpubFlux, file: Path, saved: String?, save: (String) -> Unit) =
    engine.read(EpubReadingRequest(file, saved), onCfiChanged = save) { book ->
        val page = book.layout(360, 480, fontSize = 18f)
        println(book.chapterTitle)
        println(page.sourceText)
        if (book.turnPage(forward = true)) println(book.currentPage?.sourceText)
        book.currentCfi
    }
```

实际界面应在页面可见期间保持 `read` 作用域存活。用 `page.draw(drawScope)` 绘制，用正文区坐标调用 `page.cfiAt(point)` 或 `page.openLinkAt(point)`。观察 `book.footnote` 并通过 `book.dismissFootnote()` 关闭。导航用 `goToChapter(index)` 或 `goToCfi(cfi)`，二者返回已就绪的页面。翻页后读取 `book.currentPage`。只保存原文位置，避免持有已关闭的会话或页面。

### 直接嵌入 Compose

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubReadingRequest
import okio.Path

@Composable
fun ReaderScreen(
    engine: EpubFlux,
    file: Path,
    saved: String?,
    save: (String) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    EpubReader(engine, EpubReadingRequest(file, saved), onCfiChanged = save, showError = showError)
}
```

初始位置仅在开书时读取。需要绑定自己的目录或搜索面板时，使用下面的组件状态入口。已使用 `withBook` 或 `rememberEpubSession` 的项目可以通过原会话的 `session.reading` 获得同一套接口，无需重新开书。

### 目录、搜索和文字样式

书架阶段可以读取 `readEpubMetadata(file).contents`，阅读时使用 `book.contents`。其中 `source` 区分 Nav、NCX 和按阅读顺序生成的目录，`chapters` 按原书顺序排列，`entries` 与 `children` 保留目录层级。纯分组的 `chapterIndex` 为空，点击时可展开子项。`activeContentsPath` 是当前目录项的层级下标。

```kotlin
import dev.composeepub.engine.EpubContentsEntry
import dev.composeepub.engine.EpubMatch
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubTextStyle

suspend fun applyStyle(book: EpubReadingSession, width: Int, height: Int) =
    book.layoutWithStyle(width, height, EpubTextStyle(
        fontSize = 18f,
        lineHeightMultiplier = 1.7f,
        paragraphSpacing = 8f,
        defaultFontFamilies = listOf("serif"),
        justifyUnspecifiedProse = true,
    ))

suspend fun selectEntry(book: EpubReadingSession, entry: EpubContentsEntry) =
    book.goToContents(entry)

suspend fun searchBook(book: EpubReadingSession, query: String, display: (List<EpubMatch>) -> Unit) =
    book.search.scan(query) { update -> display(update.results) }

suspend fun selectMatch(book: EpubReadingSession, match: EpubMatch) =
    book.search.goTo(match)
```

字号、段距和正文尺寸均以 CSS 像素计。样式变化时重新调用 `layoutWithStyle` 保留原文位置。

在原有 `EpubTextStyle` 上调用 `withTypography` 可得到一份新样式，原对象保持不变。正文的 `letterSpacingEm` 按各处应用局部样式前的字号计算，`firstLineIndentEm` 按普通 `p` 的字号计算。传 `null` 沿用书内设置，传 `0f` 清除该项间距。标题、列表、表格、浮动内容和多看图集保留自己的排版。

```kotlin
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubTextOverlay
import dev.composeepub.engine.EpubTextStyle

suspend fun emphasize(book: EpubReadingSession, startCfi: String, endCfi: String) =
    book.layoutWithStyle(358, 812, EpubTextStyle(fontSize = 18f).withTypography(
        letterSpacingEm = 0.05f,
        firstLineIndentEm = 2f,
        overlays = listOf(EpubTextOverlay(startCfi, endCfi, fontSizeScale = 1.25f, fontWeight = 700)),
    ))
```

`EpubTextOverlay` 使用同章的两个点 CFI，包含起点，不包含终点。无法解析、反向或不属于当前章的范围不参与重排。局部样式可设字体族、字重、斜体、字号倍率（0.75 到 2）和字距（−0.05 到 0.2 em）。局部字距按缩放后的字号计算，未指定时保留原有字距。重叠范围按属性合并，后写的非默认值优先。再次调用 `withTypography` 会替换整组排版设置，传回原样式可撤销覆盖。

`fontSize` 为普通正文的阅读字号。文档的 `html`、`body` 和 `blockquote` 边距和内缩按书内字号计算，表格、表题、单元格及其生成内容也使用书内字号链。例如书内基准为 16px、阅读字号为 18px 时，`body` 的 2.5em 外边距为 40px，普通正文的 2em 首行缩进为 36px，表格的 1.2em 字号为 19.2px。表内 `rem` 以书内根字号为准，百分比边距按包含块宽度计算。

设置阅读字号后，普通正文和独立 `pre` 的固定字号随阅读设置变化，包括类、ID、内联样式及 `!important` 声明。标题、居中短题、带边框的短题、表格和行内元素显式指定的固定字号仍按书内值排版。局部相对字号保留比例。段落中的行内文字和生成内容继承调整后的字号。

例如普通段落声明 `font-size:18.4px; width:10em; text-indent:2em; margin:1em auto`，阅读字号为 20px 时，文本宽度为 200px，首行缩进为 40px，上下外边距仍为 18.4px。将 `fontSize` 设为 `null` 可沿用书内字号。

阅读模式下，通用 `body` 百分比不重复计入正文，局部 `em` 和百分比逐级相乘，`rem` 回到阅读字号。通用 `html` 百分比按墨屿的根字号规则折算。例如阅读字号为 18px，`html` 为 125%，容器为 0.75em，段落为 1.2em，最终字号为 18 ÷ 1.25 × 0.75 × 1.2 = 12.96px。

段内 `br` 和 `inline-block` 不会中断普通正文的阅读行高。行内盒继承宿主字号和行高，自设的百分比行高按盒内最终字号计算，固定内边距和边框保持原值。

横排正文中，普通 `inline-block` 的宽高、边距和边框用 `em` 时通常按标签最终字号换算，用 `rem` 时按书内根字号换算。若标签自身字号用 `rem` 声明，先按书内字号计算盒子，再随阅读字号调整文字和直接以 `em`、`rem` 声明的外边距，`calc()` 外边距保留书内计算结果。

普通 `inline-block` 的自动宽度按最宽内容行加两侧内边距和边框计算，外边距另计。例如两个各宽 18px 的字，配合 `padding: .25em; border: .125em solid`，在 18px 字号下外框宽 49.5px。图片按实际排版宽度占位，保留原图的点击区域。

普通正文的阅读行高倍率覆盖书内固定行高、无单位倍率和 `!important` 行高。段落自身限定的百分比按最终字号换算，例如 18px 的 `140%` 为 25.2px。普通标题使用阅读行高，标题或局部容器自定的行高优先。阅读段距逐侧覆盖通用规则，保留段落自身限定的边距和 `!important` 边距。行高倍率或段距传入 `null` 时沿用书内对应声明。

整章 `vertical-rl` 竖排的正文列宽随阅读行高变化，段间保留书内左右边距，首列断行计入首行缩进。横排章节中的局部竖排组件保留原有行高。

横排普通列表先把列表的上下外边距和内边距分别计入首项与末项，再与相邻正文或列表折叠。列表内部相邻项仍按普通块折叠。带上下边框或独立格式上下文的列表保留自身的盒模型。

横排流式分页在页首和页尾回收普通文字的行距留白，保留章首标题的作者上距和题记的局部上距。连续插图中，最多两行、40 个 UTF-16 单元以内的居中短图注会尽量与后一幅图同页。可用 `break-inside: avoid` 让图片和自己的图注整组排版。

横排流式章节支持 `display: grid`。公开枚举新增 `CssDisplay.Grid`，对 `CssDisplay` 做穷举判断的 Kotlin 调用方需补充分支。网格可用固定长度、百分比、`fr`、`minmax()` 和 `repeat()` 定义行列，支持间距、命名区域、按行或列自动放置、密排和跨格。显式位置改变视觉顺序，阅读进度与选区仍按原文计算。跨行或视觉逆序的相邻行成组分页，续页不重复行距。轨道超宽、整组超页或行高不足以显示文字时，回退到普通块流。暂不支持命名网格线、`subgrid` 和 `inline-grid`。

固定宽度、定位坐标、边框宽度和图片尺寸保持原值。阅读模式下，横排普通文字框及正文、表格中的行内标签在文字超出指定高度或最大高度时按内容增高。正文行内标签增高后若超过整页，会独立成框分页，保留宽度、底色和边框。`box-decoration-break: clone` 会在每页重复上下装饰，`slice` 只在首尾封边。定位、浮动和显式裁剪的盒子保留作者高度，仍可能裁字或与后文重叠。

普通 `inline-block` 采用基线对齐时，`overflow: visible` 使用内部末行基线。设置 `hidden`、`clip`、`scroll` 或 `auto` 时，基线落在下外边距边缘，再应用 `vertical-align` 偏移。即使内容未溢出，也按同一规则对齐。

横排正文和表格中的静态 `inline-flex` 标签支持多层行内文字、图片、伪元素、`inline-block` 和嵌套弹性标签。子项可用 `align-self` 单独居中、靠边或拉伸。横向容器支持 `align-items: baseline` 和 `align-self: first baseline`，按每行的共同基线放置大小字号、图片与嵌套卡片。需要独立块排版或定位的子树继续使用块级布局。

正文中的 `inline-flex` 保留弹性布局。固定像素内边距和 `gap` 不随阅读字号放大，`em` 按各层标签的最终字号计算，表格内沿用书内字号。嵌套标签先分配宽度，再按内容区计算百分比图片。例如标签分得 120px，左右各有 4px 内边距且无边框，宽度为 50% 的图片占 56px。自动宽度按实际字宽累加，保留小数。

弹性子项内的百分比宽度按伸缩后的内容宽度计算。父盒有确定高度时，内层行内盒和图片按父盒内容高计算百分比高度。定高单行的拉伸和定高纵向容器的空间分配会扣除子项边距、边框与内边距。行内图片的外边距参与换行，图片命中区域仍按实际图像计算。

自动高度的块级 `flex` 容器中，带嵌套块和浮图的长卡片可按分配到的宽度跨页。并排长栏各自续排，短栏文字只出现一次。每栏按自己的首尾处理边框，`box-decoration-break: clone` 每页封边，`slice` 只封首尾。当前页放不下首片时，首片整体移到下一页。定高、显式裁剪的超页子项及需要反向换行的跨页布局仍回退到普通块流。

并排栏的章节原文按文档顺序连续交付。左栏跨页时，右栏已显示的文字可能稍后才计入页面原文。点击和跳转使用实际绘制位置对应的 CFI。

嵌套表格按外层单元格的内容宽度计算列宽。内外表都可使用 `rowspan` 和 `colspan`，并排合并格中的内表按各自每页的实际余高续排，保留旁列、格间距和内表首尾边框。续页能放下数据行时，内外表可分别重复 `thead`，重复表头及其中的嵌套表格只绘制，原文和定位只计一次。内表宽度无法适配外格或原文范围不一致时，保留按段落排版的兼容处理。

合并格内的块级弹性子项按单元格净宽分栏续排。匿名文字或无法匹配段落边界时保留原有兼容处理。横排多栏中的表格按栏宽排版，超出栏边界时回退到整行。

正式分页时，横排 `p` 内的浮图先按段落起点放置，图前和图后的文字连续绕排。段落声明 `clear` 时，正文会避开指定方向的浮图，包括本段刚放置的浮图。纯图片段的浮图在正文侧至少留出 8px，图文混排段的浮图沿用书内间距。浮动章节中的短居中图注会尽量与后文首行同页。

浮动图片按含边框、内外边距的范围绕排，文字越过浮图后恢复本栏宽度。正式分页时，正文段落中的行内浮图在原文中占一个 `U+FFFC`，命中和范围查询使用该字符的 UTF-16 偏移。纯图片段不占正文位置。单页能装下的浮动插图和图注可用 `break-inside: avoid` 整体换页。指定宽度、自动高度的静态横排浮动框可跨页续排文字、图文、多栏和表格。正文可在各页沿浮动框绕排，`clear` 会等对应方向的浮动框排完。与并排弹性栏相同，旁边提前显示的文字会在浮动框结束时按文档顺序计入原文。

同侧和异侧的多个长浮动框在宽度允许时可同时跨页。各框按文档顺序摆放，正文利用左右两侧之间的可用宽度。续页重新计算剩余浮动框的位置，放不下的后框顺延。正文按绕排后的实际行高分页。定宽行内图片和标签超出两侧之间的空隙时，会在最近的浮动框底部重新检查可用宽度，保留原尺寸。静态横排浮动框内的浮图和普通浮动文字可局部绕排，框内的清除段落只清除内部浮动。超页的独立图片、显式高度约束和裁剪等情况仍沿用原有回退规则。

单个行内弹性标签放得下一页时，`column-reverse` 和横向 `wrap-reverse` 改变视觉顺序，原文和定位仍按文档顺序。正文中未显式裁剪、自动增高且超过整页的多项标签会独立成框，按原文顺序分页。

扫描会逐章回调累计结果，界面可用 `scanned`、`total` 显示进度。只需最终列表时调用 `book.search.scan(query)`。请在用户选择后再定位，隐藏内容、其他会话的命中或失效结果返回空值。分页高亮矩形通过 `book.search.highlightRects` 读取，宿主可用 `clearHighlight()` 清除。切换查询时取消上一次扫描。

### 按书内日夜样式排版

宿主决定何时切换书内 `@media (prefers-color-scheme: dark)` 与 `light`。如果只调整纸色、文字颜色或墨水屏模式，用原有的 `page.data.preparePaint(palette)` 即可复用排版。

```kotlin
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import dev.composeepub.engine.EpubPagePaint
import dev.composeepub.engine.EpubPalette
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubTextStyle

suspend fun preparePage(book: EpubReadingSession, dark: Boolean, palette: EpubPalette): EpubPagePaint {
    val page = book.layoutForColorScheme(
        viewport = IntSize(360, 480),
        dark = dark,
        style = EpubTextStyle(fontSize = 18f),
        devicePixelRatio = 2f,
        paper = Rect(-12f, -16f, 372f, 496f),
    )
    return page.data.preparePaint(palette)
}
```

正文视口和可选纸面用 CSS 像素，纸面必须包含正文。将返回的绘制对象保留在阅读作用域内，按需在宿主画布上绘制。书内规则可能改变分页、命中区域和脚注。跟随系统主题时，由宿主在偏好变化后再次调用，按原文位置重排，并重新获取页、滚动切片和高亮矩形。`layout`、`layoutWithStyle`、`layoutPaper` 始终选择浅色。

书内样式可以按元素选择配色方案。以下规则让正文跟随宿主，插图说明固定为浅色。

```css
body {
    color-scheme: light dark;
    --ink: light-dark(#16324a, #f7e4b1);
    background-color: light-dark(white, #16202a);
    color: var(--ink);
}
figcaption {
    color-scheme: only light;
    color: var(--ink);
    background-color: white;
}
```

`color-scheme` 默认值为 `normal`，当前引擎在此情况下选浅色。只写 `dark` 或 `light` 可固定方案。同时声明两者时按宿主偏好选择。子元素继承方案和父级已计算的文字色，所以示例在说明文字上重新使用 `var(--ink)`。书内 `@media` 仍匹配宿主偏好。引擎不会根据 `color-scheme` 自动反转图片、纸色或未指定的文字色。

### 读取行框和页面数据

分页取 `page.data`，连续滚动取 `slice.data`。两者都返回 `EpubPageData`，几何相对本页或切片左上角，单位为 CSS 像素。以下示例按命中位置找到对应的行框，表格续页也能使用。

```kotlin
import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.EpubLine
import dev.composeepub.engine.EpubPageData

fun linesAt(data: EpubPageData, point: Offset): List<EpubLine> =
    (data.lines + data.tableLines).filter { it.rect.contains(point) }
```

- `lines` 提供正文行或竖排列，`tableLines` 包含格内文字、续格与重复表头。行框可用于辅助显示。需要精确选字时用页面或切片的 `hitTest` 和 `boundsForRange`。
- 横排正文混合字号时，即使文字都继承相同的显式行高，合成行框也可能更高。系统字体不同也会影响结果。请使用当前页的 `line.rect` 和 `line.baseline` 定位标注，跨设备恢复时保存原文 CFI。
- `line.text` 是显示片段。`firstOffset` 和 `endOffset` 属于章内原文，`layoutStart` 和 `layoutEnd` 属于该行的 `textLayout`，均为 UTF-16 半开区间。用 `sourceRuns` 中的 `sourceOffset` 换算测量边界，折叠空格的其他来源在 `aliases` 中。图片、换行与行内盒在 `sourceMarkers` 中。
- `verticalGlyphs` 和 `verticalRubies` 保留竖排字形与注音。横排注音见 `data.rubies`。表格单元格、图片、行内盒、背景与边框分别见 `tableCells`、`images`、`inlineBoxes`、`backgrounds` 和 `borders`。`textSlices` 是实际绘制带，已包含表格文字，切勿重复绘制。
- 这些列表按需生成，供检查排版及绘制叠层。组内绘制顺序无法单独还原全部 CSS 裁剪和合成效果。整页绘制使用下方的配色入口。会话关闭后不要继续持有排版对象、字体引用或引擎管理的位图。

### 在宿主画布上单独绘制文字

用 `data.textSlices` 的下标选择本次要绘制的文字带。一个文字带可能包含同一段的多行，和 `lines`、`tableLines` 的下标没有对应关系。换页、重排、切换图集帧或滚动切片后，用新数据准备配色并重新选择下标。

```kotlin
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPalette

fun prepareTextLayer(data: EpubPageData, palette: EpubPalette): DrawScope.(Offset) -> Unit {
    val paint = data.preparePaint(palette)
    val indices = data.textSlices.indices
    return { inset ->
        translate(inset.x, inset.y) {
            scale(density, pivot = Offset.Zero) {
                for (index in indices) paint.drawTextSlice(this, index)
            }
        }
    }
}
```

在排版或配色变化时调用 `prepareTextLayer`，每帧在宿主的 `DrawScope` 中调用返回的函数，传入物理像素边距。画布若已处于正文 CSS 像素坐标，可直接调用 `paint.drawTextSlice(this, index)`。文字带会按画布密度应用基线微调、阴影和装饰线，并裁剪到该带和正文视口的交集。越界下标抛出 `IllegalArgumentException`。

自行绘制原生文字时，在正文 CSS 像素坐标系内用 `slice.origin + Offset(0f, slice.paintShiftYAt(scope.density))` 作为文字原点。参数为正且有限的画布密度，返回值以 CSS 像素计。原属性 `paintShiftY` 对应 1 倍密度。使用 `background.paintRectAt(scope.density)` 取得与 `background.draw` 一致的绘制矩形，`background.rect` 保留排版时的范围。调用 `drawTextSlice` 或 `draw` 时不要再次加偏移。旧入口 `drawEpubPage` 沿用原生布局坐标。

调用 `layout`、`layoutWithStyle` 或 `layoutPaper` 时，将目标屏幕每个 CSS 像素对应的设备像素数传给 `devicePixelRatio`，默认值为 `1f`。正文宽高仍用 CSS 像素。横排正文在显式行高下混用字号或行高时，各字体分别按该密度取整，合并后的行高、基线和分页可能改变。换屏重排后，从新页取回文字带、配色和选区矩形，用原文 CFI 恢复阅读位置。

翻页动画或离屏缩略图只需切换绘制画布时，可复用已有排版和配色。绘制密度只影响像素对齐，命中、选区和分页仍使用原页坐标。

连续滚动自绘时，若样式可能含 `background-attachment: fixed`，使用 `paint.drawInViewport(scope, viewport, inset, highlights)`。`viewport` 是切片正文 CSS 坐标系中的当前可见矩形，滚动后须更新；普通 `paint.draw` 继续用于静态纸面或不含 fixed 背景的绘制。固定背景仍裁剪在作者设置的盒或整纸绘制区内，变换祖先下按普通滚动背景处理。

横排文字带会保留各层文字装饰。例如，段落的红色波浪线经过带蓝色删除线的子元素时，两条线都会绘制。子元素的 `text-decoration:none` 只取消自身的装饰。直接绘制底层 `TextLayoutResult` 会绕过这些处理，见[独立宿主测试](../integration/consumer/src/desktopTest/kotlin/PageDataTest.kt)。

横排 `text-shadow`、`duokan-text-shadow` 和 `-duokan-text-shadow` 可声明多层阴影，第一层在最前。子元素继承偏移和模糊半径的计算值。省略颜色或写 `currentColor` 时，阴影跟随子元素的文字色。例如父元素声明 `font-size: 10px; text-shadow: 1em 0, -5px 0 red`，子元素声明 `font-size: 20px; color: blue`，子元素右侧仍偏移 10px，颜色变蓝。左侧仍是红色。

此入口保留宿主底图，不铺纸色。在 Android 上，不透明整纸与单独绘制文字带使用不同的混合模式，字形边缘可能有一个通道值的舍入差。需要对照两种绘制结果时，可让宿主先铺相同底色，再使用透明纸色绘制整页。

宿主可在绘制前后按 `boundsForRange` 叠加高亮。横排正文的普通行内底色已从文字带分离。行间没有重叠时，可以先绘制相应的 `data.backgrounds`，再绘制文字带。表格内的普通底色仍可由原生文字跨度绘制。其他独立背景、图片、注音、列表标记、强调点、断词尾标记、竖排字形与祖先变换等需另行处理。图集文字使用 `galleryPages` 各分片自己的 `data` 和坐标。

小行高或大内边距可能使后一行的背景盖住上一行的文字。本版按“上一行文字 → 本行背景和底边 → 本行文字”绘制。需要保留这个顺序时，直接使用 `paint.draw`，或按下例在原位置接管背景。行、文字带和背景的下标没有一一对应关系。

```kotlin
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.composeepub.engine.EpubPagePaint

fun DrawScope.drawInBookOrder(paint: EpubPagePaint) {
    val ordered = paint.withDecorations(background = { box ->
        box.draw(this)
        true
    })
    ordered.draw(this)
}
```

### 区分排版框和可见坐标

`data.lines`、`images` 和 `galleries` 中的矩形保留 CSS 变换前的排版坐标。需要点击、选字和高亮时，使用页面或滚动切片的 `hitTest`、`cfiAt` 和 `boundsForRange`。宿主先撤销自己施加的动画、边距和密度换算，再将触点传入引擎。书内的二维变换与组裁剪由引擎处理。

`boundsForRange` 与命中的 `rect` 返回可见区域的轴对齐包围框。旋转、斜切、圆角和非矩形裁剪可能使包围框含有透明部分。请用原触点调用 `openLinkAt` 或 `mediaAt`，不要仅按矩形包含关系触发链接。折叠到零面积的变换不接受点击。透明度为零的元素仍保留原文命中。

### 重叠内容与点击穿透

当多个原文目标覆盖同一点时，`hitTest`、`cfiAt`、`mediaAt` 和 `openLinkAt` 按绘制组的层级和顺序选择前景目标。正文盖住音频封面时，点击文字不会触发底层媒体。设置 `pointer-events: none` 可让点击穿过该元素，子元素继承此设置，也可以显式设为 `auto` 恢复命中。分页、滚动和切帧后的图集都支持这两种值。

禁用点击不会删除原文或绘制框。用已保存的 CFI 范围或 UTF-16 偏移调用 `boundsForRange` 仍可高亮该内容。纯背景和装饰不提供原文点击目标。引擎不派发 DOM 事件，也不支持 SVG 特有的按填充或描边命中。

### 在整页绘制中替换装饰

需要保留作者的叠放顺序、祖先变换、裁剪和透明度时，从已有配色对象创建一个带回调的绘制对象。可在宿主每次翻页动画时复用它。下面只替换纯红色底的盒子，边框和其他背景仍由引擎绘制。

```kotlin
import androidx.compose.ui.graphics.Color
import dev.composeepub.engine.EpubPagePaint

fun recolorBoxes(paint: EpubPagePaint): EpubPagePaint =
    paint.withDecorations(
        background = { box ->
            val replace = box.color == Color.Red && !box.hasImage && !box.hasGradient
            if (replace) drawRect(Color(0xFF854432), box.rect.topLeft, box.rect.size)
            replace
        },
    )
```

正式横排分页时，行内文字的左右内边距、边框宽度和正外边距参与断行。跨行的元素只在首尾各计入对应一侧的宽度，嵌套元素逐层累加。留白不占用原文或 CFI 偏移。

行内底色跟随字体上下沿和作者内边距，不覆盖外边距。外层背景跨过粗体等子样式，遇到换行时每行单独生成背景。嵌套底色由外向内绘制。`EpubBackground.rect` 给出排版时的 CSS 坐标，`background.draw(scope)` 会按当前画布密度对齐像素。半透明底色只需绘制一次。

`background`、`border` 和 `outline` 回调分别处理盒子背景、边框和轮廓。返回 `true` 表示接管当前步骤，什么也不画即可隐藏它。返回 `false` 会继续默认绘制。背景步骤包含盒子自身的圆角、背景层和阴影，直接画矩形会一并替换这些效果。回调收到的是已考虑纸面出血的局部坐标，使用当前 `DrawScope` 即可。请勿保留画布引用。整纸底色与根背景不进入回调。

每次调用 `withDecorations` 都会替换以上三个装饰回调，保留 `withImageRenderer` 设置的图片回调。两个方法均返回新对象，原绘制对象、排版、命中和阅读进度保持不变。图集仅绘制当前帧。

### 书内颜色与宿主画布

桌面端和 iOS 使用 Compose 1.9.3 时，建议用 `data.preparePaint(palette)` 准备文字并在宿主画布调用 `paint.draw(this)` 或 `paint.drawTextSlice(this, index)`。引擎会协调后台分页和前台绘制对 Compose 文字样式缓存的访问。宿主直接对 `line.textLayout` 调用 Compose 的 `drawText`，自行创建 `TextMeasurer`，或由其他 Compose 组件绘字，都在这项保护之外。自绘翻页动画可以复用已绘制的页面位图，逐帧改变位置和裁剪。

本版将书内颜色转成八位 sRGB。除 `rgb()`、`hsl()`、`hwb()` 外，还支持 `lab()`、`lch()`、`oklab()`、`oklch()`，以及 `color()` 的预定义空间 `srgb`、`srgb-linear`、`display-p3`、`display-p3-linear`、`a98-rgb`、`prophoto-rgb`、`rec2020`、`xyz`、`xyz-d50` 和 `xyz-d65`。例如 `oklch(60% 25% .5turn)` 在本库中输出 `#239382`，多看 `duokan-text-fill` 可使用同一写法。

线性光 sRGB 的 50% 对应约 188，普通 sRGB 的 50% 对应 128。`rec2020` 采用 Chrome 159 的分段曲线，50% 灰输出 139，与 [CSS Color 4 中的 2.4 次幂曲线](https://www.w3.org/TR/css-color-4/#predefined-rec2020)有差异。独立颜色的缺失通道 `none` 按零处理。转换到 sRGB 后裁剪超出范围的通道。暂不支持相对颜色语法。最终画布仍输出 sRGB，渐变色标之间不会相互借用缺失通道。

`drop-shadow()` 使用同一套颜色转换。省略投影颜色或写 `currentColor` 时使用元素的文字颜色。

### 渐变颜色与过渡提示

背景、横排 `background-clip: text` 和多看填色共用渐变规则。传统色标默认使用 sRGB。任一色标使用 `lab()`、`lch()`、`oklab()`、`oklch()` 或 `color()` 时，默认改用 Oklab。显式指定 `in` 可以覆盖默认值。下表以从红到蓝的水平渐变为例。

| CSS 值 | 绘制效果 |
| --- | --- |
| `linear-gradient(90deg, red, blue)` | 中点约为 `#800080` |
| `linear-gradient(90deg in oklab, red, blue)` | 中点约为 `#8C53A2` |
| `linear-gradient(in srgb-linear 90deg, red, blue)` | 中点约为 `#BC00BC` |
| `linear-gradient(90deg, red, 25%, blue)` | 红蓝等量混合的位置移到宽度的四分之一 |

`in` 可放在方向或形状参数之前或之后，支持上文列出的 `color()` 预定义空间以及 `lab`、`oklab`。透明度参与预乘插值。超出 sRGB 的现代色标尽量保留线性光分量，最后再转成八位 sRGB。已归档的 `0.2.0-rc.1` 不支持极坐标插值。

本版支持 `in hsl`、`in hwb`、`in lch` 和 `in oklch`。默认沿较短弧插值，可以在空间名后加 `shorter hue`、`longer hue`、`increasing hue` 或 `decreasing hue`。色相角按进度插值，其他通道按透明度加权。

| CSS 值 | 可观察的效果 |
| --- | --- |
| `linear-gradient(90deg in hsl, red, blue)` | 中间为品红 |
| `linear-gradient(in hsl longer hue to right, red, blue)` | 从红经黄、绿、青到蓝 |
| `conic-gradient(in hwb longer hue, red 0 100%)` | 两端同为红色，色相走完一圈 |
| `radial-gradient(circle in oklch decreasing hue, red, blue)` | 从圆心向外按色相角递减的方向插值 |

色相路径只能用于这四种空间。`in srgb longer hue` 使整条渐变声明失效，保留此前有效的声明。LCH 和 OKLCH 中灰阶端点的色相对转换精度敏感，接近灰色或色域边界时可能与浏览器有可见差异。

渐变中的 `currentColor` 取当前元素的文字色。例如父元素用红字和 `linear-gradient(currentColor, blue)`，子元素设置 `background-image: inherit; color: green`，子元素的渐变从绿到蓝。显式继承 `background-color: currentColor` 也按子元素取色。文字色来自 Display P3 等现代颜色时，默认插值空间仍为 Oklab。

单个色标也有效。例如 `background: linear-gradient(currentColor) center / 50% 2px no-repeat` 在元素中央画一条半宽的细线。引擎按背景图的尺寸、定位、重复和裁剪规则绘制。

两个相邻色标之间可以有一个独立的过渡提示。线性和径向渐变接受长度或百分比，圆锥渐变接受角度或百分比。提示采用与 Chrome 相同的九点近似，色彩空间转换和抖动仍可能带来像素差异。宿主调用 `paint.draw` 或 `paint.drawTextSlice` 即可沿用书内渐变，无需在每帧重算色带。

重复渐变以首末色标的距离为周期，保留第一个色标的偏移。例如 `repeating-linear-gradient(to right, red 10px 30px, blue 30px 50px)` 的周期为 40 像素，左端先出现 10 像素蓝色。线性和径向渐变允许负位置及超过 100% 的色标，未定位的中间色标在相邻已定位色标间均分。周期为零时跟随 Chrome 159 使用末色，[CSS Images 3](https://www.w3.org/TR/css-images-3/#repeating-gradients) 对该情况规定使用平均色。

方向关键字 `to top right` 等按渐变区域的实际宽高决定方向，相邻两角位于同一条等色线上。`45deg` 始终保持固定角度。平铺背景使用单块瓦片的宽高，横排标题和行内文字使用各自的填色范围。

横排文字和背景均支持线性、径向、圆锥渐变以及各自的重复写法。径向渐变支持圆形和椭圆，中心可用 `at top right`、`at 25% 60%` 或 `at right 12px bottom 8px`。默认半径为 `farthest-corner`，也可指定 `closest-side`、`farthest-side` 或 `closest-corner`。一个长度表示圆半径，两个长度或百分比分别指定椭圆的水平和垂直半径。例如 `radial-gradient(ellipse 2em 40% at 25% 60%, red, blue)` 的水平半径为两倍元素字号，垂直半径为渐变区域高度的 40%。

圆半径不接受百分比。同一半径的 `calc()` 不支持把长度与百分比相加减。任一半径为零时，普通渐变使用末色，重复渐变在仍有相对色带宽度时按宽度合色。

圆锥渐变默认从十二点顺时针着色。`from` 指定起始角，`at` 指定中心。色标接受百分比、角度和无单位的零，可以指定两个位置。例如 `repeating-conic-gradient(from 45deg at 25% 60%, red 0, blue 90deg)` 每 90 度重复一次。起始角和色标角度接受 `deg`、`grad`、`rad` 和 `turn`。可用同样的写法设置多看横排文字填色。

重复周期为零时取末色。为限制绘制开销，重复展开超过 4,096 个色标时使用一个周期内的加权平均色。圆锥渐变暂不支持角度计算表达式。斜向色带交界和字形的抗锯齿边缘可能与浏览器有像素差异。

横排标题可以用多看 `duokan-text-fill: linear-gradient(to right, red, blue)`，也可以用以下 CSS。文字填色在文字排版结果中，宿主可直接调用 `page.draw` 或整页配色绘制。只读取行内的纯色属性会丢失画刷。墨水屏模式使用局部底色选择黑白文字。

```css
h2 {
    background: linear-gradient(to right, red, blue);
    background-clip: text;
    color: transparent;
}
```

如果渐变需要读取文字色，请保留 `color` 并用 `-webkit-text-fill-color: transparent` 露出字形背景。写成 `color: transparent` 会让 `currentColor` 也变透明。多看填色与 `color` 参与同一属性的级联，因此多看渐变内的 `currentColor` 取父元素传下来的文字色。

也识别 `-webkit-background-clip: text` 和 `-webkit-text-fill-color`。单层渐变可叠在作者底色上，半透明文字再叠在渐变上。比如蓝色字形背景叠加 `color: rgba(255,0,0,.5)`，字形内部为紫色。子元素改为透明会露出原蓝色。剩余透明度由宿主纸色或下方图层决定。

段落按排版区域定位。横排行内渐变按声明所在元素的实际文字范围定位。加粗或改色的子元素占用原色带的宽度，相邻元素即使用相同的渐变声明也各自起算。

行内元素默认按 `box-decoration-break: slice` 连续着色，换行处按父元素的文字方向拼接色带。指定 `box-decoration-break: clone` 或 `-webkit-box-decoration-break: clone` 后，每行按自身宽度重新着色。多看渐变字沿用这套规则。翻页预览可以直接使用目标页的 `preparePaint`，无需按页重建渐变。

字形前景和裁剪背景先合成后绘制，边缘抗锯齿可能与浏览器分次绘制有差异。图片、多层背景、复杂双向文字、首字下沉绕排和独立装饰的遮罩效果尚未与浏览器逐一对齐。竖排渐变字保留首色。

### 单独绘制一个盒子的装饰

宿主自绘正文时，可以从 `data.backgrounds` 和 `data.borders` 选择需要的装饰。以下示例假设宿主已选好同一盒子的背景和边框，并已把画布变换到正文局部 CSS 像素坐标。两个列表的下标没有对应关系。

```kotlin
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.composeepub.engine.EpubBackground
import dev.composeepub.engine.EpubBorder

fun DrawScope.drawBox(
    background: EpubBackground?,
    border: EpubBorder?,
    content: DrawScope.() -> Unit,
) {
    background?.draw(this)
    border?.draw(this)
    content()
    background?.drawOutline(this)
}
```

背景绘制包括作者底色、渐变、图片和阴影。边框绘制沿用分页分片与边框图片规则。宿主可跳过任一步，或在自己的离屏画布上复用该步骤。单独绘制使用原始盒子范围，不扩展到纸面出血区，也不应用祖先变换、组透明度或整页配色。需要完整叠放顺序时，直接使用 `EpubPagePaint.draw`，避免重复叠加装饰。

本版支持多层 `box-shadow`。例如 `box-shadow: 0 0 0 2px red, 0 0 0 6px blue, inset 4px 0 currentColor` 在边框外绘制 2px 红圈和 4px 蓝圈，并在左侧边框内沿绘制 4px 的文字色阴影。外阴影在背景下方，内阴影在背景上方、边框下方。同类阴影中第一层在最前。阴影可超出 `background.rect`，离屏绘制时需要留出空间。

盒阴影默认不继承。显式使用 `box-shadow: inherit` 时，颜色与长度按上述文字阴影的规则处理。只要一层声明无效，整组回退。例如模糊半径不能是负长度，扩张距离可以为负。跨页拆开的盒子沿用原来的处理，只有同时包含起始和结束边的片段绘制阴影。模糊和圆角抗锯齿可能存在平台差异。

### 切换多看图集与读取媒体

Compose 阅读器在多帧画廊下方提供循环切换按钮，点中间序号也可前进。当前选图只在阅读窗口中保留，切图不修改书籍进度。

使用原始页面绘制时，可通过 `EpubPage.galleryItems()` 取得图集，用 `page.selectGalleryFrame(galleryIndex, frameIndex)` 返回选帧后的页面。重新准备该页配色，用 `session.hitTestGalleryPage(selectedPage, point)` 命中正在显示的帧。传入本会话当前分页或滚动片段及其局部坐标，重排后重新取页。这三个扩展位于 `dev.composeepub.engine`，旧版 `0.2.0-rc.1` 仍使用下面的视图接口。

多看图集和媒体的类名按 CSS 空白分隔，包括空格、制表符、换行、回车和换页符。不换行空格和全角空格属于类名的一部分。

分页视图和滚动切片默认显示第一帧。以下示例供宿主在滑动结束时选帧，并在点击时按需读取资源。

```kotlin
fun nextFrame(page: EpubPageView, index: Int): EpubPageView {
    val gallery = page.data.galleries.getOrNull(index) ?: return page
    val next = gallery.selectedFrameIndex + 1
    if (next !in gallery.frames.indices) return page
    return page.withGalleryFrame(index, next)
}

suspend fun mediaBytes(book: EpubReadingSession, page: EpubPageView, point: Offset): ByteArray? {
    val path = when (val media = page.mediaAt(point)) {
        is EpubMedia.Image -> media.resourcePath
        is EpubMedia.Playback -> media.sources.firstOrNull()?.resourcePath
        null -> null
    } ?: return null
    return book.readResource(path, maxBytes = 4L * 1024 * 1024)
}
```

宿主保留返回的视图，用它绘制、准备配色、计算高亮、命中和打开链接。下标从零开始，越界抛出 `IllegalArgumentException`。切帧不重排、不写入阅读进度。翻页预览可用 `EpubPageData.withGalleryFrame`。图集的 `rect` 和底部指示器高度 `indicatorHeight` 使用正文局部 CSS 像素。切片使用相对切片的坐标。重排或导航后重新取视图，旧视图失效后 `mediaAt` 返回空值。

缩略图可读取 `EpubGalleryFrame.imageResourcePath`。引擎优先返回帧内第一张有资源路径的正文图，缺省时回退到无文字元素的背景图。纯文字帧可用 `sourceText` 生成预览。背景图可以作为预览，点击它不会触发交互图事件。

带 `duokan-page-fullscreen-interactive`、`duokan-page-fullscreen-spread-left` 或 `duokan-page-fullscreen-spread-right` 的整页图也能用上面的 `mediaBytes` 读取。滚动时改用 `slice.mediaAt(point)`。返回值是当前图片的完整书内资源，包含裁掉的部分。若窄屏选中了 `~slim`，返回该变体。宿主可以自行实现放大、旋转和关闭预览。适窗留白、缺失文件、内嵌数据和远程地址不会产生整页图资源事件。详见[多看兼容范围](多看扩展兼容性.md)。

`Image` 包含可选的交互图标题和副标题。`Playback` 提供是否为视频、标题、控制栏提示、封面、音频活动图片及候选资源。示例读取首个来源，实际播放前由宿主按解码能力选择并检查内容。资源键只用于书内读取，不能当成本地文件名。读取上限必须为正，实际取调用方限额与 32 MiB 的较小值。缺失、超限或不可读返回空值。接口一次读取完整条目，未提供大视频流式播放。

### 取得图集当前帧的排版

图集在外层排版中占一个位置。外层的 `images`、`lines`、`textSlices` 等列表不重复收录帧内元素。选帧后调用 `data.galleryPages(index)`，按绘制顺序取得所有分片。帧内强制分页时会有多个分片。下标越界抛出 `IllegalArgumentException`。每个分片的 `data` 都是独立的 `EpubPageData`，坐标相对分片，原文偏移仍相对整章。读取排版不需要画布，也不会触发重新分页。

例如，宿主可以在翻页动画开始前定位标题，用下列矩形在上级页面绘制叠层。传入切帧后的页面、滚动切片或预览数据。

```kotlin
import androidx.compose.ui.geometry.Rect
import dev.composeepub.engine.EpubPageData

fun frameMarks(page: EpubPageData, index: Int, start: Int, end: Int): List<Rect> =
    page.galleryPages(index).flatMap { part ->
        part.data.boundsForRange(start, end).mapNotNull(part::boundsInPage)
    }
```

`boundsInPage` 接收分片局部矩形，应用图集缩放、祖先变换、裁剪和上级视口限制。旋转后返回轴对齐包围框，完全裁掉时返回空值。它不会推断分片内部某个元素的 CSS 变换，文字范围请先用分片的 `boundsForRange`。只需整页选区时直接用上级页面的 `boundsForRange`。

自行绘制时，在图集祖先变换内，先按 `part.clip` 裁剪，再平移到 `part.origin`，以 `Offset.Zero` 为中心按 `part.scale` 等比缩放，最后绘制分片局部内容。裁剪框已排除底部指示器。可按 `gallery.paintOrder` 与同一绘制组中的其他元素排序。需要保留全部 CSS 合成效果时使用上级页面的 `preparePaint`，单独调用分片的 `draw` 会按独立页面绘制纸色。分片和位图随上级页面使用，预览结束后释放引用。

### 在原图层替换图片

下例只给允许显示占位的缺图绘制浅色块。其他图片继续由引擎绘制。

```kotlin
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPalette

private fun EpubPageData.prepareFrame(palette: EpubPalette) =
    preparePaint(palette).withImageRenderer { image, bounds ->
        val replace = image.bitmap == null && image.drawMissingPlaceholder
        if (replace) drawRect(palette.text.copy(alpha = .16f), bounds.topLeft, bounds.size)
        replace
    }
```

回调在原叠放位置执行，沿用祖先变换和裁剪。画布已裁到 `bounds`，单位为当前图层的 CSS 像素。普通图片取 `image.contentRect`，整页图取纸面边界，左上角可能是负值。需要按原比例和对齐方式绘制位图时，用 `image.bitmapDestination(bounds)` 取得裁剪前的目标。

返回 `true` 跳过默认绘制，什么也不画即可隐藏图片。返回 `false` 继续默认绘制，已画的内容仍然保留。再次调用 `withImageRenderer` 只替换图片回调。该入口覆盖正文、整页图和图集当前帧中的图片，不处理 CSS 背景图或列表标记图，也不改变资源加载及点击命中。

投影和本体会分别绘制，同一帧内可能多次调用同一张图的回调。请在回调外准备资源，回调内只绘制，不更新阅读状态或保存画布引用。

### 在宿主画布上单独绘制图片

本版的 `image.bitmapDestination()` 返回应用 `object-fit` 和 `object-position` 后、裁剪前的位图矩形。单位为正文 CSS 像素，缺图返回 `null`。宿主把整张 `image.bitmap` 缩放到该矩形，按 `image.contentRect` 裁剪。比如宽高比 2 的原图以 `cover` 右对齐填入 40 × 40 的内容框，目标宽 80，左侧 40 会被裁掉。

`object-fit: fill` 是图片默认值。位图拉伸后与内容框等大，百分比可用的剩余空间为零，但长度偏移仍生效。比如 `object-position: right 10px bottom 6px` 将位图往左上移动 10 和 6 个 CSS 像素。空出的部分露出背景，点击仍按内容框命中。`object-position` 不接受背景图专用的三值写法。

当前源码中，普通流式章节里的无样式单图通常按固有尺寸排版。固定像素尺寸的正文图片遵循 `object-fit` 和 `object-position`。若独立图片的 CSS 宽高均为 `100%`，且外层没有阻止整页显示的装饰或其他内容，引擎会按整页等比居中。封面、固定版和 OPF 显式整页标记另有适配规则。使用旧候选包时请以随包说明为准。

整页图片默认沿用正文预览布局。需要整纸效果时，将纸面相对正文的边界传给 `image.bitmapDestination(paperBounds)`，并按纸面裁剪。普通图片忽略该参数。目标矩形尚未应用祖先变换、圆角或滤镜，自绘整页可直接复用下方配色入口。

### 按正式阅读的配色绘制整纸

```kotlin
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPagePaint
import dev.composeepub.engine.EpubPalette

fun prepareNightPage(data: EpubPageData): EpubPagePaint =
    data.preparePaint(EpubPalette(background = Color.Black, text = Color.White))

fun DrawScope.drawNightPage(paint: EpubPagePaint, marks: List<Rect>) {
    paint.draw(this, inset = Offset(16f * density, 24f * density), highlights = marks)
}
```

在页面或配色改变时准备一次，绘制时复用结果。整纸接口会铺纸色、绘制作者背景、正文和高亮，整页图片按纸面边界处理。`inset` 为正文原点相对画布左上角的物理像素偏移，正文及高亮由绘制器按画布密度缩放。自建透明预览仍可调用原来的 `page.draw(scope)` 或 `slice.draw(scope)`。

### 宿主自行绘制翻页过程

以下接口从本版开始提供，旧 `0.1.0` 包仅支持直接翻页与默认高亮。先完成排版，再按顺序调用 `turnPageWithPreview`。目标页准备好后，宿主在挂起回调中按自己的帧时钟绘制。返回 `true` 提交一次，返回 `false` 保留原页。书首或书尾没有目标时不进入回调，直接返回 `false`。

从章首调用 `turnPageWithPreview(false)` 时，引擎等待上一章排完才把真实末页交给回调。等待期间可继续绘制原页。若用户提前松手并决定回弹，可取消这次调用所在的协程。进入回调后再决定回弹时，直接返回 `false`。见[跨章回翻示例](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L353)。

```kotlin
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPagePaint
import dev.composeepub.engine.EpubPalette
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubSourceRange

class Sheet(val paint: EpubPagePaint, val marks: List<Rect>)

suspend fun nextPage(
    book: EpubReadingSession,
    palette: EpubPalette,
    annotations: Map<Int, List<EpubSourceRange>>,
    animate: suspend (Sheet, Sheet) -> Boolean,
): Boolean {
    fun prepare(page: EpubPageData) = Sheet(
        page.preparePaint(palette),
        annotations[page.chapterIndex].orEmpty().flatMap { page.boundsForRange(it) },
    )
    val current = prepare(book.currentPage?.data ?: return false)
    return book.turnPageWithPreview(forward = true) { target ->
        animate(current, prepare(target))
    }
}

fun DrawScope.drawFrame(current: Sheet, next: Sheet, progress: Float) {
    current.paint.draw(this, Offset.Zero, current.marks, Color(0x66FFD54F))
    val edge = size.width * (1f - progress.coerceIn(0f, 1f))
    clipRect(left = edge) {
        translate(edge) { next.paint.draw(this, Offset.Zero, next.marks, Color(0x664A90E2)) }
    }
}
```

`annotations` 按章节下标分组。预览期间 `book.currentPage` 仍指向原页。用 `target.boundsForRange(range)` 取得目标页的可见矩形，其他章节或不可见的范围返回空列表。若持久化了范围 CFI，可在回调内用 `book.resolveRange(cfi, target.chapterIndex)` 还原。临时标注可直接传章内 UTF-16 偏移 `target.boundsForRange(start, end)`，终点不包含在内，第二页起点通常不为零。

示例中正文与纸面等大。`animate` 由宿主实现，可在界面或离屏画布反复调用 `drawFrame`。每页的配色和标注矩形各准备一次，逐帧改变位移和裁剪即可。带边距时分别传入两页的物理偏移。多色标注可另用宿主画布绘制。

回调返回后丢弃预览对象，不再调用 `turnPage`。异常或协程取消会释放预览资源并传播给调用方。动画期间发生重排或导航时，停止旧帧绘制并从新页取框，旧回调无法覆盖新位置。阅读会话应覆盖整个动画期。

### 需要出血的自建纸面

使用 `EpubReader` 时，组件自动传入整纸边界。自建界面需要在排版前提供同一块纸面，头图的宽度、正文起点和点击范围才会一起调整。例如纸面为 392 × 688，正文为 360 × 640，左右各留 16，上下各留 24，均按 CSS 像素计算。

```kotlin
import androidx.compose.ui.geometry.Rect
import dev.composeepub.engine.EpubReadingSession

suspend fun layoutWithMargins(book: EpubReadingSession, density: Float) =
    book.layoutPaper(360, 640, Rect(-16f, -24f, 376f, 664f), devicePixelRatio = density)
```

绘制时使用上例的 `inset`。命中测试先减去正文原点再除以密度，保留负坐标，以便命中左侧和顶部的出血图片。视口或边距变化时重新排版。原有 `layout` 和 `layoutWithStyle` 默认纸面与正文等大。

多看出血可能改变图片宽度、后文位置和分页。用 `page.data.images` 中的 `image.contentRect` 读取排版后的普通图片位置。整页调用 `paint.draw`，要替换图片时用 `withImageRenderer` 回调提供的矩形，无需再次扩展。单独绘制背景仍使用原盒子范围。详见[多看出血规则](多看扩展兼容性.md)和[独立宿主示例](../integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt#L280)。

### 注册宿主字体

```kotlin
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubFont
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubTextStyle

fun configureFonts(
    base: EpubFlux,
    regular: () -> ByteArray?,
    bold: () -> ByteArray?,
): EpubFlux = base.withFonts(listOf(
    EpubFont("Host Serif", readBytes = regular),
    EpubFont("Host Serif", weight = 700, readBytes = bold),
))

suspend fun layoutWithHostFont(book: EpubReadingSession) =
    book.layoutWithStyle(360, 480, EpubTextStyle(defaultFontFamilies = listOf("Host Serif", "serif")))
```

使用返回的引擎打开新会话。注册表替换此前的宿主字体集，原引擎及已打开的书不变。调用 `withFonts(emptyList())` 可清除宿主字体。自建界面可通过 `layoutWithStyle` 切换默认字族。使用现成组件时可将自带字体注册为默认族 `serif`。书内显式字体声明仍参与匹配。

桌面平台的 `monospace` 和多看 `DK-CODE` 沿用 Compose 的系统等宽字体选择。已匹配的同名书内字体优先。缺字时仍可使用后续字族。平台所用字体不同，换行位置可能不同。

同一字族允许多种字重和斜体，字重范围 1～1000，名称忽略大小写。同族、同字重、同样式只能注册一次。回调按需在排版线程执行，返回宿主有权使用的 TTF 或 OTF 字节，不可用时返回 `null`。回调应支持多会话并发读取，确保同一引擎内内容稳定，返回后不修改字节。文件内容变化时重新配置引擎。读入的资源摘要参与滚动恢复的布局指纹。`baseFontFamilies` 只反映 CSS 声明，实际字形可能来自回退字体。

### 控制图片来源、远程加载和缓存

使用 `engine.withImages(options)` 返回的新引擎打开书籍。配置同时用于自建界面和 Compose 阅读组件。再次调用会替换整套图片选项，`withFonts` 与 `withImages` 可以按任意顺序组合。原引擎和已经打开的书保持原配置。

```kotlin
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubImageSources
import dev.composeepub.engine.EpubRemoteMode

fun offlineEngine(base: EpubFlux) = base.withImages(
    EpubImageOptions(sources = EpubImageSources(remote = EpubRemoteMode.Disabled))
)
```

| 远程策略 | 读取磁盘缓存 | 缓存未命中时 |
| --- | --- | --- |
| `Disabled` | 否 | 保留缺图状态 |
| `CacheOnly` | 是 | 保留缺图状态，不请求、不写盘 |
| `Online`（默认） | 是 | 调用宿主加载器，未配置时使用平台传输 |

`allowArchive` 控制阅读时的包内图片和脚注图片，`allowInline` 控制 data URI 图片，默认均允许。图片来源设置不改变书架封面提取、字体读取或普通外链的处理方式。

```kotlin
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubImageCache
import dev.composeepub.engine.EpubImageLimits
import dev.composeepub.engine.EpubImageOptions
import dev.composeepub.engine.EpubImageSources
import dev.composeepub.engine.EpubRemoteImageRequest
import okio.Path

fun imageEngine(
    base: EpubFlux,
    directory: Path,
    fetch: suspend (EpubRemoteImageRequest) -> ByteArray?,
): EpubFlux = base.withImages(EpubImageOptions(
    cache = EpubImageCache(directory, maxBytes = 64L * 1024 * 1024, maxEntries = 100),
    limits = EpubImageLimits(maxImageBytes = 8 * 1024 * 1024, timeoutMillis = 5_000, maxRedirects = 2),
    sources = EpubImageSources(loadRemote = fetch),
))
```

- 远程原图按去除片段的 URL 缓存，保留查询参数。默认沿用平台工厂目录，容量 128 MiB、256 条，成功解码后落盘并按修改时间淘汰。请使用专用目录。任一缓存上限设为零会跳过读写，已有文件保留。
- 缓存命中时不调用 `fetch`。不同账号或不同授权范围应使用独立目录。需要每次请求前自行判断 URL 时，关闭磁盘缓存。自定义加载器收到 `request.url` 和 `request.limits`，需自行限制重定向及流式读取量。返回空值、抛出普通异常或超时后不会改走平台传输。请传播协程取消，避免阻塞式加载。
- 默认单张原图上限 20 MiB、超时 15 秒、最多 5 次重定向。默认传输在读取期间执行限制。自定义加载器返回后，引擎在解码前检查非空和字节上限。

### 自定义解码和采样

默认解码器可读取包内及 data URI 的独立 SVG 图片。根元素须声明 SVG 命名空间。宽高缺失时按 `viewBox` 比例推算，两者都缺失时按 300×150 默认视口适配。支持静态路径、矩形、椭圆、圆、线段、折线和多边形，以及常见填充、描边和分组变换。受管采样按目标尺寸绘制并计入像素预算。文字、渐变、外部引用和脚本等复杂内容不作完整渲染，无法绘制时沿用缺图占位和原文锚点。宿主自定义解码器仍拥有最终决定权。

仅修改缓存或联网策略时保留 `decoder = null`，继续使用各平台原来的实现。提供 `EpubImageDecoder` 后，宿主负责整套解码。回调可能并发执行，请勿修改或长期保留输入字节。

```kotlin
import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.engine.EpubImageDecoder

fun sampledImages(
    decodeOriginal: (ByteArray) -> ImageBitmap?,
    decodeAtWidth: (ByteArray, Int) -> ImageBitmap?,
) = EpubImageDecoder(
    decode = decodeOriginal,
    sample = decodeAtWidth,
    sampleFullPage = decodeAtWidth,
)
```

传入 `base.withImages(EpubImageOptions(decoder = sampledImages(decode, sample)))`。普通可采样正文图按 `object-fit` 计算裁剪前的位图宽度，乘设备倍率后向上取整，目标不超过原图宽度。比如 80 × 40 的图片放进 60 × 10 的框，一倍密度下 `contain` 请求 20 像素宽，`fill` 请求 60 像素宽。使用 `cover` 或 `none` 时，实际请求可能比内容框更宽，仍受解码预算限制。同批同源使用最大目标宽度。整页图按视口像素宽度请求，`sampleFullPage` 返回空值时尝试原图。无法可靠取得几何或不支持按框采样的页面沿用完整解码。

```kotlin
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.engine.EpubImageDecodePlan
import dev.composeepub.engine.EpubImageDecoder

fun plannedImages(
    decodeOriginal: (ByteArray) -> ImageBitmap?,
    probe: (ByteArray) -> IntSize?,
    decodeSized: (ByteArray, IntSize) -> ImageBitmap?,
) = EpubImageDecoder(
    decode = decodeOriginal,
    plan = { bytes, width ->
        probe(bytes)?.let { EpubImageDecodePlan.forTarget(it, width, decodeSized) }
    },
)
```

`probe` 只读图片尺寸，不分配像素。目标宽度为空时按原尺寸计算。`forTarget` 复用引擎取整与 RGBA 峰值估算，`decodeSized` 必须返回指定尺寸。受管路径优先使用计划，尺寸不符、计划无效或超预算时放弃该次解码。

`maxEncodedImageBytes` 默认 64 MiB，受管包内图与内嵌图分别计量。`maxEstimatedPixelBytes` 默认 128 MiB（已打包的 0.2.0-rc.1 为 64 MiB），仅约束受管计划解码的估算峰值。宿主显式指定的上限仍优先。远程图、整页图和未规划的直接解码仍需宿主控制像素分配。这些数值不能用作进程内存上限。

Android 内置解码器按 `inSampleSize` 估算中间位图，宽高向上取整。需要二次缩放时同时计入目标图，直接命中目标时只计一次。比如 3562 × 5362 的图片显示为 306 × 461 像素，按 8 倍采样预留 446 × 671 的中间图，峰值约 1.68 MiB。该值只计 RGBA 像素。自定义解码器未承诺原生采样，仍按完整原图和必要的缩放输出估算。

### 自建连续滚动界面

```kotlin
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubScrollSlice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

fun CoroutineScope.showContinuous(
    book: EpubReadingSession,
    display: (List<EpubScrollSlice>) -> Unit,
) = launch {
    book.scrolling.enabled = true
    book.scrolling.updates.collect { slices -> display(slices) }
}
```

在 `read` 的界面协程作用域内启动收集。首屏交付时长章可能仍在分页，持续更新列表并用章节和页下标共同标识切片。一次性读取可用 `book.scrolling.slices`。退出滚动界面时取消收集任务并设置 `enabled = false`。

本版按访问需要创建切片。列表控件可以先读取 `slices.size`，再用 `slices[index]` 取得可见项。避免每帧对整份列表执行 `map { it.data }`。同一批排版结果内，重复读取可以复用切片和当前页的 `data`。章节交付、窗口移动或导航会更新列表，宿主应以最新结果为准，不能靠对象身份判断是否需要重绘。配色、图集帧和高亮也会影响画面。

一次交付的列表保留当时的内容和顺序。长章追加页面时，旧末页可能补回行距。请从新列表取切片和高度，即使章节与页下标都没变。导航前的旧切片以及已经被替换的片段不能命中或提交位置。会话取消后，即使旧排版数据仍能取到矩形，页面的 `cfiAt` 和 `hitTest` 也会返回空值。退出 `read` 后释放这些引用。

- 用切片的 `extent` 设置高度，调用 `draw(scope)` 绘制。切片内的 `cfiAt(point)`、`openLinkAt(point)` 接收相对切片的 CSS 像素坐标。接近边缘时可用 `prepareChapter(index)` 预取邻章。
- 若 `book.scrolling.pendingRestore` 非空，按它的 `chapterIndex`、`pageIndex` 和 `offset` 定位。滚动完成后用 `restore.acknowledge(firstVisible, actualOffset)` 确认实际视口，避免列表边界钳制改变锚点。失败时重新读取最新切片和回位目标。
- 仅在用户主动滚动时调用 `firstVisible.stagePosition(offset)`，停止时调用 `book.scrolling.flush()`。离开 `read` 时会提交未通知的最后一次位置。需要保存页号和滚动偏移时使用下方的 `readWithLocation`。

### 保存和恢复完整阅读位置

按书保存 `EpubLocation`。它包含原文 `cfi` 和可选的 `pageHint`。旧记录只有字符串时可用 `EpubLocation(cfi)`。原先使用 `EpubPosition` 的宿主可按同名字段读取已有记录，保留原来的存储格式。

```kotlin
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubResumeRequest
import dev.composeepub.engine.readWithLocation

suspend fun resumeBook(
    engine: EpubFlux,
    request: EpubResumeRequest,
    save: (EpubLocation) -> Unit,
    display: suspend (EpubReadingSession) -> Unit,
) = engine.readWithLocation(request, save) { book ->
    book.scrolling.enabled = true
    book.layout(360, 480)
    display(book)
}
```

- 用 `EpubResumeRequest(file, saved, contentRevision)` 打开。版本由宿主从当前文件确定，例如文件摘要。版本缺失或不匹配时按 CFI 恢复。页号从零开始，只有目标页包含该 CFI 时才使用提示。
- 连续阅读在首次排版前启用滚动。同版同布局时可恢复切片内的 `scrollOffset`，单位为 CSS 像素。请原样保存 `layoutFingerprint`。长章分页完成前指纹可能为空，后续回调会补齐。指纹缺失或因字号、窗口等变化而不符时，按原文重新定位。
- `book.currentLocation`、`book.pageIndex` 和 `book.readingProgress` 分别提供位置、章内页号和全书进度（0 到 1）。尚未就绪时可为空。以保存回调为准，退出阅读作用域前会提交最后一次暂存的滚动位置。

### 可选的跨会话分页索引

现代颜色的边框简写可能改变正文可用宽高（v42）。浮动文字的行内渐变恢复绕排后，正文行数可能变化（v43）。当含 `currentColor` 或单个色标的渐变取代回退图片时，也可能改变绕排，`0.2.0-rc.1` 的布局指纹为 v44。支持极坐标渐变后，同样的回退场景会触发重排，指纹升至 v45。多看交互图支持全屏后，带作者尺寸的单图也可能改为整页，当时的指纹为 v46。

v47 修复了嵌套选择器。例如 `:is(:unknown), p { width: 155px }` 仍会设置段落宽度。`:has()` 不能嵌套，`div:has(span:has(img)), p` 整组无效。需要匹配内部有带图 span 的 div 时可写成 `div:has(span img)`。

布局指纹从 `0.2.0-rc.2` 的 v161 升至 `0.2.0-rc.3` 的 v225，`0.2.0-rc.4` 和 `0.2.0-rc.5` 沿用 v225。旧章节分页索引按需重建，连续滚动按原文 CFI 重新定位，不复用旧指纹下的像素偏移。分页模式保存的页号通常不带布局指纹。内容版本一致且该页仍包含目标 CFI 时，引擎可以用这个页号区分同一原文出现的多个页面。

默认只用内存。需要复用已完成章节的页界时，由宿主为分页索引指定应用私有目录，传入能随 EPUB 内容变化的版本。文件名相同并不能证明内容相同。以下示例在已有引擎上启用默认 64 MiB 预算。

```kotlin
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubPaginationCacheOptions
import dev.composeepub.engine.EpubResumeRequest
import dev.composeepub.engine.readWithLocation
import okio.Path

suspend fun reopen(
    engine: EpubFlux, cache: Path, file: Path, revision: String, saved: EpubLocation?,
) = engine.withPaginationCache(EpubPaginationCacheOptions(cache))
    .readWithLocation(EpubResumeRequest(file, saved, revision)) { book ->
        book.layout(360, 480)
        book.currentLocation
    }
```

- 配置返回新引擎，可与 `withFonts`、`withImages` 组合。建议在宿主中复用配置好的实例。传入 `maxBytes = 0` 停用磁盘读写，已有缓存不随之删除。`withBook` 同样接受 `contentRevision`。未提供、留空或只使用无版本的开书入口时，跳过磁盘复用。
- 目录内的 `chapter-pagination-v1` 由引擎维护。只写成功完成的章，保存页数、UTF-16 和 DOM 边界、页首 CFI 摘要及布局依赖摘要。正文、图片和阅读记录由宿主管理。损坏或过期的索引按未命中处理。
- 旧页数和页码用于安排目标批次。引擎仍从章首测量。长段落中的纯文字片段通过字体依赖、原文来源和实际行高检查后复用断点。表格、浮动、定位与避页组合沿用普通分页。首次可读页面和位置通知仍以当前排版为准。

### 迁移修订版书籍的位置

保留旧 EPUB，传入新旧版本路径以及按原记录顺序组织的位置。点位置使用原 CFI，范围输入使用同一章内的范围 CFI。

```kotlin
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubRevisionKind
import dev.composeepub.engine.EpubRevisionRecord
import dev.composeepub.engine.relocateEpubPositions
import okio.Path

suspend fun previewRevision(old: Path, revised: Path, progress: EpubLocation, bookmark: EpubLocation) =
    relocateEpubPositions(old, revised, listOf(
        EpubRevisionRecord(EpubRevisionKind.Progress, progress),
        EpubRevisionRecord(EpubRevisionKind.Bookmark, bookmark),
    ))
```

| 返回状态 | 建议处理 |
| --- | --- |
| `Verified` | 已核实原位置，使用返回的新版位置。 |
| `Relocated` | 章节或文字位置改变，已按原文和上下文定位。 |
| `Approximate` | 只用于进度，显示近似标识。 |
| `Pending` | 证据不足或 CFI 无效，保留 `original` 供人工确认。 |

笔记使用 `EpubRevisionKind.Note`。范围起点在 `location`，终点在 `endCfi`，两端仍在同章时还提供 `rangeCfi`。若新版分章把范围拆开，需要保留两个端点。函数只返回建议，宿主自行决定是否写回。请勿沿用旧版页码提示。读取失败和协程取消会传给调用方。迁移会读取新版原文，长书建议一次提交整批记录，避免反复扫描。

### 从原文命中创建高亮

```kotlin
import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.EpubPageView
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubSourceRange

fun selectUntil(
    book: EpubReadingSession,
    page: EpubPageView,
    start: Offset,
    endExclusive: Offset,
): EpubSourceRange? {
    val from = page.hitTest(start)?.cfi ?: return null
    val until = page.hitTest(endExclusive)?.cfi ?: return null
    return book.sourceRange(from, until)
}
```

用 `page.boundsForRange(range)` 获取高亮矩形。区间包含起点，终点应取首个未选中的位置。可以跨页，跨章需分段。空区间、反向或无效端点返回 `null`。按书保存 `range.cfi`，重新打开时先定位并排版目标章，再用 `book.resolveRange(cfi)` 恢复。可对当前页、有效切片或回调内的预览页取框，重排后重新获取。

滚动切片同样提供 `hitTest` 和 `boundsForRange`。处理邻章时将 `slice.chapterIndex` 传给 `sourceRange` 或 `resolveRange`。矩形与命中均相对正文页或切片左上角，以 CSS 像素计。`hit.offset` 是章内排版原文的 UTF-16 偏移，可用于同次排版的 `boundsForRange(start, end)`。`hit.nodeOffset` 是 DOM 节点内的 UTF-16 偏移，图片等元素没有此值。

### 在 Compose 组件中控制目录、搜索和滚动

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.EpubReaderOptions
import dev.composeepub.compose.rememberEpubReaderState
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubReadingSession

@Composable
fun ControlledReader(
    engine: EpubFlux,
    request: EpubReadingRequest,
    save: (String) -> Unit,
    openMenu: (EpubReadingSession) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    val result = rememberEpubReaderState(engine, request, save) ?: return
    val state = result.getOrNull()
    if (state == null) showError(checkNotNull(result.exceptionOrNull()))
    else EpubReader(state,
        options = EpubReaderOptions(fontSize = 18f, continuousScroll = true),
        onOpenMenu = { openMenu(state.book) },
    )
}
```

`state.book` 与组件共用会话，宿主用它访问目录和搜索。组件负责测量、排版和滚动位置。默认使用左右覆盖翻页，传入 `EpubReaderOptions(continuousScroll = true)` 可切换至连续滚动。不要同时手动排版或上报视口。组件沿用字号 12～32、行高倍率 1.2～3、段距 0～40 的范围。自建界面可以使用 `EpubTextStyle` 另外指定字体和对齐方式。

### 用宿主按键或手势控制翻页

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubPageTurnController
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.rememberEpubPageTurn
import dev.composeepub.compose.rememberEpubReaderStateWithLocation
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubResumeRequest

@Composable
fun ReaderWithControls(
    engine: EpubFlux,
    request: EpubResumeRequest,
    save: (EpubLocation) -> Unit,
    controls: @Composable (EpubPageTurnController) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    val result = rememberEpubReaderStateWithLocation(engine, request, save) ?: return
    val state = result.getOrNull()
    if (state == null) {
        showError(checkNotNull(result.exceptionOrNull()))
        return
    }
    val turn = rememberEpubPageTurn(state)
    EpubReader(turn)
    controls(turn)
}
```

将按钮或键盘事件绑定到 `turn.previous()` 和 `turn.next()`。返回值表示组件是否接收输入，最终页号以会话为准。控制器与正文手势共享动画和队列。仅使用 CFI 时也可将 `rememberEpubReaderState` 返回的状态传给 `rememberEpubPageTurn`。

自定义拖动时先调用 `startDrag()`，移动时调用 `dragBy(delta)`，松手时调用 `endDrag(commit)`。`delta` 为位移增量除以组件宽度，向左为负。传 `endDrag(false)` 回弹，`reset()` 立即取消动画与队列。可读取 `offset`、`waiting` 和 `error`。每个控制器只绑定一个阅读组件。组件禁用、进入连续滚动或离开组合后不接收翻页输入。

跨章目标尚未排好时，`waiting` 立即变为 `true`，组件持续等待 250 毫秒后才显示提示。`offset` 反映纸面实际位移，等待时最多露出 8% 页宽。松手按手指实际拖动距离和速度判断，目标就绪后从已显示的位置继续翻页。回翻要等上一章的真实末页，取消不会提交阅读位置。

分页模式按完整画布的物理像素估算每层 RGBA 字节数。三层合计不超过章节软预算一半时，可保留当前页和前后邻页。其余情况下只保留当前页与翻页方向的一个邻页，另一侧仅预备文字着色。默认章节软预算为 64 MiB，当前翻页窗口的图层另计最多 32 MiB。超出的部分、尚未释放的旧纸面和受管编码图片仍会压缩预排额度。图层按像素尺寸估算，实际进程内存还包括平台图形资源和解码期间的临时分配。

### 只读取书架信息

在创建引擎之前即可调用。函数会在后台解析归档并自动关闭，返回值可以独立保存。

```kotlin
import dev.composeepub.engine.EpubMetadata
import dev.composeepub.engine.readEpubMetadata
import okio.Path

suspend fun inspect(file: Path): EpubMetadata =
    readEpubMetadata(file, includeCover = true)
```

批量扫描时可以省略 `includeCover`，避免为每本书保留封面原始字节。`coverBytes` 在未请求、无封面、不可读或超限时为 `null`。宿主负责按需解码。已开书时直接读取 `session.metadata`，它包含书名、作者、语言、章节、目录、封面路径和资源统计，不加载封面字节。

`EpubMetadata` 还提供出版社 `publisher`、出版日期 `publicationDate`、简介 `description` 和主标识符 `identifier`。缺省值均为空字符串，日期保留原书格式。

### 检查 EPUB 可读性

```kotlin
import dev.composeepub.engine.inspectEpub
import okio.Path

suspend fun checkBook(file: Path) {
    val report = inspectEpub(file, checkChapters = true)
    println("${report.level}，已检查 ${report.checkedChapters} 章")
    for (issue in report.issues) println("${issue.code} ${issue.path} ${issue.message}")
}
```

默认检查包结构、目录和清单引用。开启 `checkChapters` 后逐章解析正文和关联样式，读完即释放当前章的引用。两种检查都不逐一解码图片或字体。完整条目读取时使用可用的中央目录 CRC，仅读取图片头时不校验整张图片。缺少显式封面时可能扫描正文寻找首图。

| 等级 | 含义 |
|---|---|
| L0 | 检查范围内未发现损坏，允许存在字体混淆提示 |
| L1 | 引用已恢复或存在轻微格式问题 |
| L2 | 部分资源、章节或目录不可用 |
| L3 | 已恢复书籍结构，或深度检查发现超过半数章节无法读取 |
| L4 | 无法打开、内容受保护或深度检查发现所有章节均不可读 |

`E_ARCHIVE` 和 `E_PACKAGE` 分别表示归档和包结构失败。`E_ZIP_CRC`、`E_ZIP_LOCAL_HEADER`、`E_ZIP_ENTRY` 指向损坏条目。`E_EPUB_ENCRYPTED` 表示不支持的内容保护，`I_FONT_OBFUSCATED` 表示已识别的字体混淆。书脊保留原槽位，首次打开未指定位置时跳过前置读取失败的章节。指定位置或显式导航失败时不会自动跳到其他章。

本地文件和流式复制不再设置 512 MiB 整书上限，仍需足够的存储空间。单章解压后最多 16 MiB，普通资源 32 MiB，元数据 XML 2 MiB。长章节分块填充输入数组，解析时仍需容纳整章文本与 DOM。

### 使用完整会话嵌入阅读组件

以下函数可以放在宿主的 `commonMain` 中。菜单和进度由宿主接收，用户切换文件或离开组合时自动关闭会话。

```kotlin
import androidx.compose.runtime.Composable
import dev.composeepub.compose.EpubReader
import dev.composeepub.compose.rememberEpubSession
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubPosition
import okio.Path

@Composable
fun BookScreen(
    engine: EpubFlux,
    file: Path,
    progress: EpubPosition?,
    save: (EpubPosition) -> Unit,
    showError: @Composable (Throwable) -> Unit,
) {
    val result = rememberEpubSession(engine, file, progress, onPositionChanged = save)
        ?: return // 这里可以显示宿主的加载界面
    val session = result.getOrNull()
    if (session != null) EpubReader(session)
    else showError(checkNotNull(result.exceptionOrNull()))
}
```

`EpubReader` 接受 `modifier`、`preferences`、翻页控制器、交互开关及 `onOpenMenu` 回调。宿主可以用 `session.toc` 获取目录，调用 `jumpToTocEntry` 导航。Android 音量键翻页需要宿主实现可选的 `ReaderVolumeKeyHost`。

### 使用完整会话自行显示页面

```kotlin
import dev.composeepub.engine.EpubFlux
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReaderStyle
import okio.Path

suspend fun readNext(engine: EpubFlux, file: Path, saved: EpubPosition?): EpubPosition? =
    engine.withBook(file, initialPosition = saved) { session ->
        val page = session.layout(width = 360, height = 480, style = EpubReaderStyle(fontSize = 18f))
        println("本页有 ${page.lines.size} 行正文")
        if (session.turnPage(forward = true)) println(session.currentChapterPageNumber)
        session.currentPosition
    }
```

- `layout` 接收扣除边距后的 CSS 像素尺寸并等待当前页。改变尺寸或样式后再次调用时，按原文锚点重排。可使用 `currentPage` 读取当前页，或在 Compose 的 `DrawScope` 中调用 `dev.composeepub.engine` 包的 `drawEpubPage(page)`。使用相同的正文区坐标调用 `session.hitTestCurrentPage(offset)`，需先逆转宿主设置的缩放和平移。
- `turnPage` 按前后顺序调用，到达边界时返回 `false`。调用 `jumpToChapter`、`jumpToTocEntry` 或 `jumpToCfi` 后，用 `awaitPage()` 等待结果。严格跳转失败会抛出 `IllegalStateException`，保留已提交的页面和位置。下一次翻页或重排可直接继续。导航被替换时请向上传递协程取消。
- 在同一界面线程使用会话。保持 `withBook` 作用域存活，退出或取消时会停止分页并释放字体、图片和归档。宿主可保存 `EpubPosition.cfi`，或以 `EpubPosition(cfi)` 恢复。只有传入匹配的 `contentRevision` 时才使用已保存的页码提示。
- 需要直接读取章节或资源时，可直接使用 `EpubBook.open`，在后台线程执行并用 `finally` 关闭。部分底层类型沿用原有 `dev.composeepub.demo.*` 包名，它们已经随库分发。

### 处理书内链接和脚注

使用 `EpubReader` 时组件已经处理这些手势。自建界面在点击时传入绘制过的页面和正文区 CSS 像素坐标。每个点击使用独立的界面协程，以便新点击取消旧请求。

```kotlin
import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.EpubFootnotePopup
import dev.composeepub.engine.EpubLinkResult
import dev.composeepub.engine.EpubPage
import dev.composeepub.engine.EpubSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

fun CoroutineScope.observeNotes(session: EpubSession, display: (EpubFootnotePopup?) -> Unit) =
    launch { session.links.footnote.collect { display(it) } }

suspend fun onPageTap(session: EpubSession, page: EpubPage, point: Offset): Boolean =
    when (session.links.openAt(point, page)) {
        EpubLinkResult.Unhandled -> false
        EpubLinkResult.Navigated, EpubLinkResult.Footnote, EpubLinkResult.Unavailable -> true
    }

fun onNoteClosed(session: EpubSession) = session.links.dismissFootnote()
```

- 在 `withBook` 的接收作用域中调用一次 `observeNotes`，或在自建 Compose 界面中收集 `session.links.footnote`。空值表示关闭。非空时用 `label`、`isEndnote`、`styledText` 或纯文本 `text` 展示。图片按原书顺序保留位置，先显示文字，后续快照逐张更新。图片的 `loading` 为假且 `bitmap` 为空表示该图不可用。
- `label` 保留原注号，`text` 按当前日夜条件应用 `text-transform`。生成的注释整段转换，链接注释按目标章节各片段的样式转换。直接注释无可用生成内容时，先尝试引用处的可见文字，剥离注号后没有正文才使用属性中的注文。弹窗只沿用作者的字体、字号和文字颜色，背景与行高由宿主控制。
- 普通正文、外链及无法解析到书内文档的点击返回 `Unhandled`，宿主可继续判断菜单或翻页手势。引擎不会自动打开外链。`Navigated` 表示已交付目标页，重新读取 `session.currentPage`。沿用目录导航规则，可读章节缺少指定锚点时回到章首。目标章节加载失败沿用 `awaitPage` 的异常语义。
- `Footnote` 表示已打开脚注或尾注，不移动原位置。`Unavailable` 表示页面已失效、正在导航或注释无法显示，应忽略此次点击。连续滚动使用 `session.setReadingLayoutMode(EpubLayoutMode.ContinuousScroll)`，绘制 `session.scrollPages` 中的 `slice.segment.content`，点击时调用 `session.links.openAt(point, slice)`，坐标相对该切片。
- 点击关闭按钮时调用 `dismissFootnote()`，可重复调用。新点击、换页、重排、导航、退出或取消会话都会撤销旧脚注并归还资源。不要跨弹窗缓存样式文字或位图。被替换的脚注准备任务会收到协程取消。已打开的弹窗由会话管理，点击协程返回后仍可显示。

### 使用完整会话搜索全文并定位

在已经排版的会话中调用。搜索逐章提供累计结果，宿主可以用新快照替换上一批。下例使用第一个结果，实际应用可将定位部分放在用户选择结果时执行。

```kotlin
import dev.composeepub.engine.EpubPage
import dev.composeepub.engine.EpubSearch
import dev.composeepub.engine.EpubSearchHit
import dev.composeepub.engine.EpubSession
import dev.composeepub.engine.jumpToCfi

suspend fun findFirst(session: EpubSession, query: String): EpubPage? {
    var first: EpubSearchHit? = null
    EpubSearch(session).scan(query) { first = it.results.firstOrNull() }
    val hit = first ?: return null
    val cfi = session.resolveSearchHit(hit) ?: return null
    session.jumpToCfi(cfi)
    return session.awaitPage()
}
```

搜索偏移仅用于排序和展示。定位前需重新验证命中的原文来源，隐藏或无法映射的命中可能返回 `null`。发起新搜索、翻页或关闭阅读页时，宿主应取消仍在等待的旧搜索与定位任务。

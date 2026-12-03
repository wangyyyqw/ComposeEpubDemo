package dev.composeepub.demo.css

sealed interface StyledNode

data class StyledElement(
    val tag: String,
    val attributes: Map<String, String>,
    val style: CssStyle,
    val children: List<StyledNode>,
    /** 从章节根节点起算的原始子节点下标，根节点路径为空，生成元素路径为 null。 */
    val sourcePath: List<Int>? = null,
    val source: StyledElementSource = StyledElementSource.Document,
) : StyledNode

data class StyledText(val text: String, val sourcePath: List<Int>? = null) : StyledNode

/** 伪元素子树没有 EPUB 原文位置，遍历原文节点和 UTF-16 偏移时应略过整棵子树。 */
enum class StyledElementSource { Document, Before, After }

data class CssStyle(
    val display: CssDisplay = CssDisplay.Inline,
    val color: UInt? = null,
    val backgroundColor: UInt? = null,
    val fontSize: Float = DEFAULT_FONT_SIZE,
    val fontWeight: Int = 400,
    val italic: Boolean = false,
    val lineHeight: Float? = fontSize * DEFAULT_LINE_HEIGHT,
    val fontFamilies: List<String> = emptyList(),
    val letterSpacing: Float = 0f,
    val textIndent: Float = 0f,
    val textAlign: CssTextAlign = CssTextAlign.Start,
    val direction: CssDirection = CssDirection.Ltr,
    val whiteSpace: CssWhiteSpace = CssWhiteSpace.Normal,
    val margin: CssInsets = CssInsets(),
    val padding: CssInsets = CssInsets(),
    val width: CssLength? = null,
    val height: CssLength? = null,
    val breakBefore: Boolean = false,
    val breakAfter: Boolean = false,
    val writingMode: CssWritingMode = CssWritingMode.HorizontalTb,
    /** 包含块行内尺寸已知后，可用 resolve 解析百分比缩进。 */
    val textIndentLength: CssLength = CssLength(textIndent),
)

enum class CssDisplay { Inline, Block, None, InlineBlock, ListItem, Table, Flex }

enum class CssTextAlign { Start, End, Left, Right, Center, Justify }

enum class CssDirection { Ltr, Rtl }

enum class CssWhiteSpace { Normal, Pre, PreWrap, PreLine, NoWrap }

enum class CssWritingMode { HorizontalTb, VerticalRl, VerticalLr }

enum class CssLengthUnit { Px, Percent }

data class CssLength(val value: Float, val unit: CssLengthUnit = CssLengthUnit.Px) {
    fun resolve(reference: Float): Float = when (unit) {
        CssLengthUnit.Px -> value
        CssLengthUnit.Percent -> value / 100f * reference
    }
}

data class CssInsets(
    val top: CssLength = CssLength(0f),
    val right: CssLength = CssLength(0f),
    val bottom: CssLength = CssLength(0f),
    val left: CssLength = CssLength(0f),
)

internal const val DEFAULT_FONT_SIZE = 18f
internal const val DEFAULT_LINE_HEIGHT = 1.6f

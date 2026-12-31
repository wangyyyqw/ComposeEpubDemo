package dev.composeepub.demo.layout

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** 整段共用布局时允许相邻行合并绘制。独绘行须回指源布局，保留文字、起点和基线。 */
internal fun ReaderPage.assertPaintGeometry(line: ReaderLine) {
    val shared = textSlices.firstOrNull { it.layout === line.textLayout && it.origin == line.layoutOrigin }
    if (shared != null) return
    val local = assertNotNull(textSlices.singleOrNull {
        it.sourceLayout === line.textLayout && abs(it.origin.y + it.layout.firstBaseline - line.baseline) < .01f
    }, "找不到独绘行，原文范围 ${line.firstOffset} 至 ${line.endOffset}")
    val end = line.layoutEnd - if (line.hardBreak) 1 else 0
    assertEquals(1, local.layout.lineCount)
    assertEquals(line.textLayout.layoutInput.text.subSequence(line.layoutStart, end), local.layout.layoutInput.text)
    assertEquals(line.rect.left, local.origin.x, .01f)
    assertEquals(line.baseline, local.layout.firstBaseline + local.origin.y, .01f)
}

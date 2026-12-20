package dev.composeepub.demo.ui

import kotlin.test.Test

class ReaderFootnoteOverlineWordPaintTest {
    @Test
    fun `英文词在分页和滚动弹窗中均忽略上划线`() {
        for (scroll in listOf(false, true)) checkNoteDecoration(
            "93b6d577718120846c8cef83b2e2f8ac7d11b16687bd75f86c7fde0ac65ccf39",
            "甲alpha overline 甲beta", scroll,
            "COMPOSE_EPUB_FOOTNOTE_OVERLINE_LOWERCASE_INPUT",
        )
    }

    @Test
    fun `中文词在分页和滚动弹窗中均忽略上划线`() {
        for (scroll in listOf(false, true)) checkNoteDecoration(
            "23a070aad0b44daf79635af157fc3a350b995aef45b21cacb3f7338518fac6fb",
            "甲alpha 中文上划线 甲beta", scroll,
            "COMPOSE_EPUB_FOOTNOTE_OVERLINE_CJK_INPUT",
        )
    }
}

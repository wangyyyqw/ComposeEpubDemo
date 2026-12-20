package dev.composeepub.demo.ui

import kotlin.test.Test

class ReaderFootnoteOverlineMultilinePaintTest {
    @Test
    fun `长段英文在分页和滚动弹窗中均忽略上划线`() {
        for (scroll in listOf(false, true)) checkNoteDecoration(
            "a095c4b18893a56e3cd9e36fa0d8882a333efd75d0503dddf685377debd1ab7a",
            "甲alpha ${"overline".repeat(12)} 甲beta", scroll,
            "COMPOSE_EPUB_FOOTNOTE_OVERLINE_MULTILINE_LOWERCASE_INPUT",
        )
    }

    @Test
    fun `长段中文在分页和滚动弹窗中均忽略上划线`() {
        for (scroll in listOf(false, true)) checkNoteDecoration(
            "4ef50e0ade4bee725bbf41086d4dc74883ff39dcf7599b657dedcd640001fb71",
            "甲alpha ${"中文上划线".repeat(12)} 甲beta", scroll,
            "COMPOSE_EPUB_FOOTNOTE_OVERLINE_MULTILINE_CJK_INPUT",
        )
    }

    @Test
    fun `长段同段多个标记在分页和滚动弹窗中均忽略上划线`() {
        for (scroll in listOf(false, true)) checkNoteDecoration(
            "1c8ae71b9a17cdb922c0dd07cc0b73ebd2fc1c5b9fa5d62fd038bec58a8f86af",
            "甲alpha ${"overline".repeat(8)} 甲beta ${"中文上划线".repeat(6)} 甲tail", scroll,
            "COMPOSE_EPUB_FOOTNOTE_OVERLINE_MULTILINE_MULTIPLE_INPUT",
        )
    }
}

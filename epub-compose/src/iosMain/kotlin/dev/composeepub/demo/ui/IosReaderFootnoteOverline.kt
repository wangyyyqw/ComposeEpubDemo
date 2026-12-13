package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextLayoutResult

/** 本阶段验收目标为mac；未取得对应原生字体指标的平台继续原消费。 */
internal actual fun readerFootnoteOverlines(layout: TextLayoutResult): List<ReaderFootnoteOverline> = emptyList()

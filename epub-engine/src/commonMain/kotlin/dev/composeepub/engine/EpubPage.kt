package dev.composeepub.engine

import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.navigation.ReaderNavigationTarget

typealias EpubReaderStyle = dev.composeepub.demo.css.CssReaderStyle
typealias EpubPage = dev.composeepub.demo.layout.ReaderPage
typealias EpubPageHit = dev.composeepub.demo.position.ReaderPageHit
typealias EpubPageHint = dev.composeepub.demo.position.ReaderPageHint
typealias EpubSearch = dev.composeepub.demo.search.ReaderSearch
typealias EpubSearchHit = dev.composeepub.demo.search.ReaderSearchHit
typealias EpubSearchProgress = dev.composeepub.demo.search.ReaderSearchProgress

/** 使用正文区域的 CSS 像素坐标绘制原书页面，画布变换与外层纸色由宿主设置。 */
fun DrawScope.drawEpubPage(page: EpubPage) = drawReaderPage(page)

/** 严格跳转到原文位置。随后调用 awaitPage 等待结果，无法定位时保留原页并报告失败。 */
fun EpubSession.jumpToCfi(cfi: String) = navigate(ReaderNavigationTarget.Cfi(cfi))

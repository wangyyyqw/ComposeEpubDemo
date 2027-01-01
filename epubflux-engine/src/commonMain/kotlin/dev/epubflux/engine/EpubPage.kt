package dev.epubflux.engine

import androidx.compose.ui.graphics.drawscope.DrawScope
import dev.epubflux.layout.drawReaderPage
import dev.epubflux.navigation.ReaderNavigationTarget

typealias EpubReaderStyle = dev.epubflux.css.CssReaderStyle
typealias EpubPage = dev.epubflux.layout.ReaderPage
typealias EpubPageHit = dev.epubflux.position.ReaderPageHit
typealias EpubPageHint = dev.epubflux.position.ReaderPageHint
typealias EpubSearch = dev.epubflux.search.ReaderSearch
typealias EpubSearchHit = dev.epubflux.search.ReaderSearchHit
typealias EpubSearchProgress = dev.epubflux.search.ReaderSearchProgress

/** 使用正文区域的 CSS 像素坐标绘制原书页面，画布变换与外层纸色由宿主设置。 */
fun DrawScope.drawEpubPage(page: EpubPage) = drawReaderPage(page)

/** 严格跳转到原文位置。随后调用 awaitPage 等待结果，无法定位时保留原页并报告失败。 */
fun EpubSession.jumpToCfi(cfi: String) = navigate(ReaderNavigationTarget.Cfi(cfi))

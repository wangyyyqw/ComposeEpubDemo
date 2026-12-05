package dev.composeepub.demo.ui

import dev.composeepub.demo.epub.EpubTocEntry
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderMenuStateTest {
    private val entries = listOf(EpubTocEntry("卷", null, listOf(
        EpubTocEntry("章", null, listOf(EpubTocEntry("节", null))), EpubTocEntry("章二", null),
    )), EpubTocEntry("卷二", null))

    @Test
    fun `目录逐层展开全部开收并定位隐藏当前行且返回只关一层`() {
        val menu = ReaderMenuState(entries)
        assertFalse(menu.back())
        menu.open()
        menu.showContents(listOf(0, 0, 0))
        assertEquals(ReaderMenuLayer.Contents, menu.layer)
        assertEquals(listOf(listOf(0), listOf(0, 0), listOf(0, 0, 0), listOf(0, 1), listOf(1)), menu.visibleRows.map { it.path })
        menu.collapseAll()
        assertEquals(2, menu.visibleRows.size)
        val version = menu.locateVersion
        menu.locate(listOf(0, 0, 0))
        assertEquals(version + 1, menu.locateVersion)
        assertEquals(5, menu.visibleRows.size)
        menu.toggle(listOf(0, 0))
        assertEquals(4, menu.visibleRows.size)
        menu.expandAll()
        assertEquals(5, menu.visibleRows.size)
        assertTrue(menu.back())
        assertEquals(ReaderMenuLayer.Menu, menu.layer)
        assertTrue(menu.back())
        assertEquals(ReaderMenuLayer.Reading, menu.layer)
        assertFalse(menu.back())
    }

    @Test
    fun `滑杆只在松手提交一次且非法产品比例不会导航`() {
        val menu = ReaderMenuState(entries)
        val seeks = mutableListOf<Double>()
        menu.previewSeek(0.2)
        menu.previewSeek(0.6)
        assertTrue(seeks.isEmpty())
        menu.finishSeek(0.1, seeks::add)
        menu.finishSeek(0.1, seeks::add)
        assertEquals(listOf(0.6), seeks)
        for (invalid in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, -0.1, 1.1)) {
            menu.previewSeek(0.8)
            menu.finishSeek(invalid, seeks::add)
        }
        assertEquals(listOf(0.6), seeks)
        menu.previewSeek(0.4)
        menu.back()
        menu.finishSeek(0.1, seeks::add)
        assertEquals(listOf(0.6), seeks)
    }

    @Test
    fun `导航成功关闭菜单失败保留可重试目录取消不伪装成功`() {
        val menu = ReaderMenuState(entries)
        val target = ReaderNavigationTarget.Chapter(2)
        menu.showContents(null)
        menu.beginNavigation()
        menu.settleNavigation(ReaderNavigationState.Loading(target))
        assertTrue(menu.navigationPending)
        menu.settleNavigation(ReaderNavigationState.Failed(target))
        assertFalse(menu.navigationPending)
        assertEquals(ReaderMenuLayer.Contents, menu.layer)
        menu.beginNavigation()
        menu.cancelPendingNavigation()
        menu.settleNavigation(ReaderNavigationState.Idle)
        assertEquals(ReaderMenuLayer.Contents, menu.layer)
        menu.beginNavigation()
        menu.settleNavigation(ReaderNavigationState.Idle)
        assertEquals(ReaderMenuLayer.Reading, menu.layer)
    }

    @Test
    fun `排版返回菜单再返回正文且不提交滑杆或改变目录展开`() {
        val menu = ReaderMenuState(entries)
        menu.showContents(listOf(0, 0, 0))
        val expanded = menu.expanded
        menu.back()
        menu.previewSeek(0.8)
        menu.showSettings()
        assertEquals(ReaderMenuLayer.Settings, menu.layer)
        assertFalse(menu.navigationPending)
        val seeks = mutableListOf<Double>()
        menu.finishSeek(0.1, seeks::add)
        assertTrue(seeks.isEmpty())
        assertEquals(expanded, menu.expanded)
        assertTrue(menu.back())
        assertEquals(ReaderMenuLayer.Menu, menu.layer)
        assertTrue(menu.back())
        assertEquals(ReaderMenuLayer.Reading, menu.layer)
        assertFalse(menu.back())
    }

    @Test
    fun `书签返回逐层关闭且失败留在书签成功跳转才回正文`() {
        val menu = ReaderMenuState(entries)
        menu.previewSeek(0.8)
        menu.showBookmarks()
        assertEquals(null, menu.seekPreview)
        val target = ReaderNavigationTarget.Cfi("epubcfi(/6/2!/4/2/1:2)")
        menu.beginNavigation()
        menu.settleNavigation(ReaderNavigationState.Loading(target))
        assertEquals(ReaderMenuLayer.Bookmarks, menu.layer)
        menu.settleNavigation(ReaderNavigationState.Failed(target))
        assertEquals(ReaderMenuLayer.Bookmarks, menu.layer)
        assertTrue(menu.back())
        assertEquals(ReaderMenuLayer.Menu, menu.layer)
        assertTrue(menu.back())
        assertEquals(ReaderMenuLayer.Reading, menu.layer)
        assertFalse(menu.back())
        menu.showBookmarks()
        menu.beginNavigation()
        menu.settleNavigation(ReaderNavigationState.Idle)
        assertEquals(ReaderMenuLayer.Reading, menu.layer)
    }

    @Test
    fun `中央菜单区保留左右各百分之二十四翻页区`() {
        assertEquals(ReaderTapRegion.Previous, readerTapRegion(0f))
        assertEquals(ReaderTapRegion.Previous, readerTapRegion(0.239f))
        assertEquals(ReaderTapRegion.Menu, readerTapRegion(0.24f))
        assertEquals(ReaderTapRegion.Menu, readerTapRegion(0.5f))
        assertEquals(ReaderTapRegion.Menu, readerTapRegion(0.76f))
        assertEquals(ReaderTapRegion.Next, readerTapRegion(0.761f))
        assertEquals(ReaderTapRegion.Next, readerTapRegion(1f))
    }

    @Test
    fun `全屏下一页把中心九宫格留作菜单且其他格向前翻页`() {
        assertEquals(ReaderTapRegion.Menu, readerTapRegion(0.5f, 0.5f, fullScreenNext = true))
        assertEquals(ReaderTapRegion.Next, readerTapRegion(0.5f, 0.2f, fullScreenNext = true))
        assertEquals(ReaderTapRegion.Next, readerTapRegion(0.2f, 0.5f, fullScreenNext = true))
        assertEquals(ReaderTapRegion.Next, readerTapRegion(0.8f, 0.8f, fullScreenNext = true))
        assertEquals(ReaderTapRegion.Menu, readerTapRegion(0.5f, 0.5f, fullScreenNext = false))
        assertEquals(ReaderTapRegion.Previous, readerTapRegion(0.1f, 0.5f, fullScreenNext = false))
    }
}

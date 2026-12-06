package dev.composeepub.demo.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ReaderTapZonesTest {
    @Test
    fun `默认与全屏预设符合逐行冻结映射`() {
        assertEquals(listOf(
            ReaderTapAction.PreviousPage, ReaderTapAction.PreviousPage, ReaderTapAction.NextPage,
            ReaderTapAction.PreviousPage, ReaderTapAction.Menu, ReaderTapAction.NextPage,
            ReaderTapAction.PreviousPage, ReaderTapAction.NextPage, ReaderTapAction.NextPage,
        ), ReaderTapZones.Defaults.actions)
        assertEquals(false, ReaderTapZones.Defaults.isFullScreenNext)
        assertEquals(true, ReaderTapZones.FullScreenNext.isFullScreenNext)
        assertEquals(ReaderTapAction.Menu, ReaderTapZones.FullScreenNext.actionAt(4))
        assertEquals(8, ReaderTapZones.FullScreenNext.actions.count { it == ReaderTapAction.NextPage })
        assertEquals(listOf(
            ReaderTapAction.PreviousPage, ReaderTapAction.Menu, ReaderTapAction.NextPage,
            ReaderTapAction.PreviousPage, ReaderTapAction.Menu, ReaderTapAction.NextPage,
            ReaderTapAction.PreviousPage, ReaderTapAction.Menu, ReaderTapAction.NextPage,
        ), ReaderTapZones.legacyFallback(false).actions)
    }

    @Test
    fun `坐标按整纸三等分并夹取到九个row-major格`() {
        val zones = ReaderTapZones(List(9) { index ->
            ReaderTapAction.entries[index % ReaderTapAction.entries.size]
        })
        assertEquals(zones.actionAt(0), zones.actionAt(0f, 0f))
        assertEquals(zones.actionAt(1), zones.actionAt(.34f, .1f))
        assertEquals(zones.actionAt(4), zones.actionAt(.5f, .5f))
        assertEquals(zones.actionAt(8), zones.actionAt(1f, 1f))
        assertEquals(zones.actionAt(0), zones.actionAt(-.1f, -.1f))
        assertEquals(zones.actionAt(8), zones.actionAt(1.2f, 1.2f))
    }

    @Test
    fun `格动作按上一下一菜单无动作顺序循环`() {
        var zones = ReaderTapZones(List(9) { ReaderTapAction.PreviousPage })
        val expected = listOf(
            ReaderTapAction.NextPage, ReaderTapAction.Menu, ReaderTapAction.None, ReaderTapAction.PreviousPage,
        )
        for (action in expected) {
            zones = zones.cycleAction(0)
            assertEquals(action, zones.actionAt(0))
        }
    }

    @Test
    fun `全屏开关在默认与全屏预设间切换并覆盖已编辑地图`() {
        val custom = ReaderTapZones(List(9) { ReaderTapAction.None })
        val preferences = ReaderPreferences(tapZones = custom).withFullScreenTapNext(true)
        assertEquals(ReaderTapZones.FullScreenNext, preferences.tapZones)
        assertEquals(ReaderTapZones.Defaults, preferences.withFullScreenTapNext(false).tapZones)
    }

    @Test
    fun `全屏开关状态跟随显式地图并保留旧配置布尔值`() {
        val fullScreen = ReaderPreferences(fullScreenTapNext = false, tapZones = ReaderTapZones.FullScreenNext)
        assertEquals(true, fullScreen.isFullScreenTapNext)

        val custom = fullScreen.withTapZones(ReaderTapZones.FullScreenNext.cycleAction(0))
        assertEquals(false, custom.isFullScreenTapNext)
        assertEquals(false, custom.fullScreenTapNext)

        val defaultMap = ReaderPreferences(fullScreenTapNext = true, tapZones = ReaderTapZones.Defaults)
        assertEquals(false, defaultMap.isFullScreenTapNext)
        assertEquals(true, ReaderPreferences(fullScreenTapNext = true, tapZones = null).isFullScreenTapNext)
    }
}

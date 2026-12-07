package dev.composeepub.demo.ui

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM

class ReaderPreferencesTest {
    @Test
    fun `未保存时使用参考图默认值且不创建文件`() = withDirectory { directory ->
        val snapshot = ReaderPreferencesStore(directory / "new").load()
        assertEquals(ReaderPreferences(20f, 1.6f, ReaderContentMargins(10f, 8f, 10f, 8f)), snapshot.preferences)
        assertEquals(PageTurnMode.Cover, snapshot.preferences.pageTurnMode)
        assertEquals(ReadingLayoutMode.Paged, snapshot.preferences.readingLayoutMode)
        assertEquals(ReaderTapZones.Defaults, snapshot.preferences.tapZones)
        assertNull(snapshot.error)
        assertFalse(FileSystem.SYSTEM.exists(directory / "new"))
    }

    @Test
    fun `分数字号行高和四侧独立边距完整往返并在重建后保留`() = withDirectory { directory ->
        val preferences = ReaderPreferences(17.5f, 1.75f, ReaderContentMargins(3.25f, 7.5f, 21.75f, 59.5f), 13.5f)
        val store = ReaderPreferencesStore(directory)
        assertEquals(preferences, store.save(preferences))
        assertEquals(ReaderPreferencesSnapshot(preferences), store.load())
        assertEquals(ReaderPreferencesSnapshot(preferences), ReaderPreferencesStore(directory).load())
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
    }

    @Test
    fun `设置模型在输入边界拒绝非有限和越界值`() {
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 11.9f, 32.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderPreferences(fontSizePx = value) }
        }
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -.1f, 40.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderPreferences(paragraphSpacingPx = value) }
        }
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, 1.19f, 3.01f)) {
            assertFailsWith<IllegalArgumentException> { ReaderPreferences(lineHeightMultiplier = value) }
        }
        for (value in listOf(Float.NaN, Float.NEGATIVE_INFINITY, -0.1f, 48.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(left = value) }
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(right = value) }
        }
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, -0.1f, 60.1f)) {
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(top = value) }
            assertFailsWith<IllegalArgumentException> { ReaderContentMargins(bottom = value) }
        }
    }

    @Test
    fun `四侧零值和所有范围端点都是合法偏好`() = withDirectory { directory ->
        val store = ReaderPreferencesStore(directory)
        val minimum = ReaderPreferences(12f, 1.2f, ReaderContentMargins(0f, 0f, 0f, 0f), 0f)
        val maximum = ReaderPreferences(32f, 3f, ReaderContentMargins(48f, 60f, 48f, 60f), 40f)
        for (preferences in listOf(minimum, maximum)) {
            store.save(preferences)
            assertEquals(ReaderPreferencesSnapshot(preferences), ReaderPreferencesStore(directory).load())
        }
    }

    @Test
    fun `截断错误根未知版本和非法数值显式恢复默认且保留原文件`() = withDirectory { directory ->
        val valid = preferencesXml()
        val broken = listOf(
            valid.removeSuffix("/>"),
            valid.replace("reader-preferences", "wrong-root"),
            valid.replace("version=\"1\"", "version=\"2\""),
            valid.replace("font-size=\"17\"", "font-size=\"NaN\""),
            valid.replace("line-height=\"1.6\"", "line-height=\"Infinity\""),
            valid.replace("left=\"20\"", "left=\"-1\""),
            valid.replace("top=\"16\"", "top=\"61\""),
            valid.replace(" right=\"20\"", ""),
            valid.replace("/>", "><unexpected/></reader-preferences>"),
        )
        for (xml in broken) {
            FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertEquals(ReaderPreferences(), snapshot.preferences)
            assertNotNull(snapshot.error)
            assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        }
    }

    @Test
    fun `读取失败显式报错并且随后用户恢复默认可以替换损坏文件`() = withDirectory { directory ->
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8("<broken>") }
        val store = ReaderPreferencesStore(directory)
        assertNotNull(store.load().error)
        store.save(ReaderPreferences())
        assertNull(store.load().error)
        assertEquals(ReaderPreferencesSnapshot(), ReaderPreferencesStore(directory).load())
    }

    @Test
    fun `原子替换失败不发布新缓存或磁盘偏好并清理临时文件`() = withDirectory { directory ->
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish) throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = ReaderPreferencesStore(directory, files)
        val previous = ReaderPreferences(19f, 1.8f, ReaderContentMargins(4f, 6f, 8f, 10f), 7f)
        store.save(previous)
        val originalXml = FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() }
        failPublish = true
        assertFailsWith<IOException> { store.save(ReaderPreferences()) }
        assertEquals(ReaderPreferencesSnapshot(previous), store.load())
        assertEquals(ReaderPreferencesSnapshot(previous), ReaderPreferencesStore(directory).load())
        assertEquals(originalXml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
    }

    @Test
    fun `并发完整保存串行提交且缓存与重建后的磁盘状态一致`() = withDirectory { directory ->
        val store = ReaderPreferencesStore(directory)
        val choices = (12..32).map { size ->
            ReaderPreferences(size.toFloat(), 1.6f, ReaderContentMargins(size.toFloat(), 16f, 44f - size, 16f))
        }
        choices.map { preferences -> async(Dispatchers.IO) { store.save(preferences) } }.awaitAll()
        val snapshot = store.load()
        assertTrue(snapshot.preferences in choices)
        assertEquals(snapshot, ReaderPreferencesStore(directory).load())
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
    }

    @Test
    fun `遗留临时文件不影响已提交读取且下次保存清理临时文件`() = withDirectory { directory ->
        val store = ReaderPreferencesStore(directory)
        store.save(ReaderPreferences())
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml.tmp") { writeUtf8("<partial>") }
        assertEquals(ReaderPreferencesSnapshot(), ReaderPreferencesStore(directory).load())
        store.save(ReaderPreferences(fontSizePx = 22f))
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
        assertEquals(22f, ReaderPreferencesStore(directory).load().preferences.fontSizePx)
    }

    @Test
    fun `旧v1缺少段距读取默认十且不静默改写原文件`() = withDirectory { directory ->
        val xml = preferencesXml()
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertNull(snapshot.error)
        assertEquals(10f, snapshot.preferences.paragraphSpacingPx)
        assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
    }

    @Test
    fun `旧v1缺少阅读布局模式时默认为分页且不静默改写`() = withDirectory { directory ->
        val xml = preferencesXml()
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertNull(snapshot.error)
        assertEquals(ReadingLayoutMode.Paged, snapshot.preferences.readingLayoutMode)
        assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
    }

    @Test
    fun `阅读布局模式往返且独立于翻页模式`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        val store = ReaderPreferencesStore(directory)
        assertEquals(listOf("paged", "scroll"), ReadingLayoutMode.entries.map { it.id })
        for (pageTurnMode in PageTurnMode.entries) {
            for (layoutMode in ReadingLayoutMode.entries) {
                val selected = ReaderPreferences(pageTurnMode = pageTurnMode, readingLayoutMode = layoutMode)
                store.save(selected)
                val restored = ReaderPreferencesStore(directory).load().preferences
                assertEquals(selected, restored)
                assertEquals(pageTurnMode, restored.pageTurnMode)
                assertEquals(layoutMode, restored.readingLayoutMode)
                assertTrue(FileSystem.SYSTEM.read(path) { readUtf8() }.contains("reading-layout-mode=\"${layoutMode.id}\""))
            }
        }
    }

    @Test
    fun `旧v1缺少九宫格节点保留null并在后续其他设置保存后继续旧点位布局`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        for (fullScreen in listOf(false, true)) {
            val legacyXml = preferencesXml().replace("/>", " full-screen-next=\"$fullScreen\"/>")
            FileSystem.SYSTEM.write(path) { writeUtf8(legacyXml) }
            val legacy = ReaderPreferencesStore(directory).load().preferences
            assertEquals(null, legacy.tapZones)
            assertEquals(fullScreen, legacy.fullScreenTapNext)

            val changed = legacy.copy(fontSizePx = 22f)
            ReaderPreferencesStore(directory).save(changed)
            val savedXml = FileSystem.SYSTEM.read(path) { readUtf8() }
            assertFalse(savedXml.contains("<tap-zones"))
            val reloaded = ReaderPreferencesStore(directory).load().preferences
            assertEquals(null, reloaded.tapZones)
            assertEquals(fullScreen, reloaded.fullScreenTapNext)
            val effectiveLegacyMap = ReaderTapZones.legacyFallback(reloaded.fullScreenTapNext)
            if (fullScreen) {
                assertEquals(ReaderTapAction.Menu, effectiveLegacyMap.actionAt(4))
                assertEquals(ReaderTapAction.NextPage, effectiveLegacyMap.actionAt(0))
            } else {
                assertEquals(ReaderTapAction.PreviousPage, effectiveLegacyMap.actionAt(0))
                assertEquals(ReaderTapAction.Menu, effectiveLegacyMap.actionAt(4))
                assertEquals(ReaderTapAction.NextPage, effectiveLegacyMap.actionAt(8))
            }

            val edited = effectiveLegacyMap.cycleAction(4)
            ReaderPreferencesStore(directory).save(reloaded.copy(tapZones = edited))
            assertEquals(edited, ReaderPreferencesStore(directory).load().preferences.tapZones)
            assertTrue(FileSystem.SYSTEM.read(path) { readUtf8() }.contains("<tap-zones>"))
        }
    }

    @Test
    fun `显式九宫格含九区完整持久化并重建`() = withDirectory { directory ->
        val zones = ReaderTapZones(listOf(
            ReaderTapAction.None, ReaderTapAction.PreviousPage, ReaderTapAction.Menu,
            ReaderTapAction.NextPage, ReaderTapAction.None, ReaderTapAction.PreviousPage,
            ReaderTapAction.Menu, ReaderTapAction.NextPage, ReaderTapAction.None,
        ))
        val selected = ReaderPreferences(tapZones = zones)
        val store = ReaderPreferencesStore(directory)
        store.save(selected)
        val snapshot = ReaderPreferencesSnapshot(selected)
        assertEquals(snapshot, store.load())
        assertEquals(snapshot, ReaderPreferencesStore(directory).load())
        val xml = FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() }
        assertTrue(xml.contains("<tap-zones>"))
        assertTrue(xml.contains("<zone index=\"0\" action=\"none\"/>"))
        assertEquals(9, Regex("<zone index=").findAll(xml).count())
    }

    @Test
    fun `九宫格结构和动作损坏时保留原文件并显式报错`() = withDirectory { directory ->
        val base = preferencesXml().removeSuffix("/>")
        val invalidZones = listOf(
            "<tap-zones><zone index=\"0\" action=\"none\"/></tap-zones>",
            "<tap-zones>${(0..8).joinToString("") { "<zone index=\"$it\" action=\"none\"/>" }}<zone index=\"0\" action=\"menu\"/></tap-zones>",
            "<tap-zones>${(0..8).joinToString("") { "<zone index=\"$it\" action=\"bad\"/>" }}</tap-zones>",
        )
        for (zones in invalidZones) {
            val xml = "$base>$zones</reader-preferences>"
            FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertEquals(ReaderPreferences(), snapshot.preferences)
            assertNotNull(snapshot.error)
            assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        }
    }

    @Test
    fun `无动画翻页兼容旧v1并保存后重建仍开启`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        val legacy = preferencesXml()
        FileSystem.SYSTEM.write(path) { writeUtf8(legacy) }
        val previous = ReaderPreferencesStore(directory).load()
        assertNull(previous.error)
        assertEquals(PageTurnMode.SlideHorizontal, previous.preferences.pageTurnMode)
        assertFalse(previous.preferences.noAnimationPageTurn)
        assertEquals(legacy, FileSystem.SYSTEM.read(path) { readUtf8() })

        val selected = previous.preferences.copy(pageTurnMode = PageTurnMode.None)
        val store = ReaderPreferencesStore(directory)
        store.save(selected)
        val snapshot = ReaderPreferencesSnapshot(selected)
        assertEquals(snapshot, store.load())
        assertEquals(snapshot, ReaderPreferencesStore(directory).load())
        assertTrue(FileSystem.SYSTEM.read(path) { readUtf8() }.contains("no-animation-page-turn=\"true\""))
        assertTrue(FileSystem.SYSTEM.read(path) { readUtf8() }.contains("page-turn-mode=\"none\""))
    }

    @Test
    fun `旧v1无模式按旧布尔值迁移且新模式稳定往返`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        for ((legacyValue, expected) in listOf("true" to PageTurnMode.None, "false" to PageTurnMode.SlideHorizontal)) {
            val legacy = preferencesXml().replace("/>", " no-animation-page-turn=\"$legacyValue\"/>")
            FileSystem.SYSTEM.write(path) { writeUtf8(legacy) }
            val old = ReaderPreferencesStore(directory).load()
            assertNull(old.error)
            assertEquals(expected, old.preferences.pageTurnMode)
            assertEquals(legacy, FileSystem.SYSTEM.read(path) { readUtf8() })
        }

        assertEquals(
            listOf("cover", "coverStack", "simulationBessel", "simulation3d", "continuation", "slideHorizontal", "none"),
            PageTurnMode.entries.map { it.id },
        )
        for (mode in PageTurnMode.entries) {
            val selected = ReaderPreferences(pageTurnMode = mode)
            assertEquals(mode, selected.effectivePageTurnMode)
            val store = ReaderPreferencesStore(directory)
            store.save(selected)
            assertEquals(ReaderPreferencesSnapshot(selected), ReaderPreferencesStore(directory).load())
            val xml = FileSystem.SYSTEM.read(path) { readUtf8() }
            assertTrue(xml.contains("page-turn-mode=\"${mode.id}\""))
            assertTrue(xml.contains("no-animation-page-turn=\"${mode == PageTurnMode.None}\""))
        }
    }

    @Test
    fun `非法翻页模式保留原文件且墨水屏有效模式不覆盖保存选择`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        val invalid = preferencesXml().replace("/>", " page-turn-mode=\"unknown\"/>")
        FileSystem.SYSTEM.write(path) { writeUtf8(invalid) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertEquals(ReaderPreferences(), snapshot.preferences)
        assertNotNull(snapshot.error)
        assertEquals(invalid, FileSystem.SYSTEM.read(path) { readUtf8() })

        val selected = ReaderPreferences(pageTurnMode = PageTurnMode.Cover, inkMode = true)
        assertEquals(PageTurnMode.None, selected.effectivePageTurnMode)
        val store = ReaderPreferencesStore(directory)
        store.save(selected)
        val restored = ReaderPreferencesStore(directory).load().preferences
        assertEquals(PageTurnMode.Cover, restored.pageTurnMode)
        assertEquals(PageTurnMode.None, restored.effectivePageTurnMode)
    }

    @Test
    fun `墨水屏偏好兼容缺失属性的v1并完整往返`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        val legacy = preferencesXml()
        FileSystem.SYSTEM.write(path) { writeUtf8(legacy) }
        val old = ReaderPreferencesStore(directory).load()
        assertNull(old.error)
        assertFalse(old.preferences.inkMode)
        assertEquals(legacy, FileSystem.SYSTEM.read(path) { readUtf8() })

        val selected = old.preferences.copy(inkMode = true)
        val store = ReaderPreferencesStore(directory)
        store.save(selected)
        assertEquals(ReaderPreferencesSnapshot(selected), store.load())
        assertEquals(ReaderPreferencesSnapshot(selected), ReaderPreferencesStore(directory).load())
        val xml = FileSystem.SYSTEM.read(path) { readUtf8() }
        assertTrue(xml.contains("version=\"1\""))
        assertTrue(xml.contains("ink-mode=\"true\""))
    }

    @Test
    fun `墨水屏非法布尔值保留原文件并返回默认偏好`() = withDirectory { directory ->
        val xml = preferencesXml().replace("/>", " ink-mode=\"yes\"/>")
        val path = directory / "reader-preferences.xml"
        FileSystem.SYSTEM.write(path) { writeUtf8(xml) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertEquals(ReaderPreferences(), snapshot.preferences)
        assertNotNull(snapshot.error)
        assertEquals(xml, FileSystem.SYSTEM.read(path) { readUtf8() })
    }

    @Test
    fun `旧v1缺少四角配置读取默认值且不静默改写原文件`() = withDirectory { directory ->
        val xml = preferencesXml()
        FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertNull(snapshot.error)
        assertEquals(ReaderCornerInfo(), snapshot.preferences.cornerInfo)
        assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
    }

    @Test
    fun `四角隐藏章节书名页码进度独立配置并完整往返`() = withDirectory { directory ->
        val cornerInfo = ReaderCornerInfo(
            topLeft = ReaderCornerContent.Hidden,
            topRight = ReaderCornerContent.BookTitle,
            bottomLeft = ReaderCornerContent.ChapterPage,
            bottomRight = ReaderCornerContent.Progress,
        )
        val preferences = ReaderPreferences(cornerInfo = cornerInfo)
        val store = ReaderPreferencesStore(directory)
        store.save(preferences)
        assertEquals(ReaderPreferencesSnapshot(preferences), store.load())
        assertEquals(ReaderPreferencesSnapshot(preferences), ReaderPreferencesStore(directory).load())
        val xml = FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() }
        assertTrue(xml.contains("<corners top-left=\"hidden\" top-right=\"book-title\" bottom-left=\"chapter-page\" bottom-right=\"progress\"/>"))
        for (content in ReaderCornerContent.entries) {
            val variant = ReaderPreferences(cornerInfo = ReaderCornerInfo().withContent(ReaderCornerSlot.BottomLeft, content))
            store.save(variant)
            assertEquals(ReaderPreferencesSnapshot(variant), ReaderPreferencesStore(directory).load())
        }
    }

    @Test
    fun `四角节点允许缺失单项并对非法内容保留原文件`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        val partial = preferencesXml().replace("/>", "><corners top-left=\"book-title\"/></reader-preferences>")
        FileSystem.SYSTEM.write(path) { writeUtf8(partial) }
        assertEquals(ReaderCornerInfo().copy(topLeft = ReaderCornerContent.BookTitle),
            ReaderPreferencesStore(directory).load().preferences.cornerInfo)

        val invalid = preferencesXml().replace("/>", "><corners top-left=\"clock\"/></reader-preferences>")
        FileSystem.SYSTEM.write(path) { writeUtf8(invalid) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertEquals(ReaderPreferences(), snapshot.preferences)
        assertNotNull(snapshot.error)
        assertEquals(invalid, FileSystem.SYSTEM.read(path) { readUtf8() })
    }

    @Test
    fun `设备阅读控制持久化且旧配置缺少开关时默认关闭`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        FileSystem.SYSTEM.write(path) { writeUtf8(preferencesXml()) }
        val legacy = ReaderPreferencesStore(directory).load()
        assertFalse(legacy.preferences.fullScreenTapNext)
        assertFalse(legacy.preferences.keepScreenOn)
        assertFalse(legacy.preferences.volumeKeyPaging)

        val selected = legacy.preferences.copy(fullScreenTapNext = true, keepScreenOn = true, volumeKeyPaging = true)
        val store = ReaderPreferencesStore(directory)
        store.save(selected)
        assertEquals(ReaderPreferencesSnapshot(selected), store.load())
        assertEquals(ReaderPreferencesSnapshot(selected), ReaderPreferencesStore(directory).load())
        val xml = FileSystem.SYSTEM.read(path) { readUtf8() }
        assertTrue(xml.contains("full-screen-next=\"true\""))
        assertTrue(xml.contains("keep-screen-on=\"true\""))
        assertTrue(xml.contains("volume-key-paging=\"true\""))
    }

    @Test
    fun `损坏的设备控制布尔值保留原配置并返回默认`() = withDirectory { directory ->
        val xml = preferencesXml().replace("/>", " full-screen-next=\"yes\"/>")
        val path = directory / "reader-preferences.xml"
        FileSystem.SYSTEM.write(path) { writeUtf8(xml) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertEquals(ReaderPreferences(), snapshot.preferences)
        assertNotNull(snapshot.error)
        assertEquals(xml, FileSystem.SYSTEM.read(path) { readUtf8() })
    }

    @Test
    fun `新段距属性损坏或越界显式恢复并保留原字节`() = withDirectory { directory ->
        for (value in listOf("", "bad", "NaN", "Infinity", "-1", "40.1")) {
            val xml = preferencesXml().replace("/>", " paragraph-spacing=\"$value\"/>")
            FileSystem.SYSTEM.write(directory / "reader-preferences.xml") { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertEquals(ReaderPreferences(), snapshot.preferences)
            assertNotNull(snapshot.error)
            assertEquals(xml, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        }
    }

    @Test
    fun `无动画翻页非法布尔值保留原文件并返回默认`() = withDirectory { directory ->
        val xml = preferencesXml().replace("/>", " no-animation-page-turn=\"yes\"/>")
        val path = directory / "reader-preferences.xml"
        FileSystem.SYSTEM.write(path) { writeUtf8(xml) }
        val snapshot = ReaderPreferencesStore(directory).load()
        assertEquals(ReaderPreferences(), snapshot.preferences)
        assertNotNull(snapshot.error)
        assertEquals(xml, FileSystem.SYSTEM.read(path) { readUtf8() })
    }

    @Test
    fun `主题模式颜色对和转义名称在旧v1格式完整往返`() = withDirectory { directory ->
        val theme = ReaderColorTheme("custom:night", "纸 & \"墨\" <夜>", 0xFF10151Fu, 0xFFE7E1D7u)
        val appearance = ReaderAppearance().saveCustom(theme, false)
        val preferences = ReaderPreferences(appearance = appearance)
        val store = ReaderPreferencesStore(directory)
        store.save(preferences)
        assertEquals(ReaderPreferencesSnapshot(preferences), ReaderPreferencesStore(directory).load())
        val xml = FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() }
        assertTrue(xml.contains("version=\"1\""))
        assertTrue(xml.contains("&amp;"))
        assertTrue(xml.contains("&quot;"))
    }

    @Test
    fun `旧v1无外观读冻结默认且主题损坏不静默重写`() = withDirectory { directory ->
        val path = directory / "reader-preferences.xml"
        FileSystem.SYSTEM.write(path) { writeUtf8(preferencesXml()) }
        assertEquals(ReaderAppearance(), ReaderPreferencesStore(directory).load().preferences.appearance)
        assertEquals(preferencesXml(), FileSystem.SYSTEM.read(path) { readUtf8() })
        val valid = """<appearance mode="system" theme="white" day="white" night="black"/>"""
        val custom = """<theme id="custom:a" name="甲" background="#FFFFFFFF" text="#FF222222"/>"""
        val bad = listOf(valid.replace("system", "unknown"), valid.replace("theme=\"white\"", "theme=\"missing\""),
            valid.replace("day=\"white\"", "day=\"black\""), valid.replace("/>", ">$custom$custom</appearance>"),
            valid.replace("/>", ">${custom.replace("#FFFFFFFF", "#XYZ")}</appearance>"))
        for (appearance in bad) {
            val xml = preferencesXml().replace("/>", ">$appearance</reader-preferences>")
            FileSystem.SYSTEM.write(path) { writeUtf8(xml) }
            val snapshot = ReaderPreferencesStore(directory).load()
            assertNotNull(snapshot.error)
            assertEquals(ReaderPreferences(), snapshot.preferences)
            assertEquals(xml, FileSystem.SYSTEM.read(path) { readUtf8() })
        }
    }

    @Test
    fun `外观原子提交失败不发布主题选择或覆盖原文件`() = withDirectory { directory ->
        var fail = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (fail) throw IOException("模拟原子替换失败")
                super.atomicMove(source, target)
            }
        }
        val store = ReaderPreferencesStore(directory, files)
        val before = ReaderPreferences(appearance = ReaderAppearance().select("sepia", false))
        store.save(before)
        val original = FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() }
        fail = true
        assertFailsWith<IOException> { store.save(before.copy(appearance = before.appearance.select("warm", false))) }
        assertEquals(ReaderPreferencesSnapshot(before), store.load())
        assertEquals(original, FileSystem.SYSTEM.read(directory / "reader-preferences.xml") { readUtf8() })
        assertFalse(FileSystem.SYSTEM.exists(directory / "reader-preferences.xml.tmp"))
    }

    private fun withDirectory(test: suspend kotlinx.coroutines.CoroutineScope.(Path) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("reader-preferences-test-").toString().toPath()
        try { test(directory) } finally { FileSystem.SYSTEM.deleteRecursively(directory) }
    }
}

private fun preferencesXml(): String = """<reader-preferences version="1" font-size="17" line-height="1.6" left="20" top="16" right="20" bottom="16"/>"""

package dev.composeepub.demo.position

import dev.composeepub.demo.epub.withEpubArchiveFile
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubLocationHint
import dev.composeepub.engine.EpubRevisionKind
import dev.composeepub.engine.EpubRevisionRecord
import dev.composeepub.engine.EpubRevisionResult
import dev.composeepub.engine.EpubRevisionStatus
import dev.composeepub.engine.relocateEpubPositions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class EpubRevisionTest {
    @Test
    fun 同章元素重排保留原记录并丢弃旧页码() {
        val old = "<p id='a'>文字😀</p><p>尾声</p>"
        val point = record("epubcfi(/6/2!/4/2[a]/1:2)")
        val original = migrate(listOf(old), listOf(old), point).single()
        assertEquals(EpubRevisionStatus.Verified, original.status)
        assertEquals(point.location.cfi, original.location?.cfi)
        val moved = migrate(listOf(old), listOf("<p>尾声</p><p id='a'>文字😀</p>"), point).single()
        assertEquals(EpubRevisionStatus.Relocated, moved.status)
        assertEquals("epubcfi(/6/2!/4/4[a]/1:2)", moved.location?.cfi)
        assertNull(moved.location?.pageHint)
        assertSame(point, moved.original)
        assertEquals(7, point.location.pageHint?.pageIndex)
    }

    @Test
    fun 改文和重新分章后用真实范围跳过隐藏文本并保留代理对边界() {
        val old = listOf("<p>序言😀原文终章</p>")
        val next = listOf("<p>修订序言</p>", "<p hidden='hidden' style='display:none'>😀原文</p><p>😀原文终章</p>")
        val note = record("epubcfi(/6/2!/4/2,/1:2,/1:6)", EpubRevisionKind.Note)
        val result = migrate(old, next, note).single()
        assertEquals(EpubRevisionStatus.Relocated, result.status)
        withEpubBook(progressBookEntries(next)) { book ->
            val index = ChapterCfiIndex(book.loadChapter(1))
            val range = assertNotNull(index.resolveRange(assertNotNull(result.rangeCfi)))
            assertEquals(DocumentPoint(listOf(1, 1, 0), 0), range.start)
            assertEquals(DocumentPoint(listOf(1, 1, 0), 4), range.end)
            assertEquals(range.start, index.resolve(assertNotNull(result.location).cfi))
            assertEquals(range.end, index.resolve(assertNotNull(result.endCfi)))
        }
    }

    @Test
    fun 笔记被拆成两章后返回可解析的两端() {
        val old = listOf("<p>甲前一段后一段乙</p>")
        val next = listOf("<p>甲前一段</p>", "<p>后一段乙</p>")
        val note = record("epubcfi(/6/2!/4/2,/1:1,/1:7)", EpubRevisionKind.Note)
        val result = migrate(old, next, note).single()
        assertNull(result.rangeCfi)
        assertEquals("epubcfi(/6/2!/4/2/1:1)", result.location?.cfi)
        assertEquals("epubcfi(/6/4!/4/2/1:3)", result.endCfi)
    }

    @Test
    fun 修改范围中间文字时核验两侧原文() {
        val left = "一二三四五六七八九十甲乙丙丁戊己庚辛"
        val right = "春夏秋冬东南西北梅兰竹菊琴棋书画"
        val old = listOf("<p>${left}旧${right}</p>")
        val note = record("epubcfi(/6/2!/4/2,/1:0,/1:35)", EpubRevisionKind.Note)
        val result = migrate(old, listOf("<p>序${left}新版${right}</p>"), note).single()
        assertEquals("epubcfi(/6/2!/4/2,/1:1,/1:37)", result.rangeCfi)
        assertEquals(EpubRevisionStatus.Pending, migrate(old, listOf("<p>${left}短文</p>"), note).single().status)
    }

    @Test
    fun 修改范围两端落在不同段落或距离过远时不移动笔记() {
        val left = "一二三四五六七八九十甲乙丙丁戊己庚辛"
        val right = "春夏秋冬东南西北梅兰竹菊琴棋书画"
        val note = record("epubcfi(/6/2!/4/2,/1:0,/1:35)", EpubRevisionKind.Note)
        for (gap in listOf("</p><p>", "新增的一篇文章".repeat(10))) {
            val result = migrate(listOf("<p>${left}旧${right}</p>"), listOf("<p>${left}$gap${right}</p>"), note).single()
            assertEquals(EpubRevisionStatus.Pending, result.status)
            assertSame(note, result.original)
            assertNull(result.location)
        }
    }

    @Test
    fun 单字笔记只剩一个相同邻字时待确认() {
        val note = record("epubcfi(/6/2!/4/2,/1:2,/1:3)", EpubRevisionKind.Note)
        val result = migrate(listOf("<p>甲这是原文</p>"), listOf("<p>乙这是修订</p>"), note).single()
        assertEquals(EpubRevisionStatus.Pending, result.status)
    }

    @Test
    fun 章尾前文命中仍落在原章末尾() {
        val text = "这里是一段足够长的文字用来检验章尾位置"
        val point = record("epubcfi(/6/2!/4/2/1:${text.length})")
        val result = migrate(listOf("<p>$text</p>"), listOf("<p>序$text</p>", "<p>下一章</p>"), point).single()
        assertEquals("epubcfi(/6/2!/4/2/1:${text.length + 1})", result.location?.cfi)
    }

    @Test
    fun 重复段落以邻文和原章消歧() {
        val old = listOf("<p>起始</p><p>重复</p><p>收尾</p>")
        val point = record("epubcfi(/6/2!/4/4/1:0)")
        val same = "<p>其他</p><p>重复</p><p>起始</p><p>重复</p><p>收尾</p>"
        val result = migrate(old, listOf(same, old.single()), point).single()
        assertEquals("epubcfi(/6/2!/4/8/1:0)", result.location?.cfi)
        val moved = migrate(old, listOf("<p>其他</p><p>重复</p>", old.single()), point).single()
        assertEquals("epubcfi(/6/4!/4/4/1:0)", moved.location?.cfi)
    }

    @Test
    fun 只有旧书也含重复段落时才用章内相对位置消歧() {
        val paragraph = "<p>独特开头${"连续原文".repeat(16)}</p>"
        val point = record("epubcfi(/6/2!/4/2/1:0)")
        val duplicate = migrate(listOf(paragraph), listOf(paragraph.repeat(2)), point).single()
        assertEquals(EpubRevisionStatus.Pending, duplicate.status)
        val moved = migrate(listOf(paragraph.repeat(2)), listOf("<p>序</p>" + paragraph.repeat(2)), point).single()
        assertEquals("epubcfi(/6/2!/4/4/1:0)", moved.location?.cfi)
    }

    @Test
    fun 歧义和被删原文只为进度返回近似位置() {
        val old = listOf("<p>相同</p>")
        val records = EpubRevisionKind.entries.map { record("epubcfi(/6/2!/4/2/1:0)", it) }
        for (next in listOf("<p>相同</p><p>相同</p>", "<p>替换</p>")) {
            val results = migrate(old, listOf(next), *records.toTypedArray())
            assertEquals(records, results.map { it.original })
            assertEquals(EpubRevisionStatus.Approximate, results.first().status)
            assertNotNull(results.first().location)
            results.drop(1).forEach {
                assertEquals(EpubRevisionStatus.Pending, it.status)
                assertNull(it.location)
                assertNull(it.endCfi)
                assertNull(it.rangeCfi)
            }
        }
    }

    @Test
    fun 无效位置逐条待确认且不会将代理对拆开() {
        val old = listOf("<p>A😀B</p>")
        val records = listOf("错误", "epubcfi(/6/2!/4/2/1:2)", "epubcfi(/6/2!/4/2,/1:4,/1:0)",
            "epubcfi(/6/2!/4/2/1:3)").map { record(it, EpubRevisionKind.Progress) }
        val results = migrate(old, old, *records.toTypedArray())
        assertEquals(List(3) { EpubRevisionStatus.Pending } + EpubRevisionStatus.Verified, results.map { it.status })
    }

    @Test
    fun 取消和读取失败向外传播且可重试() {
        val entries = progressBookEntries(listOf("<p>${"正文".repeat(1024)}</p>"))
        val point = record("epubcfi(/6/2!/4/2/1:0)")
        withEpubArchiveFile(entries) { path ->
            assertFailsWith<IOException> { runBlocking { relocateEpubPositions(path, path / "缺失", listOf(point)) } }
            runBlocking { assertEquals(EpubRevisionStatus.Verified, relocateEpubPositions(path, path, listOf(point)).single().status) }
        }
        withEpubBook(entries) { book ->
            var remaining = 512
            val relocator = RevisionRelocator(book, book) { if (--remaining == 0) throw CancellationException() }
            assertFailsWith<CancellationException> { relocator.relocate(listOf(point)) }
            assertEquals(EpubRevisionStatus.Verified, relocator.relocate(listOf(point)).single().status)
        }
    }

    private fun record(cfi: String, kind: EpubRevisionKind = EpubRevisionKind.Bookmark) =
        EpubRevisionRecord(kind, EpubLocation(cfi, EpubLocationHint(7, "旧版本")))

    private fun migrate(
        old: List<String>, next: List<String>, vararg records: EpubRevisionRecord,
    ): List<EpubRevisionResult> {
        lateinit var result: List<EpubRevisionResult>
        withEpubArchiveFile(progressBookEntries(old)) { oldFile ->
            withEpubArchiveFile(progressBookEntries(next)) { newFile ->
                result = runBlocking { relocateEpubPositions(oldFile, newFile, records.toList()) }
            }
        }
        return result
    }
}

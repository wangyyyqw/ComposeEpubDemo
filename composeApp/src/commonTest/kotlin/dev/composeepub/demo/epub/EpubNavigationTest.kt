package dev.composeepub.demo.epub

import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EpubNavigationTest {
    @Test
    fun recoversNavFromXhtmlManifestIdWhenNavPropertyIsMissing() = withEpubBook(
        mapOf(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
            "OPS/book.opf" to """
                <package version="3.0"><manifest>
                  <item id="chapter" href="Text/ch.xhtml" media-type="application/xhtml+xml"/>
                  <item id="nav-pages" href="nav.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="chapter"/></spine></package>
            """.trimIndent(),
            "OPS/Text/ch.xhtml" to "<html><body>正文</body></html>",
            "OPS/nav.xhtml" to """
                <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                  <nav epub:type="toc"><ol><li><a href="Text/ch.xhtml">冻结 NAV 标题</a></li></ol></nav>
                </body></html>
            """.trimIndent(),
        ).mapValues { (_, text) -> text.encodeToByteArray() },
    ) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals("冻结 NAV 标题", book.toc.single().title)
        assertEquals(EpubDocumentTarget(0, "OPS/Text/ch.xhtml"), book.toc.single().target)
    }

    @Test
    fun doesNotRecoverNavFromUppercaseDeclaredXhtmlMediaType() = withEpubBook(
        mapOf(
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
            "OPS/book.opf" to """
                <package version="3.0"><manifest>
                  <item id="chapter" href="Text/ch.xhtml" media-type="application/xhtml+xml"/>
                  <item id="nav-pages" href="nav.xhtml" media-type="APPLICATION/XHTML+XML"/>
                </manifest><spine><itemref idref="chapter"/></spine></package>
            """.trimIndent(),
            "OPS/Text/ch.xhtml" to "<html><body>正文</body></html>",
            "OPS/nav.xhtml" to """
                <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
                  <nav epub:type="toc"><ol><li><a href="Text/ch.xhtml">冻结 NAV 标题</a></li></ol></nav>
                </body></html>
            """.trimIndent(),
        ).mapValues { (_, text) -> text.encodeToByteArray() },
    ) { book ->
        assertEquals(EpubTocSource.Spine, book.tocSource)
        assertEquals("ch.xhtml", book.toc.single().title)
        assertEquals(EpubDocumentTarget(0, "OPS/Text/ch.xhtml"), book.toc.single().target)
        assertNull(book.chapterTitles["OPS/Text/ch.xhtml"])
        assertNull(book.chapters.single().title)
    }

    @Test
    fun preservesNavHierarchyAndKeepsSpineOrder() = withNavigationBook(nav = hierarchicalNav, ncx = nestedNcx) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals(listOf(secondPath, navPath, firstPath), book.chapters.map { it.path })
        assertEquals(listOf("乙节", "目录本文", "甲 &lt;"), book.chapters.map { it.title })
        assertEquals("甲 &lt;", book.chapterTitles[firstPath])

        val (group, contents) = book.toc
        assertEquals("上卷 <T>\u00a0&", group.title)
        assertNull(group.target)
        val first = group.children.single()
        assertEquals("甲 &lt;", first.title)
        assertEquals(EpubDocumentTarget(2, firstPath, "章/内+%"), first.target)
        assertEquals(EpubDocumentTarget(0, secondPath, "old"), first.children.single().target)
        assertEquals(EpubDocumentTarget(1, navPath, "toc-end"), contents.target)
        assertEquals(2, book.loadChapter(first.target!!.chapterIndex).spineIndex)
    }

    @Test
    fun successfulNavDoesNotUseNcxTitlesForUnlistedSpineChapters() = withNavigationBook(
        nav = "<html><body><nav id='toc'><ol><li><a href='../Text/甲%20章.xhtml'>NAV 第一章</a></li></ol></nav></body></html>",
        ncx = nestedNcx,
    ) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals(listOf("NAV 第一章"), book.toc.map { it.title })
        assertEquals("NAV 第一章", book.chapterTitles[firstPath])
        assertNull(book.chapterTitles[secondPath])
        assertNull(book.chapters.single { it.path == secondPath }.title)
    }

    @Test
    fun ignoresUnmarkedNavAndFallsBackToNcx() = withNavigationBook(
        nav = "<html><body><nav class='chapter-list'><ol><li><a href='../Text/甲%20章.xhtml'>未标记 NAV</a></li></ol></nav></body></html>",
        ncx = nestedNcx,
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals("NCX 甲", book.toc.first().title)
        assertEquals("NCX 甲", book.chapterTitles[firstPath])
    }

    @Test
    fun ignoresRoleOnlyNavAndFallsBackToSpine() = withNavigationBook(
        nav = "<html><body><nav role='doc-toc'><ol><li><a href='../Text/甲%20章.xhtml'>Role NAV</a></li></ol></nav></body></html>",
    ) { book ->
        assertEquals(EpubTocSource.Spine, book.tocSource)
        assertEquals(listOf("乙.xhtml", "甲 章.xhtml"), book.toc.map { it.title })
        assertEquals(emptyMap(), book.chapterTitles)
    }

    @Test
    fun ulOnlyNavIsRejectedAndFallsBackToNcx() = withNavigationBook(
        nav = "<html><body><nav id='toc'><ul><li><a href='../Text/甲%20章.xhtml'>UL NAV</a></li></ul></nav></body></html>",
        ncx = nestedNcx,
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        assertEquals("NCX 甲", book.toc.first().title)
    }

    @Test
    fun ignoresNestedUlButKeepsNestedOlInNav() = withNavigationBook(
        nav = """
            <html><body><nav id='toc'><ol><li><a href='../Text/甲%20章.xhtml'>外层</a>
              <ul><li><a href='../Text/乙.xhtml'>忽略的 UL</a></li></ul>
              <ol><li><a href='../Text/乙.xhtml'>内层 OL</a></li></ol>
            </li></ol></nav></body></html>
        """.trimIndent(),
    ) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals("外层", book.toc.single().title)
        assertEquals(listOf("内层 OL"), book.toc.single().children.map { it.title })
    }

    @Test
    fun resolvesDocumentLinksAndLooksUpFragmentsInOriginalDom() = withNavigationBook { book ->
        val local = assertNotNull(book.resolveDocumentTarget(firstPath, "?changed#%E7%AB%A0%2F%E5%86%85+%25"))
        assertEquals(EpubDocumentTarget(2, firstPath, "章/内+%"), local)
        val chapter = book.loadChapter(local.chapterIndex)
        assertEquals(listOf(1, 1), chapter.resolveFragment(local.fragment))
        assertEquals(listOf(1, 2), chapter.resolveFragment("旧锚"))
        assertEquals(listOf(1, 3), chapter.resolveFragment("XML锚"))
        assertEquals(emptyList(), chapter.resolveFragment("不存在"))
        assertEquals(emptyList(), chapter.resolveFragment(null))
        assertEquals(EpubDocumentTarget(0, secondPath, "old"), book.resolveDocumentTarget(firstPath, "./乙.xhtml#old"))
        assertEquals(EpubDocumentTarget(2, firstPath, "章/内+%"), book.resolveDocumentTarget(navPath, "../TEXT/甲%20章.XHTML#章/内+%25"))
        assertEquals(EpubDocumentTarget(0, secondPath), book.resolveDocumentTarget(navPath, "unlisted/乙.xhtml"))
        assertEquals(EpubDocumentTarget(2, firstPath, "bad%GG"), book.resolveDocumentTarget(firstPath, "#bad%GG"))
        for (href in listOf("missing.xhtml#x", "https://example.org/乙.xhtml#old", "../../../乙.xhtml", "%ff.xhtml")) {
            assertNull(book.resolveDocumentTarget(firstPath, href), href)
        }
    }

    @Test
    fun resolvesFragmentAndSameChapterCfiFromEpubLinks() = withNavigationBook(nav = hierarchicalNav) { book ->
        val target = assertNotNull(book.toc.first().children.single().target)
        val chapter = book.loadChapter(target.chapterIndex)
        val index = ChapterCfiIndex(chapter)
        assertEquals("/4/8[first]", chapter.packageCfiPath)
        val elementCfi = assertNotNull(index.cfiForFragment(target.fragment))
        assertEquals(DocumentPoint(listOf(1, 1), null), index.resolve(elementCfi))
        assertEquals(DocumentPoint(listOf(1, 3), null), index.resolve(assertNotNull(index.cfiForFragment("XML锚"))))

        val text = assertNotNull(book.resolveDocumentTarget(chapter.path, "#epubcfi(/4/8%5Bfirst%5D!/4/2/1:1)"))
        val cfi = assertNotNull(index.cfiForFragment(text.fragment))
        assertEquals(text.fragment, cfi)
        assertEquals(DocumentPoint(listOf(1, 1, 0), 1), index.resolve(cfi))
        val start = assertNotNull(index.cfiForFragment(null))
        assertEquals(DocumentPoint(listOf(1), null), index.resolve(start))
        assertEquals(start, index.cfiForFragment("epubcfi(/4/4!/4/2/1:1)"))
        assertEquals(start, index.cfiForFragment("不存在"))
    }

    @Test
    fun reassignsBrokenTocLinksToNearestTargetsAndFallsBackToChapterStart() = withNavigationBook(nav = brokenLinksNav) { book ->
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals(listOf("前置坏链", "甲", "等距坏链", "乙"), book.toc.map { it.title })
        assertEquals(listOf(2, 2, 2, 0), book.toc.map { it.target?.chapterIndex })
        val previous = assertNotNull(book.toc[2].target)
        assertEquals("失效", previous.fragment)
        assertEquals(emptyList(), book.loadChapter(previous.chapterIndex).resolveFragment(previous.fragment))
        val forward = assertNotNull(book.toc[0].target)
        assertEquals(listOf(1, 3), book.loadChapter(forward.chapterIndex).resolveFragment(forward.fragment))
        assertEquals("甲", book.chapterTitles[firstPath])
    }

    @Test
    fun fallsBackFromTruncatedNavToNestedNcx() = withNavigationBook(
        nav = "<html><body><nav id='toc'><ol><li><a href='../Text/甲%20章.xhtml'>截断",
        ncx = nestedNcx,
    ) { book ->
        assertEquals(EpubTocSource.Ncx, book.tocSource)
        val root = book.toc.single()
        assertEquals("NCX 甲", root.title)
        assertEquals(9, root.playOrder)
        assertEquals(EpubDocumentTarget(2, firstPath), root.target)
        val child = root.children.single()
        assertEquals("NCX 乙", child.title)
        assertEquals(2, child.playOrder)
        assertEquals(EpubDocumentTarget(0, secondPath, "old"), child.target)
        assertEquals(listOf("NCX 乙", null, "NCX 甲"), book.chapters.map { it.title })
    }

    @Test
    fun usesLinearSpineOrAllChaptersWhenNoTocHasAValidTarget() {
        val nav = "<html><body><nav id='toc'><ol><li><a href='absent.xhtml'>坏链</a></li></ol></nav></body></html>"
        val ncx = "<ncx><navMap><navPoint><content src='../Text/乙.xhtml' />"
        for (allNonLinear in listOf(false, true)) {
            withNavigationBook(nav, ncx, allNonLinear) { book ->
                assertEquals(EpubTocSource.Spine, book.tocSource)
                val indices = if (allNonLinear) listOf(0, 1, 2) else listOf(0, 2)
                assertEquals(indices, book.toc.map { it.target?.chapterIndex })
                assertEquals(indices.map { book.chapters[it].path.substringAfterLast('/') }, book.toc.map { it.title })
                assertEquals(emptyMap(), book.chapterTitles)
            }
        }
    }
}

private const val firstPath = "OPS/Text/甲 章.xhtml"
private const val secondPath = "OPS/Text/乙.xhtml"
private const val navPath = "OPS/Navigation/index.xhtml"
private const val ncxPath = "OPS/Navigation/toc.ncx"

private fun withNavigationBook(
    nav: String? = null,
    ncx: String? = null,
    allNonLinear: Boolean = false,
    test: (EpubBook) -> Unit,
) {
    val linear = if (allNonLinear) "linear='no'" else ""
    val entries = mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to """
            <package version="3.0">
              <manifest>
                <item id="first" href="Text/甲%20章.xhtml" media-type="application/xhtml+xml"/>
                <item id="second" href="Text/乙.xhtml" media-type="application/xhtml+xml"/>
                <item id="contents" href="Navigation/index.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                <item id="ncx" href="Navigation/toc.ncx" media-type="application/x-dtbncx+xml"/>
              </manifest>
              <spine toc="ncx">
                <itemref idref="missing"/><itemref idref="second" $linear/>
                <itemref idref="contents" linear="no"/><itemref idref="first" $linear/>
              </spine>
            </package>
        """.trimIndent(),
        firstPath to "<html><body>前文<p id='章/内+%'>甲</p><a name='旧锚'></a><p id='' xml:id='XML锚'>乙</p></body></html>",
        secondPath to "<html><body><p id='old'>乙</p></body></html>",
        navPath to (nav ?: "<html><body>目录</body></html>"),
    ) + if (ncx != null) mapOf(ncxPath to ncx) else emptyMap()
    withEpubBook(entries.mapValues { it.value.encodeToByteArray() }, test = test)
}

private val hierarchicalNav = """
    <html xmlns:e="http://www.idpf.org/2007/ops"><body>
      <nav e:type="landmarks"><ol><li><a href="../Text/乙.xhtml">地标</a></li></ol></nav>
      <nav e:type="toc"><ol>
        <li><span>上卷 &lt;T&gt;&nbsp;&amp;</span><ol>
          <li><a href="../Text/%E7%94%B2%20%E7%AB%A0.xhtml?from=toc#%E7%AB%A0%2F%E5%86%85%2B%25">甲 &amp;lt;</a></li>
          <li><a href="../Text/甲%20章.xhtml#章/内+%25">重复</a><ol>
            <li><a href="../Text/乙.xhtml#old">乙节</a></li>
          </ol></li>
        </ol></li>
        <li><a href="#toc-end">目录本文</a></li>
      </ol></nav>
      <p id="toc-end">目录末尾</p>
    </body></html>
""".trimIndent()

private val brokenLinksNav = """
    <html><body><nav id="toc"><ol>
      <li><a href="absent.xhtml#XML%E9%94%9A">前置坏链</a></li>
      <li><a href="../Text/甲%20章.xhtml">甲</a></li>
      <li><a href="not-in-spine.xhtml#失效">等距坏链</a></li>
      <li><a href="../Text/乙.xhtml">乙</a></li>
    </ol></nav></body></html>
""".trimIndent()

private val nestedNcx = """
    <n:ncx xmlns:n="http://www.daisy.org/z3986/2005/ncx/"><n:navMap>
      <n:navPoint playOrder="9"><n:navLabel><n:text>NCX 甲</n:text></n:navLabel>
        <n:content src="../Text/甲%20章.xhtml"/>
        <n:navPoint playOrder="bad"><n:navLabel><n:text>NCX 乙</n:text></n:navLabel>
          <n:content src="../Text/乙.xhtml#old"/>
        </n:navPoint>
      </n:navPoint>
    </n:navMap></n:ncx>
""".trimIndent()

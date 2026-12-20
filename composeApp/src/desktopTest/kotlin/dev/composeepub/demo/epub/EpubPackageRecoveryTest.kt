package dev.composeepub.demo.epub

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import okio.SYSTEM

class EpubPackageRecoveryTest {
    @Test
    fun missingDeclaredOpfFallsBackToSortedXhtmlAndLeavesMetadataEmpty() = withOpenedBook(
        mapOf(
            "META-INF/container.xml" to container("OPS/missing.opf"),
            "Alt/other.opf" to packageWithChapter("other", "Other", "../Text/b.xhtml"),
            "META-INF/hidden.xhtml" to chapter("hidden"),
            "Text/b.xhtml" to chapter("B"),
            "Text/a.htm" to chapter("A"),
        ),
    ) { book ->
        assertEquals("", book.title)
        assertEquals("", book.author)
        assertEquals(listOf("Text/a.htm", "Text/b.xhtml"), book.chapters.map { it.path })
    }

    @Test
    fun missingDeclaredOpfDoesNotTreatXhtmlNamedDirectoriesAsChapters() = withOpenedBook(
        mapOf(
            "META-INF/container.xml" to container("OPS/missing.opf"),
            "Text/chapter.xhtml/readme.txt" to "not a chapter",
            "Text/real.xhtml" to chapter("Readable"),
        ),
    ) { book ->
        assertEquals(listOf("Text/real.xhtml"), book.chapters.map { it.path })
    }

    @Test
    fun invalidDeclaredRootfileFallsBackToChaptersWithoutSelectingAnotherOpf() = withOpenedBook(
        mapOf(
            "META-INF/container.xml" to container("../../outside.opf"),
            "OEBPS/content.opf" to packageWithChapter("manifest-chapter", "Ignored", "other.xhtml"),
            "Text/chapter.xhtml" to chapter("Recovered"),
        ),
    ) { book ->
        assertEquals("", book.title)
        assertEquals(listOf("Text/chapter.xhtml"), book.chapters.map { it.path })
    }

    @Test
    fun missingContainerAlsoFallsBackAndExcludesMetaInfDocuments() = withOpenedBook(
        mapOf(
            "Text/02.html" to chapter("Two"),
            "META-INF/hidden.xhtml" to chapter("Hidden"),
            "Text/01.xhtml" to chapter("One"),
            "Images/cover.svg" to "<svg xmlns=\"http://www.w3.org/2000/svg\"/>",
        ),
    ) { book ->
        assertEquals(listOf("Text/01.xhtml", "Text/02.html"), book.chapters.map { it.path })
    }

    @Test
    fun missingContainerPrefersFixedOpfCandidateBeforeOtherPackages() = withOpenedBook(
        mapOf(
            "Alt/other.opf" to packageWithChapter("other", "Other", "other.xhtml"),
            "OEBPS/package.opf" to packageWithChapter("later", "Later", "later.xhtml"),
            "OEBPS/content.opf" to packageWithChapter("first", "Preferred", "first.xhtml"),
            "OEBPS/first.xhtml" to chapter("First"),
            "OEBPS/later.xhtml" to chapter("Later"),
            "Alt/other.xhtml" to chapter("Other"),
        ),
    ) { book ->
        assertEquals("Preferred", book.title)
        assertEquals(listOf("OEBPS/first.xhtml"), book.chapters.map { it.path })
    }

    @Test
    fun malformedOrRootfileFreeContainerFallsBackToFixedOpfCandidate() {
        for (containerXml in listOf("<container><rootfiles>", "<container><rootfiles/></container>")) {
            withOpenedBook(
                mapOf(
                    "META-INF/container.xml" to containerXml,
                    "OEBPS/content.opf" to packageWithChapter("chapter", "Recovered", "chapter.xhtml"),
                    "OEBPS/chapter.xhtml" to chapter("Readable"),
                ),
            ) { book ->
                assertEquals("Recovered", book.title)
                assertEquals(listOf("OEBPS/chapter.xhtml"), book.chapters.map { it.path })
            }
        }
    }

    @Test
    fun declaredRootfileOrderWinsEvenWhenMediaTypeIsNotPackage() = withOpenedBook(
        mapOf(
            "META-INF/container.xml" to """
                <container><rootfiles>
                  <rootfile full-path="OPS/first.opf" media-type="text/plain"/>
                  <rootfile full-path="OPS/second.opf" media-type="application/oebps-package+xml"/>
                </rootfiles></container>
            """.trimIndent(),
            "OPS/first.opf" to packageWithChapter("first", "First title", "first.xhtml"),
            "OPS/second.opf" to packageWithChapter("second", "Second title", "second.xhtml"),
            "OPS/first.xhtml" to chapter("First"),
            "OPS/second.xhtml" to chapter("Second"),
        ),
    ) { book ->
        assertEquals("First title", book.title)
        assertEquals(listOf("OPS/first.xhtml"), book.chapters.map { it.path })
    }

    @Test
    fun HTML包裹的包文档保留书名和书脊并相对原路径解析章节() {
        val opf = packageWithChapter("main", "大医", "../Text/b.xhtml")
        withOpenedBook(mapOf(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to "<html><head></head><body>$opf</body></html>",
            "Text/a.xhtml" to chapter("未列入书脊"),
            "Text/b.xhtml" to chapter("正文"),
        )) { book ->
            assertEquals("大医", book.title)
            assertEquals(listOf("Text/b.xhtml"), book.chapters.map { it.path })
        }
    }

    @Test
    fun malformedOrNonPackageDeclaredOpfDoesNotSelectAnotherOpf() {
        val container = container("OPS/book.opf")
        val chapters = mapOf("Text/chapter.xhtml" to chapter("Readable"))
        val opf = packageWithChapter("main", "大医", "../Text/chapter.xhtml")
        for (declared in listOf(
            "<package><manifest>", "<not-package/>",
            "<html><body>$opf$opf</body></html>",
            "<html><body><div>$opf</div></body></html>",
            "<html><body>$opf</body>",
        )) {
            withEpubArchiveFile(
                (mapOf(
                    "META-INF/container.xml" to container,
                    "OPS/book.opf" to declared,
                    "Alt/other.opf" to packageWithChapter("other", "Other", "../Text/chapter.xhtml"),
                ) + chapters).mapValues { (_, text) -> text.encodeToByteArray() },
            ) { path -> assertFailsWith<IOException> { EpubBook.open(path) } }
        }
    }

    @Test
    fun emptySpineRecoversManifestOrderButMissingSpineFilesRemainDeclared() {
        withOpenedBook(
            mapOf(
                "META-INF/container.xml" to container("OPS/book.opf"),
                "OPS/book.opf" to """
                    <package><metadata><title>Metadata title</title></metadata>
                    <manifest>
                      <item id="second" href="Text/z.xhtml" media-type="application/xhtml+xml"/>
                      <item id="first" href="Text/a.xhtml" media-type="application/xhtml+xml"/>
                    </manifest><spine/></package>
                """.trimIndent(),
                "OPS/Text/z.xhtml" to chapter("Z"),
                "OPS/Text/a.xhtml" to chapter("A"),
            ),
        ) { book ->
            assertEquals(listOf("OPS/Text/z.xhtml", "OPS/Text/a.xhtml"), book.chapters.map { it.path })
        }

        withOpenedBook(
            mapOf(
                "META-INF/container.xml" to container("OPS/book.opf"),
                "OPS/book.opf" to """
                    <package><metadata/><manifest>
                      <item id="gone" href="Text/gone.xhtml" media-type="application/xhtml+xml"/>
                      <item id="live" href="Text/live.xhtml" media-type="application/xhtml+xml"/>
                    </manifest><spine><itemref idref="gone"/><itemref idref="live"/></spine></package>
                """.trimIndent(),
                "OPS/Text/live.xhtml" to chapter("Live"),
            ),
        ) { book ->
            assertEquals(listOf("OPS/Text/gone.xhtml", "OPS/Text/live.xhtml"), book.chapters.map { it.path })
            assertFailsWith<IOException> { book.loadChapter(0) }
            assertEquals("OPS/Text/live.xhtml", book.loadChapter(1).path)
        }

        withOpenedBook(
            mapOf(
                "META-INF/container.xml" to container("OPS/book.opf"),
                "OPS/book.opf" to """
                    <package><metadata/><manifest>
                      <item id="gone-one" href="Text/gone-one.xhtml" media-type="application/xhtml+xml"/>
                      <item id="gone-two" href="Text/gone-two.xhtml" media-type="application/xhtml+xml"/>
                      <item id="unreferenced" href="Text/unreferenced.xhtml" media-type="application/xhtml+xml"/>
                    </manifest><spine><itemref idref="gone-one"/><itemref idref="gone-two"/></spine></package>
                """.trimIndent(),
                "OPS/Text/unreferenced.xhtml" to chapter("Unreferenced"),
            ),
        ) { book ->
            assertEquals(listOf("OPS/Text/gone-one.xhtml", "OPS/Text/gone-two.xhtml"), book.chapters.map { it.path })
            assertFailsWith<IOException> { book.loadChapter(0) }
            assertFailsWith<IOException> { book.loadChapter(1) }
        }
    }

    @Test
    fun emptySpineAndUnreadableManifestScanChaptersWithoutLosingPackageResources() = withOpenedBook(
        mapOf(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to """
                <package><metadata><title>保留书名</title><creator>保留作者</creator></metadata>
                <manifest>
                  <item id="missing" href="missing.xhtml" media-type="application/xhtml+xml"/>
                  <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                  <item id="css" href="css/book.css" media-type="text/css"/>
                  <item id="cover" href="images/cover.png" media-type="image/png" properties="cover-image"/>
                  <item id="font" href="fonts/book.ttf" media-type="font/ttf"/>
                </manifest><spine/></package>
            """.trimIndent(),
            "Text/b.xhtml" to chapter("乙章"),
            "Text/a.htm" to """
                <html><head><link rel="stylesheet" href="../OPS/css/book.css"/></head>
                <body><p id="start">甲章</p></body></html>
            """.trimIndent(),
            "META-INF/hidden.xhtml" to chapter("隐藏章节"),
            "Text/directory.xhtml/readme.txt" to "目录不能作为章节",
            "OPS/nav.xhtml" to """
                <html><body><nav id="toc"><ol>
                  <li><a href="../Text/a.htm#start">甲章目录</a></li>
                </ol></nav></body></html>
            """.trimIndent(),
            "OPS/css/book.css" to "p { color: #123456 }",
            "OPS/images/cover.png" to "封面字节",
            "OPS/fonts/book.ttf" to "字体字节",
        ),
    ) { book ->
        assertEquals("保留书名", book.title)
        assertEquals("保留作者", book.author)
        assertEquals(listOf("OPS/nav.xhtml", "Text/a.htm", "Text/b.xhtml"), book.chapters.map { it.path })
        assertEquals(EpubTocSource.Nav, book.tocSource)
        assertEquals(EpubDocumentTarget(1, "Text/a.htm", "start"), book.toc.single().target)
        assertEquals("OPS/images/cover.png", book.coverPath)
        assertEquals(listOf(EpubFontRef("OPS/fonts/book.ttf", "font/ttf")), book.fonts)
        assertEquals(listOf("OPS/css/book.css"), book.loadChapter(1).styleSheets.map { it.path })
        assertEquals(1, book.loadChapter(1).spineIndex)
    }

    @Test
    fun absentOrEntirelyInvalidSpineAlsoScansUnlistedChapters() {
        for (spine in listOf("", "<spine><itemref idref=\"unknown\"/></spine>")) {
            withOpenedBook(
                mapOf(
                    "META-INF/container.xml" to container("OPS/book.opf"),
                    "OPS/book.opf" to "<package><metadata><title>保留元数据</title></metadata><manifest/>$spine</package>",
                    "Text/z.xhtml" to chapter("后章"),
                    "Text/a.xhtml" to chapter("前章"),
                ),
            ) { book ->
                assertEquals("保留元数据", book.title)
                assertEquals(listOf("Text/a.xhtml", "Text/z.xhtml"), book.chapters.map { it.path })
            }
        }
    }

    @Test
    fun ambiguousMissingSpinePathIsRetainedWithoutGuessingByFilename() = withOpenedBook(
        mapOf(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to """
                <package><metadata/><manifest>
                  <item id="chapter" href="missing/chapter.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="chapter"/></spine></package>
            """.trimIndent(),
            "OPS/else/chapter.xhtml" to chapter("One"),
            "BOOK/other/chapter.xhtml" to chapter("Two"),
        ),
    ) { book ->
        assertEquals(listOf("OPS/missing/chapter.xhtml"), book.chapters.map { it.path })
        assertFailsWith<IOException> { book.loadChapter(0) }
    }

    @Test
    fun uniqueSameDirectoryFilenameWinsAmongPackageWideDuplicates() = withOpenedBook(
        mapOf(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to """
                <package><metadata/><manifest>
                  <item id="chapter" href="missing/chapter.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="chapter"/></spine></package>
            """.trimIndent(),
            "OPS/chapter.xhtml" to chapter("Preferred"),
            "Elsewhere/chapter.xhtml" to chapter("Other"),
        ),
    ) { book ->
        assertEquals(listOf("OPS/chapter.xhtml"), book.chapters.map { it.path })
        assertEquals("OPS/chapter.xhtml", book.loadChapter(0).path)
    }

    @Test
    fun missingContainerChoosesFirstCentralDirectoryOpfBeforeLexicalOrLocalHeaderOrder() =
        withCentralDirectoryBook(
            entries = orderedRecoveryEntries(),
            centralOrder = listOf("Z/first.opf", "A/later.opf", "Text/chapter.xhtml"),
        ) { book ->
            assertEquals("目录首包", book.title)
            assertEquals(listOf("Text/chapter.xhtml"), book.chapters.map { it.path })
            assertEquals("Text/chapter.xhtml", book.loadChapter(0).path)
        }

    @Test
    fun opfCandidatesUseOkioPathNamesAndExcludeDirectoryEntries() {
        for (preferredPath in listOf("./OEBPS/content.opf", "/OEBPS/content.opf")) {
            withCentralDirectoryBook(
                entries = linkedMapOf(
                    "A/other.opf" to packageWithChapter("other", "其他包", "../Text/chapter.xhtml"),
                    preferredPath to packageWithChapter("preferred", "固定候选", "../Text/chapter.xhtml"),
                    "Text/chapter.xhtml" to chapter("原文"),
                ),
                centralOrder = listOf("A/other.opf", preferredPath, "Text/chapter.xhtml"),
            ) { book ->
                assertEquals("固定候选", book.title)
                assertEquals(listOf("Text/chapter.xhtml"), book.chapters.map { it.path })
            }
        }
        withCentralDirectoryBook(
            entries = orderedRecoveryEntries() + ("OEBPS/content.opf/" to ""),
            centralOrder = listOf("OEBPS/content.opf/", "Z/first.opf", "A/later.opf", "Text/chapter.xhtml"),
        ) { book -> assertEquals("目录首包", book.title) }
    }

    @Test
    fun eocdArchiveCommentPreservesCentralDirectoryOpfOrder() = withCentralDirectoryBook(
        entries = orderedRecoveryEntries(),
        centralOrder = listOf("Z/first.opf", "A/later.opf", "Text/chapter.xhtml"),
        comment = "保留归档注释与尾部长度".repeat(32),
    ) { book -> assertEquals("目录首包", book.title) }

    @Test
    fun zip64CentralDirectoryPreservesOrderWithSentinelsAndOptionalLocator() {
        // ZIP64 尾记录在普通 EOCD 字段未溢出时也必须生效。
        for (mode in listOf(RecoveryZip64.Sentinels, RecoveryZip64.LocatorOnly)) {
            withCentralDirectoryBook(
                entries = orderedRecoveryEntries(),
                centralOrder = listOf("Z/first.opf", "A/later.opf", "Text/chapter.xhtml"),
                zip64 = mode,
                comment = "ZIP64 归档注释",
            ) { book ->
                assertEquals("目录首包", book.title)
                assertEquals("Text/chapter.xhtml", book.loadChapter(0).path)
            }
        }
    }

    @Test
    fun footnoteCandidatesPreferLiteralDirectKeyAndKeepItsDecodedPrefixAsLaterCandidate() {
        withOpenedBook(
            mapOf(
                "META-INF/container.xml" to container("OPS/book.opf"),
                "OPS/book.opf" to packageWithChapter("chapter", "书", "Text/chapter.xhtml"),
                "OPS/Text/chapter.xhtml" to chapter("正文"),
                "literal#card?rev=1.png" to "literal bytes",
                "literal" to "prefix decoy",
            ),
        ) { book ->
            assertEquals(
                listOf("literal#card?rev=1.png", "literal"),
                book.footnoteImageCandidates("literal#card?rev=1.png"),
            )
        }

        withOpenedBook(
            mapOf(
                "META-INF/container.xml" to container("OPS/book.opf"),
                "OPS/book.opf" to packageWithChapter("chapter", "书", "Text/chapter.xhtml"),
                "OPS/Text/chapter.xhtml" to chapter("正文"),
                "literal" to "prefix decoy",
            ),
        ) { book -> assertEquals(listOf("literal"), book.footnoteImageCandidates("literal#card?rev=1.png")) }
    }

    @Test
    fun footnoteCandidatesUseOriginalHrefDirectoriesForMissingNonlinearAndRepeatedSlots() {
        val hrefs = (0..64).map { index ->
            when (index) {
                0 -> "Slots/missing/chapter.xhtml"
                1 -> "Slots/nonlinear/chapter.xhtml"
                2, 3 -> "Slots/repeated/chapter.xhtml"
                64 -> "Slots/late/chapter.xhtml"
                else -> "Slots/$index/chapter.xhtml"
            }
        }
        val manifest = hrefs.mapIndexed { index, href ->
            "<item id=\"slot$index\" href=\"$href\" media-type=\"application/xhtml+xml\"/>"
        }.joinToString("\n")
        val spine = hrefs.indices.joinToString("\n") { index ->
            "<itemref idref=\"slot$index\"${if (index == 1) " linear=\"no\"" else ""}/>"
        }
        val entries = linkedMapOf(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to "<package><metadata/><manifest>$manifest</manifest><spine>$spine</spine></package>",
        )
        for (index in 1..64) entries[hrefs[index]] = chapter("章$index")
        entries["Slots/missing/missing.png"] = "missing-slot image"
        entries["Elsewhere/missing.png"] = "missing decoy"
        entries["Slots/nonlinear/nonlinear.png"] = "nonlinear-slot image"
        entries["Elsewhere/nonlinear.png"] = "nonlinear decoy"
        entries["Slots/repeated/repeated.png"] = "repeated-slot image"
        entries["Elsewhere/repeated.png"] = "repeated decoy"
        entries["Slots/late/late.png"] = "slot-65 image"
        entries["Elsewhere/late.png"] = "slot-65 decoy"

        withOpenedBook(entries) { book ->
            assertEquals(listOf("Slots/missing/missing.png"), book.footnoteImageCandidates("missing.png"))
            assertEquals(listOf("Slots/nonlinear/nonlinear.png"), book.footnoteImageCandidates("nonlinear.png"))
            assertEquals(listOf("Slots/repeated/repeated.png"), book.footnoteImageCandidates("repeated.png"))
            assertEquals(emptyList(), book.footnoteImageCandidates("late.png"))
        }
    }

    @Test
    fun recoveredManifestAndScannedChaptersKeepTheirSpecifiedSourceHrefDirectories() {
        withOpenedBook(
            mapOf(
                "META-INF/container.xml" to container("OPS/book.opf"),
                "OPS/book.opf" to """
                    <package><metadata/><manifest>
                      <item id="chapter" href="  Text/chapter.xhtml  " media-type="application/xhtml+xml"/>
                    </manifest><spine/></package>
                """.trimIndent(),
                "Elsewhere/chapter.xhtml" to chapter("清单恢复章"),
                "Text/card.png" to "manifest href directory",
                "Elsewhere/card.png" to "manifest decoy",
            ),
        ) { book ->
            assertEquals(listOf("Text/card.png"), book.footnoteImageCandidates("card.png"))
        }

        withOpenedBook(
            mapOf(
                "META-INF/container.xml" to container("book.opf"),
                "book.opf" to "<package><metadata/><manifest/><spine/></package>",
                "Text/chapter.xhtml" to chapter("扫描恢复章"),
                "Text/cover.png" to "opf-relative scan directory",
                "Elsewhere/cover.png" to "scan decoy",
            ),
        ) { book ->
            assertEquals(listOf("Text/cover.png"), book.footnoteImageCandidates("cover.png"))
        }

        withOpenedBook(
            mapOf(
                "Text/chapter.xhtml" to chapter("无OPF扫描章"),
                "Text/cover.png" to "root-relative scan directory",
                "Elsewhere/cover.png" to "scan decoy",
            ),
        ) { book ->
            assertEquals(listOf("Text/cover.png"), book.footnoteImageCandidates("cover.png"))
        }
    }
}

private fun orderedRecoveryEntries(): Map<String, String> = linkedMapOf(
    "A/later.opf" to packageWithChapter("later", "名称首包", "../Text/chapter.xhtml"),
    "Z/first.opf" to packageWithChapter("first", "目录首包", "../Text/chapter.xhtml"),
    "Text/chapter.xhtml" to chapter("目录顺序原文"),
)

private enum class RecoveryZip64 { None, Sentinels, LocatorOnly }

private fun withCentralDirectoryBook(
    entries: Map<String, String>,
    centralOrder: List<String>,
    zip64: RecoveryZip64 = RecoveryZip64.None,
    comment: String = "",
    test: (EpubBook) -> Unit,
) {
    val bytes = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            for ((path, text) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.encodeToByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()
    val revised = reorderRecoveryDirectory(bytes, centralOrder, zip64, comment)
    val file = java.nio.file.Files.createTempFile("epub-recovery-order-", ".epub").toString().toPath()
    try {
        FileSystem.SYSTEM.write(file) { write(revised) }
        val book = EpubBook.open(file)
        try {
            test(book)
        } finally {
            book.close()
        }
    } finally {
        FileSystem.SYSTEM.delete(file)
    }
}

private fun reorderRecoveryDirectory(
    bytes: ByteArray,
    centralOrder: List<String>,
    zip64: RecoveryZip64,
    comment: String,
): ByteArray {
    // 只重排中央目录；局部头顺序和压缩载荷保持 ZipOutputStream 的原始输出。
    val end = Buffer().write(bytes, bytes.size - 22, 22)
    assertEquals(0x06054b50, end.readIntLe())
    end.skip(4L)
    val count = end.readShortLe().toInt() and 0xffff
    assertEquals(count, end.readShortLe().toInt() and 0xffff)
    val size = end.readIntLe()
    val offset = end.readIntLe()
    val source = Buffer().write(bytes, offset, size)
    val records = linkedMapOf<String, ByteArray>()
    repeat(count) {
        val header = source.readByteArray(46L)
        val fields = Buffer().write(header)
        assertEquals(0x02014b50, fields.readIntLe())
        fields.skip(24L)
        val nameLength = fields.readShortLe().toInt() and 0xffff
        val extraLength = fields.readShortLe().toInt() and 0xffff
        val commentLength = fields.readShortLe().toInt() and 0xffff
        val name = source.readByteArray(nameLength.toLong())
        val remainder = source.readByteArray((extraLength + commentLength).toLong())
        records[name.decodeToString()] = header + name + remainder
    }
    assertTrue(source.exhausted())
    assertEquals(records.keys, centralOrder.toSet())
    val output = Buffer().write(bytes, 0, offset)
    centralOrder.forEach { output.write(records.getValue(it)) }
    if (zip64 != RecoveryZip64.None) appendRecoveryZip64(output, count, size, offset)
    val sentinels = zip64 == RecoveryZip64.Sentinels
    val commentBytes = comment.encodeToByteArray()
    output.writeIntLe(0x06054b50).writeShortLe(0).writeShortLe(0)
        .writeShortLe(if (sentinels) 0xffff else count).writeShortLe(if (sentinels) 0xffff else count)
        .writeIntLe(if (sentinels) -1 else size).writeIntLe(if (sentinels) -1 else offset)
        .writeShortLe(commentBytes.size).write(commentBytes)
    return output.readByteArray()
}

private fun appendRecoveryZip64(output: Buffer, count: Int, size: Int, offset: Int) {
    val recordOffset = output.size
    output.writeIntLe(0x06064b50).writeLongLe(44L).writeShortLe(45).writeShortLe(45)
        .writeIntLe(0).writeIntLe(0).writeLongLe(count.toLong()).writeLongLe(count.toLong())
        .writeLongLe(size.toLong()).writeLongLe(offset.toLong())
    output.writeIntLe(0x07064b50).writeIntLe(0).writeLongLe(recordOffset).writeIntLe(1)
}

private fun withOpenedBook(entries: Map<String, String>, test: (EpubBook) -> Unit) =
    withEpubArchiveFile(entries.mapValues { it.value.encodeToByteArray() }) { path ->
        val book = EpubBook.open(path)
        try {
            test(book)
        } finally {
            book.close()
        }
    }

private fun container(path: String) =
    "<container><rootfiles><rootfile full-path=\"$path\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>"

private fun packageWithChapter(id: String, title: String, href: String) =
    "<package><metadata><title>$title</title></metadata><manifest><item id=\"$id\" href=\"$href\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"$id\"/></spine></package>"

private fun chapter(text: String) = "<html><body><p>$text</p></body></html>"

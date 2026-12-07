package dev.composeepub.demo.library

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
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

class TxtRuleStoreTest {
    @Test
    fun `JSON规则往返保留中文引号和默认字段且读取不创建文件`() = withDirectory { root ->
        val directory = root / "library"
        val store = TxtRuleStore(directory)
        assertEquals(emptyList(), store.load())
        assertFalse(FileSystem.SYSTEM.exists(directory))

        val rules = listOf(
            TxtChapterRule("zh-1", "第一卷「甲」", "^第[一二三]+章 .+$", "^第[一二三]+卷$", autoEnabled = true),
            TxtChapterRule("en-2", "章节 \"手动\" 😀", "^Chapter\\s+\\d+$", caseSensitive = false),
        )
        rules.forEach { store.save(it) }

        assertEquals(rules, store.load())
        assertEquals(rules, TxtRuleStore(directory).load())
        val json = FileSystem.SYSTEM.read(directory / "txt-rules.json") { readUtf8() }
        assertTrue(json.startsWith("["))
        assertFalse(json.contains("{ "))

        val oldFormat = "[{\"id\":\"old\",\"name\":\"旧规则\",\"pattern\":\"^第\\\\d+章$\"}]"
        FileSystem.SYSTEM.write(directory / "txt-rules.json") { writeUtf8(oldFormat) }
        assertEquals(listOf(TxtChapterRule("old", "旧规则", "^第\\d+章$")), store.load())
        assertEquals(oldFormat, FileSystem.SYSTEM.read(directory / "txt-rules.json") { readUtf8() })
    }

    @Test
    fun `名称章节正则分卷正则和空行匹配都在保存前拒绝`() = withDirectory { root ->
        val store = TxtRuleStore(root / "library")
        val invalid = listOf(
            rule(name = "  "),
            rule(pattern = "["),
            rule(pattern = " "),
            rule(pattern = "a*"),
            rule(volumePattern = "("),
            rule(volumePattern = "^$"),
            rule(id = " "),
        )

        invalid.forEach { assertFailsWith<TxtChapterRuleException> { store.save(it) } }
        assertTrue(store.load().isEmpty())
        assertFalse(FileSystem.SYSTEM.exists(root / "library" / "txt-rules.json"))
    }

    @Test
    fun `按ID更新删除并切换自动状态且重复操作不覆写文件`() = withDirectory { root ->
        val directory = root / "library"
        val store = TxtRuleStore(directory)
        val original = rule()
        val other = rule(id = "other", name = "另一个", pattern = "^第\\d+回$")
        store.save(original)
        store.save(other)

        val updated = original.copy(name = "更新名称", autoEnabled = true)
        assertEquals(updated, store.save(updated))
        assertEquals(listOf(updated, other), store.load())
        assertEquals(updated.copy(autoEnabled = false), store.setAutoEnabled(original.id, false))
        assertEquals(false, store.load().first().autoEnabled)
        assertFailsWith<TxtChapterRuleException> { store.setAutoEnabled("missing", true) }

        val path = directory / "txt-rules.json"
        val beforeDelete = FileSystem.SYSTEM.read(path) { readByteArray() }
        store.delete("missing")
        assertEquals(beforeDelete.toList(), FileSystem.SYSTEM.read(path) { readByteArray() }.toList())
        store.delete(other.id)
        store.delete(other.id)
        assertEquals(listOf(updated.copy(autoEnabled = false)), TxtRuleStore(directory).load())
        store.delete(original.id)
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun `损坏JSON在读取保存和删除时都保留原文件`() = withDirectory { root ->
        val directory = root / "library"
        FileSystem.SYSTEM.createDirectories(directory)
        val path = directory / "txt-rules.json"
        val corrupt = "[{\"id\":\"lost\",\"pattern\":]"
        FileSystem.SYSTEM.write(path) { writeUtf8(corrupt) }
        val store = TxtRuleStore(directory)

        assertFailsWith<IOException> { store.load() }
        assertFailsWith<IOException> { store.save(rule()) }
        assertFailsWith<IOException> { store.delete("lost") }
        assertEquals(corrupt, FileSystem.SYSTEM.read(path) { readUtf8() })
        assertFalse(FileSystem.SYSTEM.exists(directory / "txt-rules.json.tmp"))
    }

    @Test
    fun `显式null布尔值与重复字段作为损坏JSON拒绝且不改原文件`() = withDirectory { root ->
        val directory = root / "library"
        FileSystem.SYSTEM.createDirectories(directory)
        val path = directory / "txt-rules.json"
        val store = TxtRuleStore(directory)
        val invalidFiles = listOf(
            "[{\"id\":\"a\",\"name\":\"规则\",\"pattern\":\"^第1章$\",\"caseSensitive\":null}]",
            "[{\"id\":\"a\",\"name\":\"规则\",\"pattern\":\"^第1章$\",\"autoEnabled\":null}]",
            "[{\"id\":\"a\",\"id\":\"b\",\"name\":\"规则\",\"pattern\":\"^第1章$\"}]",
        )

        for (invalid in invalidFiles) {
            FileSystem.SYSTEM.write(path) { writeUtf8(invalid) }
            assertFailsWith<IOException> { store.load() }
            assertEquals(invalid, FileSystem.SYSTEM.read(path) { readUtf8() })
        }
    }

    @Test
    fun `原子替换失败时旧规则和临时文件保持完整`() = withDirectory { root ->
        val directory = root / "library"
        var failPublish = false
        val files = object : ForwardingFileSystem(FileSystem.SYSTEM) {
            override fun atomicMove(source: Path, target: Path) {
                if (failPublish && target == directory / "txt-rules.json") throw IOException("模拟存储已满")
                super.atomicMove(source, target)
            }
        }
        val store = TxtRuleStore(directory, files)
        val original = rule()
        store.save(original)
        val path = directory / "txt-rules.json"
        val bytes = FileSystem.SYSTEM.read(path) { readByteArray() }
        failPublish = true

        assertFailsWith<IOException> { store.save(original.copy(name = "未提交")) }
        assertFailsWith<IOException> { store.delete(original.id) }
        assertEquals(bytes.toList(), FileSystem.SYSTEM.read(path) { readByteArray() }.toList())
        assertEquals(listOf(original), TxtRuleStore(directory).load())
        assertFalse(FileSystem.SYSTEM.exists(directory / "txt-rules.json.tmp"))
    }

    @Test
    fun `并发保存通过同一互斥锁保留每条规则`() = withDirectory { root ->
        val store = TxtRuleStore(root / "library")
        (0 until 24).map { index ->
            async(Dispatchers.Default) {
                store.save(rule(id = "rule-$index", name = "第${index}条", pattern = "^第${index}章$"))
            }
        }.awaitAll()

        assertEquals(24, store.load().size)
        assertEquals((0 until 24).map { "rule-$it" }.toSet(), store.load().map { it.id }.toSet())
    }

    @Test
    fun `预览只返回完整原始标题并将分卷优先标记且保留unicode`() {
        val rule = TxtChapterRule(
            id = "preview",
            name = "中英文规则",
            pattern = "(?:第\\s*[一二]+\\s*章.*|Chapter \\d+.*)",
            volumePattern = "^第[一二]+卷$",
        )
        val preview = previewTxtChapters(
            listOf("序言\n 第十章 不匹配\n第①卷", "第 一 卷", "第 一 章：你好，世界！\nChapter 2 — café 😀"),
            rule,
        )

        assertEquals(listOf("第 一 章：你好，世界！", "Chapter 2 — café 😀"), preview.titles)
        assertEquals(2, preview.chapterCount)
        assertEquals(0, preview.volumeCount)
        assertEquals(listOf(2, 2), preview.headings.map { it.textIndex })
        assertEquals(listOf(0, 1), preview.headings.map { it.lineIndex })

        val withVolume = previewTxtChapters(listOf("第一卷\n第 一 章"), rule)
        assertEquals(listOf("第一卷", "第 一 章"), withVolume.titles)
        assertEquals(1, withVolume.volumeCount)
        assertEquals(1, withVolume.chapterCount)
        assertTrue(withVolume.headings.first().isVolume)
    }

    @Test
    fun `预览不匹配子串和空行且无结果明确`() {
        val preview = previewTxtChapters(
            listOf("前缀 第三章", "第3章后缀", "", "   ", "普通正文"),
            rule(pattern = "^第\\d+章$"),
        )

        assertTrue(preview.noMatches)
        assertEquals(0, preview.chapterCount)
        assertTrue(preview.titles.isEmpty())
    }

    @Test
    fun `规则选项关闭大小写敏感但仍要求整行匹配`() {
        val preview = previewTxtChapters(
            listOf("chapter 1", "prefix Chapter 2", "CHAPTER 3"),
            rule(pattern = "^Chapter \\d+$", caseSensitive = false),
        )

        assertEquals(listOf("chapter 1", "CHAPTER 3"), preview.titles)
    }

    private fun rule(
        id: String = "default",
        name: String = "章节规则",
        pattern: String = "^第\\d+章$",
        volumePattern: String? = null,
        caseSensitive: Boolean = true,
        autoEnabled: Boolean = false,
    ) = TxtChapterRule(id, name, pattern, volumePattern, caseSensitive, autoEnabled)

    private fun withDirectory(test: suspend CoroutineScope.(Path) -> Unit) = runBlocking {
        val root = Files.createTempDirectory("txt-rules-test-").toString().toPath()
        try {
            test(root)
        } finally {
            FileSystem.SYSTEM.deleteRecursively(root)
        }
    }
}

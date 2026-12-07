package dev.composeepub.demo.library

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM

private const val MAX_TXT_RULE_FILE_BYTES = 4 * 1024 * 1024

/** 单个应用实例共享此存储；只维护书库目录下的个人规则，不接触书籍文件。 */
internal class TxtRuleStore(
    private val directory: Path,
    private val files: FileSystem = FileSystem.SYSTEM,
) {
    private val mutex = Mutex()
    private val path = directory / "txt-rules.json"

    /** 缺失时返回空列表；读取不会创建目录或迁移、覆盖损坏文件。 */
    suspend fun load(): List<TxtChapterRule> = withContext(Dispatchers.IO) {
        mutex.withLock { read() }
    }

    suspend fun save(rule: TxtChapterRule): TxtChapterRule = withContext(Dispatchers.IO) {
        mutex.withLock {
            rule.validate()
            val current = read()
            val index = current.indexOfFirst { it.id == rule.id }
            if (index < 0) publish(current + rule)
            else if (current[index] != rule) publish(current.toMutableList().apply { set(index, rule) })
            rule
        }
    }

    suspend fun delete(id: String): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = read()
            val remaining = current.filterNot { it.id == id }
            if (remaining.size != current.size) publish(remaining)
        }
    }

    suspend fun setAutoEnabled(id: String, enabled: Boolean): TxtChapterRule = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = read()
            val rule = current.firstOrNull { it.id == id } ?: throw TxtChapterRuleException("章节规则不存在")
            val updated = rule.copy(autoEnabled = enabled)
            if (updated != rule) publish(current.map { if (it.id == id) updated else it })
            updated
        }
    }

    private fun read(): List<TxtChapterRule> {
        if (!files.exists(path)) return emptyList()
        val size = files.metadata(path).size ?: throw IOException("无法读取章节规则文件")
        if (size > MAX_TXT_RULE_FILE_BYTES) throw IOException("章节规则文件超过 4 MiB；原文件已保留")
        return try {
            val json = files.read(path) { readByteArray() }.decodeToString(throwOnInvalidSequence = true)
            TxtRulesJsonReader(json).read()
        } catch (_: IllegalArgumentException) {
            throw IOException("章节规则文件含有无效文本或规则；原文件已保留")
        }
    }

    private suspend fun publish(rules: List<TxtChapterRule>) {
        val bytes = encodeTxtRules(rules).encodeToByteArray()
        if (bytes.size > MAX_TXT_RULE_FILE_BYTES) throw IOException("章节规则文件超过 4 MiB")
        currentCoroutineContext().ensureActive()
        files.createDirectories(directory)
        val temporary = directory / "txt-rules.json.tmp"
        try {
            files.write(temporary) { write(bytes) }
            currentCoroutineContext().ensureActive()
            files.atomicMove(temporary, path)
        } finally {
            files.delete(temporary, mustExist = false)
        }
    }
}

// 当前公共依赖没有 JSON 库；只编解码个人规则的数组、对象及字符串/布尔/null 字段。
private fun encodeTxtRules(rules: List<TxtChapterRule>): String = buildString {
    append('[')
    rules.forEachIndexed { index, rule ->
        if (index > 0) append(',')
        append("{\"id\":").jsonString(rule.id)
        append(",\"name\":").jsonString(rule.name)
        append(",\"pattern\":").jsonString(rule.pattern)
        append(",\"volumePattern\":")
        if (rule.volumePattern == null) append("null") else jsonString(rule.volumePattern)
        append(",\"caseSensitive\":").append(rule.caseSensitive)
        append(",\"autoEnabled\":").append(rule.autoEnabled).append('}')
    }
    append(']')
}

private fun StringBuilder.jsonString(value: String): StringBuilder {
    append('"')
    value.forEach { char ->
        when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ' || char.isSurrogate()) {
                append("\\u").append(char.code.toString(16).padStart(4, '0'))
            } else append(char)
        }
    }
    return append('"')
}

private class TxtRulesJsonReader(private val json: String) {
    private var position = 0

    fun read(): List<TxtChapterRule> {
        expect('[')
        val rules = mutableListOf<TxtChapterRule>()
        val ids = mutableSetOf<String>()
        if (!consume(']')) {
            do {
                val rule = rule()
                if (!ids.add(rule.id)) invalid()
                rules.add(rule)
            } while (consume(','))
            expect(']')
        }
        whitespace()
        if (position != json.length) invalid()
        return rules.toList()
    }

    private fun rule(): TxtChapterRule {
        expect('{')
        val fields = mutableMapOf<String, Any?>()
        if (!consume('}')) {
            do {
                val key = string()
                if (key !in fieldNames || fields.containsKey(key)) invalid()
                expect(':')
                fields[key] = value()
            } while (consume(','))
            expect('}')
        }
        val volume = fields["volumePattern"]
        if (volume != null && volume !is String) invalid()
        return TxtChapterRule(
            id = fields["id"] as? String ?: invalid(),
            name = fields["name"] as? String ?: invalid(),
            pattern = fields["pattern"] as? String ?: invalid(),
            volumePattern = volume as? String,
            caseSensitive = boolean(fields, "caseSensitive", true),
            autoEnabled = boolean(fields, "autoEnabled", false),
        ).also { it.validate() }
    }

    private fun boolean(fields: Map<String, Any?>, key: String, default: Boolean): Boolean =
        if (key !in fields) default else fields[key] as? Boolean ?: invalid()

    private fun value(): Any? {
        whitespace()
        return when (json.getOrNull(position)) {
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> invalid()
        }
    }

    private fun literal(text: String, value: Any?): Any? {
        if (!json.startsWith(text, position)) invalid()
        position += text.length
        return value
    }

    private fun string(): String {
        expect('"')
        return buildString {
            while (position < json.length) {
                when (val char = json[position++]) {
                    '"' -> return@buildString
                    '\\' -> append(escape())
                    else -> {
                        if (char < ' ') invalid()
                        append(char)
                    }
                }
            }
            invalid()
        }
    }

    private fun escape(): Char = when (val char = json.getOrNull(position++)) {
        '"', '\\', '/' -> char
        'b' -> '\b'
        'f' -> '\u000c'
        'n' -> '\n'
        'r' -> '\r'
        't' -> '\t'
        'u' -> {
            if (position + 4 > json.length) invalid()
            var code = 0
            repeat(4) { code = code * 16 + (json[position++].digitToIntOrNull(16) ?: invalid()) }
            code.toChar()
        }
        else -> invalid()
    }

    private fun expect(char: Char) {
        if (!consume(char)) invalid()
    }

    private fun consume(char: Char): Boolean {
        whitespace()
        if (json.getOrNull(position) != char) return false
        position++
        return true
    }

    private fun whitespace() {
        while (json.getOrNull(position) in listOf(' ', '\t', '\r', '\n')) position++
    }

    private fun invalid(): Nothing = throw IOException("章节规则 JSON 结构无效；原文件已保留")

    private companion object {
        val fieldNames = setOf("id", "name", "pattern", "volumePattern", "caseSensitive", "autoEnabled")
    }
}

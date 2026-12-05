package dev.composeepub.demo.capture.interactive

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal object CaptureBundle {
    val fonts = listOf("SourceHanSerifSC-Regular.otf", "SourceHanSerifSC-Bold.otf", "SourceHanSansSC-Regular.otf", "SourceHanSansSC-Bold.otf")
    private val inputNames = setOf("request.json", "input.epub") + fonts
    fun root(context: Context) = File(context.cacheDir, "epub-capture")
    fun identity(context: Context) = context.assets.open("interactive-capture-build.json").bufferedReader().use { JSONObject(it.readText()) }

    fun importInput(context: Context, input: InputStream) {
        val temporary = File(context.cacheDir, "interactive-import-${UUID.randomUUID()}")
        check(temporary.mkdir()) { "无法建立隔离导入目录" }
        try {
            extract(input, temporary)
            val request = JSONObject(File(temporary, "request.json").readText())
            validateRequest(request, identity(context))
            val hashes = JSONObject()
            inputNames.sorted().forEach { hashes.put(it, digest(File(temporary, it))) }
            File(temporary, "input-hashes.json").writeText(hashes.toString(2))
            val root = root(context)
            clearParagraphProbe(context)
            deletePrivateTree(root)
            check(temporary.renameTo(root)) { "无法发布导入输入" }
        } finally {
            deletePrivateTree(temporary)
        }
    }

    private fun extract(input: InputStream, directory: File) {
        val names = mutableSetOf<String>()
        var total = 0L
        ZipInputStream(input.buffered()).use { zip ->
            var entry = zip.nextEntry
            val buffer = ByteArray(64 * 1024)
            while (entry != null) {
                val name = entry.name
                require(name in inputNames && names.add(name) && !entry.isDirectory) { "ZIP 含额外、重复、目录或路径条目：$name" }
                val limit = if (name == "request.json") 64L * 1024 else (if (name == "input.epub") 256L else 64L) * 1024 * 1024
                var size = 0L
                File(directory, name).outputStream().use { output ->
                    var count = zip.read(buffer)
                    while (count != -1) {
                        size += count
                        total += count
                        require(size <= limit && total <= 512L * 1024 * 1024) { "ZIP 展开大小超过限制" }
                        output.write(buffer, 0, count)
                        count = zip.read(buffer)
                    }
                }
                require(size > 0) { "ZIP 不接受空文件：$name" }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        require(names == inputNames) { "输入 ZIP 必须恰含 request.json、input.epub 和四款 SourceHan 字体" }
    }

    private fun validateRequest(request: JSONObject, identity: JSONObject) {
        val fields = setOf("name", "width", "height", "fontSize", "checkoutHead", "productionSourceSha256", "captureSourceSha256")
        require(request.keys().asSequence().toSet() == fields) { "request.json 字段不正确" }
        val name = request.get("name") as? String ?: error("name 须为字符串")
        require(name.length in 1..200 && name.endsWith(".epub", ignoreCase = true) && name.none { it == '/' || it == '\\' || it == '\u0000' }) { "EPUB 名称不正确" }
        for (key in listOf("width", "height")) {
            val number = request.get(key)
            require((number is Int || number is Long) && (number as Number).toLong() in 1L..2048L) { "$key 须为 1–2048 的整数" }
        }
        val size = request.get("fontSize") as? Number ?: error("fontSize 须为数值")
        require(size.toDouble().isFinite() && size.toDouble() in 1.0..128.0) { "fontSize 不正确" }
        for (key in listOf("checkoutHead", "productionSourceSha256", "captureSourceSha256")) {
            require(request.get(key) == identity.getString(key)) { "$key 与当前构建不符，请重新打包输入" }
        }
    }

    fun export(context: Context, output: OutputStream) {
        val root = root(context)
        require(existingNonLink(root) && root.isDirectory) { "采集根目录缺失或不安全" }
        require(File(root, "interactive-result.json").isFile || File(root, "system-start-attempt.json").isFile) { "尚未运行采集器或尝试系统入口" }
        val names = mutableListOf("request.json")
        for (name in listOf("build-identity.json", "interactive-result.json", "system-start-attempt.json", "layout.json", "installed-formal-apk.json", "installed-formal-base.apk")) {
            if (existingNonLink(File(root, name))) names.add(name)
        }
        names.addAll(root.listFiles().orEmpty().filter { it.name.matches(Regex("s[0-9]{3,}-p[0-9]{3,}\\.png")) }.map { it.name })
        val layout = File(root, "layout.json")
        if (layout.isFile) {
            val checked = checkedFile(root, "layout.json")
            require(checked.length() in 1L..(64L * 1024 * 1024)) { "布局 JSON 为空或超限" }
            names.addAll(paragraphProbePngs(JSONObject(checked.readText())))
        }
        require(names.size == names.toSet().size) { "导出白名单含重复路径" }
        val files = names.map { checkedFile(root, it) }
        require(files.all { it.length() in 1L..((if (it.extension in listOf("png", "apk")) 256L else 64L) * 1024 * 1024) }) { "结果文件为空或超限" }
        require(files.sumOf { it.length() } <= 2048L * 1024 * 1024) { "导出体积超过 2 GiB" }
        ZipOutputStream(output.buffered()).use { zip ->
            names.zip(files).forEach { (name, file) ->
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    private fun paragraphProbePngs(layout: JSONObject): List<String> {
        val engine = layout.optJSONObject("engine") ?: return emptyList()
        if (!engine.has("productionParagraphGenericProbe")) return emptyList()
        val probe = engine.getJSONObject("productionParagraphGenericProbe")
        if (probe.getString("status") in listOf("unsupported", "error")) return emptyList()
        val rows = probe.getJSONArray("records")
        require(probe.getString("status") == "recorded" && probe.getInt("sampleCount") == 132 && rows.length() == 132) { "真实段落探针 132 条记录不完整" }
        val names = mutableListOf<String>()
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            require(row.getInt("index") == index) { "真实段落探针记录下标重复或不连续" }
            for ((branch, prefix) in listOf("production" to "q", "independentGeneric" to "g")) {
                val name = row.getJSONObject(branch).getJSONObject("pixels").getString("png")
                require(name == "paragraph-generic-probe/$prefix-$index.png" && name !in names) { "真实段落 PNG 路径越界、重复或与矩阵不符" }
                names.add(name)
            }
        }
        return names
    }

    /** 仅删除本包固定探针目录中的 q/g 0..131 普通文件；预检全部条目后才删除。 */
    fun clearParagraphProbe(context: Context) {
        val root = root(context)
        if (!existingNonLink(root)) return
        require(root.isDirectory) { "采集根路径不是普通目录" }
        val directory = File(root, "paragraph-generic-probe")
        if (!existingNonLink(directory)) return
        require(directory.isDirectory) { "探针路径不是普通目录" }
        val children = requireNotNull(directory.listFiles()) { "无法枚举探针目录" }
        for (file in children) {
            val match = Regex("[qg]-(0|[1-9][0-9]{0,2})\\.png").matchEntire(file.name)
            require(match != null && match.groupValues[1].toInt() in 0..131) { "探针目录含非本工具生成的条目：${file.name}" }
            checkedFile(root, "paragraph-generic-probe/${file.name}")
        }
        children.forEach { check(it.delete()) { "无法删除旧探针 PNG" } }
        check(directory.delete()) { "无法删除已清空的旧探针目录" }
    }

    internal fun checkedFile(root: File, name: String): File {
        require(existingNonLink(root) && root.isDirectory) { "采集根目录缺失或不安全" }
        var file = root
        for (part in name.split('/')) {
            require(part.isNotEmpty() && part != "." && part != ".." && '\\' !in part) { "证据路径越界" }
            file = File(file, part)
            require(existingNonLink(file)) { "证据文件或目录缺失：$name" }
        }
        require(file.isFile && file.canonicalFile == File(root.canonicalFile, name)) { "证据路径不是根目录内普通文件：$name" }
        return file
    }

    private fun existingNonLink(file: File): Boolean = try {
        require(!OsConstants.S_ISLNK(Os.lstat(file.path).st_mode)) { "拒绝符号链接：${file.name}" }
        true
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
        false
    }

    /** 仅供替换本包 capture 根或自建导入临时树；每层先 lstat，绝不跟随链接。 */
    private fun deletePrivateTree(file: File) {
        if (!existingNonLink(file)) return
        if (file.isDirectory) {
            requireNotNull(file.listFiles()) { "无法枚举本包旧输入目录" }.forEach(::deletePrivateTree)
        }
        check(file.delete()) { "无法清理本隔离包的旧输入：${file.name}" }
    }

    fun digest(file: File): String {
        val result = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var count = input.read(buffer)
            while (count != -1) {
                result.update(buffer, 0, count)
                count = input.read(buffer)
            }
        }
        return result.digest().joinToString("") { "%02x".format(it) }
    }
}

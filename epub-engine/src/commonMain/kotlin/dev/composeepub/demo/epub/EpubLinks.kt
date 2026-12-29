package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.position.ChapterCfiIndex

enum class EpubLinkKind { Link, Footnote, Endnote, Backlink }

/** 引用位置保留原始 DOM 路径，标签文字不包含生成内容。 */
data class EpubLink(
    val sourcePath: List<Int>,
    val href: String?,
    val label: String,
    val kind: EpubLinkKind,
    val inlineNote: String? = null,
)

/** 不在 spine 中的脚注文档没有可翻页的章节索引或 CFI。 */
data class EpubLinkDestination(
    val path: String,
    val fragment: String?,
    val chapterIndex: Int?,
    val cfi: String?,
)

/** 弹窗实际呈现的脚注段落与行内 CSS 快照。 */
data class EpubFootnoteDisplayContent(val paragraphs: List<EpubFootnoteParagraph>) {
    val text: String get() = paragraphs.joinToString("\n") { paragraph ->
        paragraph.runs.joinToString("") { it.text }
    }
}

data class EpubFootnoteParagraph(val style: CssStyle, val runs: List<EpubFootnoteRun>)

data class EpubFootnoteRun(
    val text: String,
    val style: CssStyle,
)

/** 注文结构保留作者标签与属性，供同一 CSS 引擎计算样式。 */
data class EpubFootnote(
    val kind: EpubLinkKind,
    val text: String,
    val imagePaths: List<String>,
    val root: EpubElement,
    val definitionPath: List<Int>?,
    /** 仅链接注释保留原目标章；显示准备沿原始路径计算整章样式，不重解析 DOM。 */
    val sourceChapter: EpubChapter? = null,
    /** 弹窗请求内生成的显示副本；原文、图片路径与链接来源保持不变。 */
    val displayText: String? = null,
    /** 与显示副本同时生成的 CSS 段落/runs；无样式的直接注释可继续走旧文本路径。 */
    val displayContent: EpubFootnoteDisplayContent? = null,
    /** 仅直接注释的请求内上下文；不冒充链接定义章或改变原注文。 */
    internal val directReferenceChapter: EpubChapter? = null,
    internal val directNoteText: String? = null,
)

data class EpubResolvedLink(
    val reference: EpubLink,
    val destination: EpubLinkDestination?,
    val footnote: EpubFootnote?,
)

internal fun readEpubLinks(chapter: EpubChapter, checkCancellation: () -> Unit = {}): List<EpubLink> =
    collectLinks(chapter, null, checkCancellation)

internal fun EpubLink.localNoteTarget(chapterPath: String): String? {
    if (kind != EpubLinkKind.Footnote && kind != EpubLinkKind.Endnote) return null
    val target = href?.let { resolveEpubDocumentReference(chapterPath, it) } ?: return null
    return target.fragment.takeIf { target.path == chapterPath }
}

private fun collectLinks(
    chapter: EpubChapter, localFragments: MutableSet<String>?, checkCancellation: () -> Unit,
): List<EpubLink> = buildList {
    val ids = mutableMapOf<String, EpubLinkKind?>()
    val definitionTargets = mutableMapOf<Int, String>()
    val path = mutableListOf<Int>()
    fun visit(element: EpubElement, insideDefinition: Boolean) {
        checkCancellation()
        if (localFragments != null && element.tag == "a") element.attributes["name"]?.let(localFragments::add)
        element.noteLink(path, insideDefinition, checkCancellation)?.let { link ->
            if (insideDefinition) link.localNoteTarget(chapter.path)?.let { definitionTargets[size] = it }
            add(link)
        }
        val ignored = element.tag in ignoredNoteTags
        val id = element.attributes["id"]
        val xmlId = element.attributes["xml:id"]
        val definition = if (!ignored && !insideDefinition || id != null || xmlId != null) {
            element.definitionKind()
        } else null
        // 普通元素也占用首次出现的 ID，避免后续同名脚注覆盖目标。
        if (id != null && id !in ids) ids[id] = definition
        if (xmlId != null && xmlId !in ids) ids[xmlId] = definition
        if (ignored) return
        val childInsideDefinition = insideDefinition || definition != null
        for ((index, child) in element.children.withIndex()) {
            checkCancellation()
            if (child is EpubElement) {
                path += index
                visit(child, childInsideDefinition)
                path.removeAt(path.lastIndex)
            }
        }
    }
    visit(chapter.root, false)
    localFragments?.addAll(ids.keys)
    resolveNoteKinds(chapter, ids, definitionTargets, checkCancellation)
}

private fun MutableList<EpubLink>.resolveNoteKinds(
    chapter: EpubChapter, ids: Map<String, EpubLinkKind?>, definitionTargets: Map<Int, String>,
    checkCancellation: () -> Unit,
) {
    // 有些书把返回正文的链接也标成 noteref。收齐 ID 后再判断，保留指向另一条注文的引用。
    for ((index, target) in definitionTargets) {
        checkCancellation()
        if (target in ids && ids[target] == null) {
            this[index] = this[index].copy(kind = EpubLinkKind.Backlink, inlineNote = null)
        }
    }
    for (index in indices) {
        checkCancellation()
        val link = this[index]
        if (link.kind != EpubLinkKind.Link) continue
        val kind = chapter.inferredNoteKind(link, ids) ?: continue
        this[index] = link.copy(kind = kind)
    }
    checkCancellation()
}

private fun EpubChapter.inferredNoteKind(link: EpubLink, ids: Map<String, EpubLinkKind?>): EpubLinkKind? {
    noteReferenceKinds[link.sourcePath]?.takeUnless { it == EpubLinkKind.Link }?.let { return it }
    val target = link.href?.let { resolveEpubDocumentReference(path, it) } ?: return null
    return if (target.path == path) ids[target.fragment] else null
}

/** 部分转换器把文件名写进片段，漏掉文件名前缀，并在两端分别重复 note 和 noteBack。 */
private val fileNoteFragment = Regex("""#([A-Za-z0-9_-]+\.xhtml)_(note|noteBack)_([0-9]+)""")

private data class FileNote(val file: String, val type: String, val number: String) {
    val opposite get() = if (type == "note") "noteBack" else "note"
    val destination get() = "x$file#x${file}_${opposite}_$number"
}

private fun EpubLink.fileNote(): FileNote? {
    val (file, type, number) = fileNoteFragment.matchEntire(href ?: return null)?.destructured ?: return null
    return FileNote(file, type, number)
}

private fun EpubChapter.fileNoteGroups(
    links: List<EpubLink>, localFragments: Set<String>, checkCancellation: () -> Unit,
): Map<FileNote, List<EpubLink>> {
    val name = path.substringAfterLast('/')
    val groups = mutableMapOf<FileNote, MutableList<EpubLink>>()
    for (link in links) {
        checkCancellation()
        if (link.kind != EpubLinkKind.Link || link.href?.drop(1) in localFragments) continue
        val key = link.fileNote() ?: continue
        if (noteReferenceId(link.sourcePath, checkCancellation) != "${name}_${key.type}_${key.number}") continue
        groups.getOrPut(key) { mutableListOf() }.add(link)
    }
    return groups.filter { (key, parts) ->
        checkCancellation()
        parts.joinToString("") { it.label } == "[${key.number}]"
    }
}

/** 仅接受两端文件、锚点编号和完整可见注号都互相对应的链接。 */
private fun EpubChapter.pairedFileNotes(
    groups: Map<FileNote, List<EpubLink>>, checkCancellation: () -> Unit,
    cache: LinkedDocumentCache?, load: (String) -> EpubChapter?,
): MutableMap<List<Int>, EpubLinkKind> {
    val kinds = mutableMapOf<List<Int>, EpubLinkKind>()
    for ((file, keys) in groups.keys.groupBy { it.file }) {
        checkCancellation()
        val target = resolveEpubDocumentReference(path, "x$file") ?: continue
        if (target.path == path) continue
        val other = load(target.path) ?: continue
        val fragments = mutableSetOf<String>()
        val links = collectLinks(other, fragments, checkCancellation)
        val reverse = other.fileNoteGroups(links, fragments, checkCancellation)
        var hasNotes = false
        for (key in keys) {
            checkCancellation()
            val back = FileNote(path.substringAfterLast('/').drop(1), key.opposite, key.number)
            if (back !in reverse) continue
            val kind = if (key.type == "note") EpubLinkKind.Footnote else EpubLinkKind.Backlink
            if (kind == EpubLinkKind.Footnote) hasNotes = true
            for (part in groups.getValue(key)) kinds[part.sourcePath] = kind
        }
        // 复用配对时已收集的回链，首次点击也无需重扫整份注释文档。
        if (hasNotes) cache?.noteIndex(other, checkCancellation, links)
    }
    return kinds
}

/** 弱注号只在真实目标也具有冻结注释特征时分类，正文手势可直接使用该结果。 */
internal fun linkedEpubNoteKinds(
    chapter: EpubChapter, adjacent: (Int) -> String?, checkCancellation: () -> Unit,
    cache: LinkedDocumentCache?, loadDocument: (String, LinkedDocumentCache?) -> EpubChapter?,
): Map<List<Int>, EpubLinkKind> {
    val documents = mutableMapOf<String, EpubChapter?>(chapter.path to chapter)
    val fragments = if (chapter.path.substringAfterLast('/').startsWith('x')) mutableSetOf<String>() else null
    val links = collectLinks(chapter, fragments, checkCancellation)
    val groups = fragments?.let { chapter.fileNoteGroups(links, it, checkCancellation) }.orEmpty()
    val kinds = chapter.pairedFileNotes(groups, checkCancellation, cache) { path ->
        documents.getOrPut(path) { loadDocument(path, cache) }
    }
    chapter.pairSplitNotes(links, kinds, checkCancellation) { step ->
        adjacent(step)?.let { path -> documents.getOrPut(path) { loadDocument(path, cache) } }
    }
    for (reference in links) {
        checkCancellation()
        if (reference.kind != EpubLinkKind.Link || reference.sourcePath in kinds) continue
        val target = reference.href?.let { resolveEpubDocumentReference(chapter.path, it) } ?: continue
        val fragment = target.fragment?.takeIf(String::isNotEmpty) ?: continue
        val document = documents.getOrPut(target.path) { loadDocument(target.path, null) } ?: continue
        val noteTarget = resolveNoteTarget(chapter, document, reference, fragment, checkCancellation) ?: continue
        val pair = chapter.pairedNoteKind(reference, document, noteTarget.path, checkCancellation)
        if (pair != null) {
            kinds[reference.sourcePath] = pair
            continue
        }
        val note = linkedFootnote(document, noteTarget.path, reference,
            chapter.isHeuristicNoteReference(reference, checkCancellation), checkCancellation) ?: continue
        kinds[reference.sourcePath] = note.kind
    }
    checkCancellation()
    return kinds
}

// 部分转换器拆章后把整组注号和回链分别重定向到本章同一插图和注释标题。
private fun EpubChapter.splitMarkers(
    links: List<EpubLink>, definitions: Boolean, check: () -> Unit,
): Map<String, List<Int>> {
    val prefix = if (definitions) "note_" else "noteBack_"
    val markers = mutableMapOf<String, List<Int>>()
    var shared: String? = null
    for (link in links) {
        check()
        if (link.kind != EpubLinkKind.Link || !link.label.startsWith('[')) continue
        val chain = root.elementChain(link.sourcePath, check) ?: continue
        val id = chain.last().attributes["id"] ?: continue
        if (!id.startsWith(prefix)) continue
        val number = id.removePrefix(prefix)
        if (number.isEmpty() || !number.all(Char::isDigit) || link.label != "[$number]") return emptyMap()
        if (definitions) {
            if (!chain.startsNoteParagraph() || chain.none { it.attributes["data-chapter-title"] == "注释" }) return emptyMap()
        } else if (chain.none { it.tag == "sup" || "super" in it.classTokens() }) return emptyMap()
        val href = link.href ?: return emptyMap()
        if (shared != null && shared != href || markers.put(number, link.sourcePath) != null) return emptyMap()
        shared = href
    }
    if (markers.size < 2) return emptyMap()
    val target = resolveEpubDocumentReference(path, shared ?: return emptyMap()) ?: return emptyMap()
    if (target.path != path || target.fragment.isNullOrEmpty()) return emptyMap()
    val anchor = root.elementChain(root.findFragmentPath(target.fragment, check), check)?.last() ?: return emptyMap()
    val valid = if (definitions) anchor.rawNoteText(check) == "注释"
        else anchor.tag == "img" || anchor.children.any { it is EpubElement && it.tag == "img" }
    return if (valid) markers else emptyMap()
}

private fun EpubChapter.pairSplitNotes(
    links: List<EpubLink>, kinds: MutableMap<List<Int>, EpubLinkKind>, check: () -> Unit,
    adjacent: (Int) -> EpubChapter?,
) {
    for (definitions in listOf(false, true)) {
        val local = splitMarkers(links, definitions, check)
        if (local.isEmpty()) continue
        val other = adjacent(if (definitions) -1 else 1) ?: continue
        if (other.path.substringBeforeLast('/', "") != path.substringBeforeLast('/', "")) continue
        val remote = other.splitMarkers(readEpubLinks(other, check), !definitions, check)
        if (local.keys != remote.keys) continue
        for (marker in local.values) kinds[marker] = if (definitions) EpubLinkKind.Backlink else EpubLinkKind.Footnote
    }
}

internal fun EpubChapter.splitNoteParagraphs(check: () -> Unit): MutableSet<List<Int>> {
    val hidden = mutableSetOf<List<Int>>()
    for ((path, kind) in noteReferenceKinds) {
        check()
        if (kind != EpubLinkKind.Backlink) continue
        val chain = root.elementChain(path, check) ?: continue
        if (chain.last().attributes["id"]?.startsWith("note_") != true || !chain.startsNoteParagraph() ||
            chain.none { it.attributes["data-chapter-title"] == "注释" }) continue
        val parent = path.dropLast(2)
        val start = path[parent.size]
        for (index in chain[parent.size].noteParagraphs(start, check)) hidden += parent + index
    }
    return hidden
}

/** 仅合并紧邻、同类且没有新锚点的续段，插图和下一条注释都是边界。 */
private fun EpubElement.noteParagraphs(start: Int, check: () -> Unit): IntRange {
    val first = children[start] as EpubElement
    val name = first.attributes["class"] ?: return start..start
    var end = start
    for (index in start + 1 until children.size) {
        check()
        val child = children[index]
        if (child is EpubText && child.text.isBlank()) continue
        if (child !is EpubElement || child.tag != "p" || child.attributes["class"] != name ||
            child.children.any { it is EpubElement && it.tag == "a" }) break
        end = index
    }
    return start..end
}

/** 仅在弹窗副本中把多段注文组成一组。导航和正文继续使用原始 DOM 路径。 */
private fun EpubChapter.splitFootnote(path: List<Int>, marker: EpubLink, check: () -> Unit): EpubFootnote? {
    val chain = root.elementChain(path, check) ?: return null
    if (!chain.startsNoteParagraph()) return null
    val parent = chain[chain.lastIndex - 2]
    val start = path[path.lastIndex - 1]
    val range = parent.noteParagraphs(start, check)
    if (range.last == start) return linkedFootnote(this, path, marker, false, check)
    val group = EpubElement("div", mapOf("role" to "doc-footnote"), parent.children.slice(range))
    val definition = path.dropLast(1)
    var node = group
    for (depth in definition.indices.reversed()) {
        check()
        val owner = chain[depth]
        val children = owner.children.toMutableList()
        children[definition[depth]] = node
        node = owner.copy(children = children)
    }
    return linkedFootnote(copy(root = node), definition, marker, false, check)
}

private fun EpubBook.splitNoteHref(source: EpubChapter, link: EpubLink, check: () -> Unit): String? {
    if (source.noteReferenceKinds[link.sourcePath] != EpubLinkKind.Footnote) return null
    val id = source.noteReferenceId(link.sourcePath, check) ?: return null
    if (!id.startsWith("noteBack_") || link.label != "[${id.removePrefix("noteBack_")}]") return null
    val target = resolveEpubDocumentReference(source.path, link.href ?: return null) ?: return null
    if (target.path != source.path) return null
    val anchor = source.root.elementChain(source.root.findFragmentPath(target.fragment, check), check)?.last() ?: return null
    if (anchor.tag != "img" && anchor.children.none { it is EpubElement && it.tag == "img" }) return null
    val next = chapters.getOrNull(chapters.indexOfFirst { it.path == source.path } + 1) ?: return null
    return next.path.substringAfterLast('/') + "#note_" + id.removePrefix("noteBack_")
}

/** 无语义类名时，要求上标、段首同号回链和双向目标同时成立，避免普通数字跳转被吞。 */
private fun EpubChapter.pairedNoteKind(
    reference: EpubLink, document: EpubChapter, target: List<Int>, checkCancellation: () -> Unit,
): EpubLinkKind? {
    val mapped = !noteNumber.matches(reference.label)
    if (mapped && !mappedNoteLabel.matches(reference.label)) return null
    val source = root.elementChain(reference.sourcePath, checkCancellation) ?: return null
    val destination = document.root.elementChain(target, checkCancellation) ?: return null
    val other = if (destination.last().isEmptyAnchor()) {
        val parent = destination.dropLast(1)
        val link = parent.lastOrNull()?.children?.getOrNull(target.last() + 1) as? EpubElement ?: return null
        if (link.tag != "a") return null
        parent + link
    } else destination.withNoteAnchor(checkCancellation) ?: return null
    val anchor = other.last()
    val href = anchor.attributes["href"] ?: return null
    val back = resolveEpubDocumentReference(document.path, href) ?: return null
    val id = back.fragment ?: return null
    if (mapped) {
        val number = anchorNumber.find(id)?.value ?: return null
        if (anchorNumber.find(anchor.attributes["id"].orEmpty())?.value != number) return null
    }
    if (back.path != path || anchor.rawNoteText(checkCancellation) != reference.label) return null
    val previous = source.getOrNull(source.lastIndex - 1)?.children
        ?.getOrNull(reference.sourcePath.last() - 1) as? EpubElement
    val adjacentId = previous?.takeIf { it.isEmptyAnchor() }?.attributes?.get("id")
    if (source.last().attributes["id"] != id && adjacentId != id) {
        val parent = source.dropLast(1)
        if (parent.lastOrNull()?.attributes?.get("id") != id ||
            parent.withNoteAnchor(checkCancellation)?.last() !== source.last()) return null
    }
    return when {
        source.isSuperscript() && other.startsNoteParagraph() -> EpubLinkKind.Footnote
        other.isSuperscript() && source.startsNoteParagraph() -> EpubLinkKind.Backlink
        else -> null
    }
}

/** 转换后的电子书可能把定位 ID 放在注号外层或注文段落，仍只接受首个非空节点为链接的结构。 */
private fun List<EpubElement>.withNoteAnchor(checkCancellation: () -> Unit): List<EpubElement>? {
    val node = last()
    if (node.tag == "a") return this
    if (node.tag !in setOf("p", "small", "sup", "span")) return null
    val first = node.children.firstOrNull {
        checkCancellation()
        it !is EpubText || it.text.isNotBlank()
    } as? EpubElement ?: return null
    return if (first.tag == "a") this + first else null
}

// 部分书将定位锚点和可点击的注号拆成两个相邻的 a 元素。
private fun EpubElement.isEmptyAnchor() =
    tag == "a" && "id" in attributes && "href" !in attributes && children.isEmpty()

private fun List<EpubElement>.isSuperscript() =
    any { it.tag == "sup" } || last().children.any {
        it is EpubElement && (it.tag == "sup" || it.tag == "span" && "super" in it.classTokens())
    }

private fun List<EpubElement>.startsNoteParagraph(): Boolean {
    val paragraph = getOrNull(lastIndex - 1) ?: return false
    if (paragraph.tag != "p") return false
    val first = paragraph.children.indexOfFirst { it !is EpubText || it.text.isNotBlank() }
    if (first < 0) return false
    val index = if ((paragraph.children[first] as? EpubElement)?.isEmptyAnchor() == true) first + 1 else first
    return index < paragraph.children.lastIndex && paragraph.children[index] === last()
}

internal fun resolveEpubLink(
    book: EpubBook, source: EpubChapter, reference: EpubLink, checkCancellation: () -> Unit = {},
    cache: LinkedDocumentCache? = null,
): EpubResolvedLink {
    checkCancellation()
    val fileNote = reference.fileNote()?.takeIf {
        source.noteReferenceKinds[reference.sourcePath] == EpubLinkKind.Footnote &&
            source.root.findFragmentPath(reference.href?.drop(1), checkCancellation).isEmpty()
    }
    val split = book.splitNoteHref(source, reference, checkCancellation)
    val linked = (fileNote?.destination ?: split ?: reference.href)?.let { book.linkedDocument(source, it, cache, checkCancellation) }
    val marker = fileNote?.let { reference.copy(label = "[${it.number}]") } ?: reference
    val target = linked?.let { (chapter, fragment) ->
        fragment?.takeIf(String::isNotEmpty)?.let { resolveNoteTarget(source, chapter, reference, it, checkCancellation) }
    }
    checkCancellation()
    val footnote = when {
        reference.kind == EpubLinkKind.Backlink -> null
        target == null && reference.kind == EpubLinkKind.Footnote && reference.inlineNote == null ->
            source.root.elementChain(reference.sourcePath, checkCancellation)?.last()?.fallbackNote()
        reference.inlineNote != null -> directFootnote(reference, source, checkCancellation)
        split != null && linked != null && target != null -> linked.first.splitFootnote(target.path, marker, checkCancellation)
        linked != null && target != null -> linkedFootnote(linked.first, target.path, marker,
            source.isHeuristicNoteReference(reference, checkCancellation), checkCancellation)
        else -> null
    }
    checkCancellation()
    val destination = linked?.let { (chapter, fragment) ->
        val index = book.chapters.indexOfFirst { it.path == chapter.path }.takeIf { it >= 0 }
        val recovered = target?.takeIf { it.recovered && footnote != null && reference.inlineNote == null }
        EpubLinkDestination(chapter.path, recovered?.fragment ?: fragment.takeUnless { recovered != null }, index,
            index?.let {
                val cfi = ChapterCfiIndex(chapter)
                if (recovered != null) cfi.pointAt(recovered.path) else cfi.cfiForFragmentWithCancellation(fragment, checkCancellation)
            })
    }
    checkCancellation()
    return EpubResolvedLink(marker, destination, footnote)
}

private fun linkedFootnote(
    chapter: EpubChapter, path: List<Int>, reference: EpubLink, heuristic: Boolean, checkCancellation: () -> Unit,
): EpubFootnote? {
    val chain = chapter.root.elementChain(path, checkCancellation) ?: return null
    val semantic = chain.indexOfLast { it.definitionKind() != null }
    val note = reference.kind == EpubLinkKind.Footnote || reference.kind == EpubLinkKind.Endnote
    if (semantic < 0 && !note && !(heuristic && noteContainerDepth(chain, checkCancellation) != null)) return null
    val block = chain.indexOfLast { it.tag in noteBlockTags }
    val depth = when {
        semantic >= 0 && (!chain[semantic].isNoteGroup() || block <= semantic) -> semantic
        block >= 0 -> block
        else -> chain.lastIndex
    }
    val root = chain[depth].withoutBacklinks(checkCancellation)
    val kind = if (semantic >= 0) checkNotNull(chain[semantic].definitionKind())
        else if (note) reference.kind else EpubLinkKind.Footnote
    return EpubFootnote(kind, root.noteText(reference.label, checkCancellation = checkCancellation),
        root.noteImages(chapter.path, checkCancellation), root, path.take(depth), sourceChapter = chapter)
}

private data class NoteTarget(val path: List<Int>, val fragment: String?, val recovered: Boolean)

/** 只在 href 指定的真实文档内恢复；无 ID 的定义仍以原始路径定位。 */
private fun resolveNoteTarget(
    source: EpubChapter, chapter: EpubChapter, reference: EpubLink, fragment: String, checkCancellation: () -> Unit,
): NoteTarget? {
    val exact = chapter.root.findFragmentPath(fragment, checkCancellation)
    if (exact.isNotEmpty()) return NoteTarget(exact, fragment, false)
    val path = chapter.root.findNotePath(checkCancellation) {
        it.attributes["id"]?.trim()?.equals(fragment, ignoreCase = true) == true
    } ?: source.noteReferenceId(reference.sourcePath, checkCancellation)?.let { id ->
        chapter.root.findBacklinkNote(id, checkCancellation)
    } ?: chapter.root.findNotePath(checkCancellation) {
        (it.tag == "li" || it.tag == "p" && it.classTokens().any { name -> "footnote" in name }) &&
            noteLabelPrefixes(reference.label).any(it.rawNoteText(checkCancellation)::startsWith)
    } ?: return null
    val element = chapter.root.elementChain(path, checkCancellation)?.last() ?: return null
    return NoteTarget(path, element.attributes["id"]?.trim()?.takeIf(String::isNotEmpty), true)
}

private fun EpubElement.findNotePath(
    checkCancellation: () -> Unit, matches: (EpubElement) -> Boolean,
): List<Int>? {
    val path = mutableListOf<Int>()
    fun visit(node: EpubElement): Boolean {
        checkCancellation()
        if (matches(node)) return true
        for ((index, child) in node.children.withIndex()) {
            checkCancellation()
            if (child !is EpubElement) continue
            path += index
            if (visit(child)) return true
            path.removeAt(path.lastIndex)
        }
        return false
    }
    return if (visit(this)) path.toList() else null
}

private fun EpubElement.findBacklinkNote(id: String, checkCancellation: () -> Unit): List<Int>? {
    var anchor: List<Int>? = null
    val owner = findNotePath(checkCancellation) { element ->
        if (element.attributes["id"].isNullOrBlank()) false else {
            anchor = element.findNotePath(checkCancellation) { node ->
                val href = node.attributes["href"].orEmpty().trim()
                node !== element && node.tag == "a" && (href == "#$id" || href.endsWith("#$id"))
            }
            anchor != null
        }
    } ?: return null
    val path = owner + checkNotNull(anchor)
    val chain = elementChain(path, checkCancellation) ?: return null
    val container = noteContainerDepth(chain, checkCancellation) ?: chain.lastIndex
    for (depth in container downTo 0) {
        checkCancellation()
        if (chain[depth].tag == "body") break
        if (!chain[depth].attributes["id"].isNullOrBlank()) return path.take(depth)
    }
    return path.take(container)
}

private fun noteContainerDepth(chain: List<EpubElement>, checkCancellation: () -> Unit): Int? {
    for (depth in chain.lastIndex downTo maxOf(0, chain.size - 6)) {
        checkCancellation()
        val node = chain[depth]
        if (node.tag == "body") break
        val classes = node.classTokens()
        val semantics = node.hasSemantics(noteContainerSemantics) || classes.any {
            "footnote" in it || "endnote" in it || "rearnote" in it || it == "noteref" || it == "doc-noteref"
        }
        if (semantics || node.isNoteParagraph(classes)) return depth
        if (node.tag in setOf("aside", "li", "p", "dd", "td", "blockquote", "section") &&
            (epubNoteLikeId.matches(node.attributes["id"].orEmpty().trim().lowercase()) ||
                node.findNotePath(checkCancellation) { it !== node && it.isBacklink() } != null)) return depth
    }
    return null
}

private fun EpubChapter.noteReferenceId(path: List<Int>, checkCancellation: () -> Unit): String? {
    val chain = root.elementChain(path, checkCancellation) ?: return null
    chain.last().attributes["id"]?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
    val parent = chain.getOrNull(chain.lastIndex - 1) ?: return null
    for (index in path.last() - 1 downTo 0) {
        checkCancellation()
        val sibling = parent.children[index]
        if (sibling is EpubText && sibling.text.isBlank()) continue
        if (sibling !is EpubElement || sibling.tag != "a" || "href" in sibling.attributes ||
            sibling.children.any { it !is EpubText || it.text.isNotBlank() }) return null
        return sibling.attributes["id"]?.trim()?.takeIf(String::isNotEmpty)
    }
    return null
}

// 字形映射可能把〔一〕写成〔耀〕。仅在双向校验路径放宽注号，且两端锚点须带相同编号。
private val mappedNoteLabel = Regex("〔[〇\u4E00-\u9FFF]{1,3}〕")
private val anchorNumber = Regex("[0-9]+$")

private val noteNumber = Regex("^(?:[*＊†‡]|[\\[\\(（〔［【]?\\d+[\\]\\)）〕］】]?)$")

private fun EpubChapter.isHeuristicNoteReference(reference: EpubLink, checkCancellation: () -> Unit): Boolean =
    noteNumber.matches(reference.label) ||
        root.elementChain(reference.sourcePath, checkCancellation)?.dropLast(1)?.any { it.tag == "sup" } == true

private fun EpubElement.rawNoteText(checkCancellation: () -> Unit): String = buildString {
    fun visit(node: EpubNode) {
        checkCancellation()
        when (node) {
            is EpubText -> append(node.text)
            is EpubElement -> node.children.forEach(::visit)
        }
    }
    visit(this@rawNoteText)
}.replace("\uFFFC", "").replace(whitespace, " ").trim()

private fun noteLabelPrefixes(label: String): List<String> {
    val text = label.trim().takeIf(String::isNotEmpty) ?: return emptyList()
    val core = text.trimStart('(', '[', '（').trimEnd(')', ']', '）').trim()
    return (listOf(text) + if (core.isEmpty()) emptyList() else
        listOf(core, "($core)", "（$core）", "$core)", "$core）")).distinct()
}

private fun directFootnote(reference: EpubLink, chapter: EpubChapter, checkCancellation: () -> Unit): EpubFootnote {
    val direct = checkNotNull(chapter.root.elementChain(reference.sourcePath, checkCancellation)?.last()?.directNote())
    val parsed = Parser.htmlParser().parseEpubMarkup("<body>${direct.text.orEmpty()}</body>", chapter.path, checkCancellation)
    var root = checkNotNull(parsed.childNamed("html")?.childNamed("body"))
        .toEpubElement(chapter.path, 1, checkCancellation).withoutBacklinks(checkCancellation)
    direct.imageSource?.let { source ->
        // 这些脚注属性中的 file: 表示相对包内资源，不是宿主文件系统路径。
        val href = if (source.startsWith("file:", ignoreCase = true)) source.substring(5) else source
        root = root.copy(children = root.children + EpubElement("img", mapOf("src" to href), emptyList()))
    }
    return EpubFootnote(EpubLinkKind.Footnote, root.noteText(checkCancellation = checkCancellation),
        root.noteImages(chapter.path, checkCancellation), root, null,
        directReferenceChapter = chapter, directNoteText = direct.text)
}

private fun EpubElement.elementChain(path: List<Int>, checkCancellation: () -> Unit = {}): List<EpubElement>? {
    checkCancellation()
    val result = mutableListOf(this)
    var element = this
    for (index in path) {
        checkCancellation()
        element = element.children.getOrNull(index) as? EpubElement ?: return null
        result.add(element)
    }
    return result
}

private fun EpubElement.noteLink(path: List<Int>, insideDefinition: Boolean, checkCancellation: () -> Unit): EpubLink? {
    val href = if (tag == "a" || tag == "area") (attributes["href"] ?: attributes["xlink:href"])?.trim() else null
    val hasDirectAttributes = hasDirectNoteAttributes()
    if (href.isNullOrEmpty() && !hasDirectAttributes) return null
    val backlink = isBacklink()
    val direct = if (hasDirectAttributes && !backlink) parseDirectNote() else null
    if (href.isNullOrEmpty() && direct == null) return null
    val label = noteText(includeBacklinks = true, checkCancellation = checkCancellation)
        .replace("\uFFFC", "").replace(whitespace, " ").trim()
    // 定义内带正文摘录的回链不能反过来把正文段落当作脚注隐藏。
    if (backlink || insideDefinition && href?.startsWith("#") == true && direct != null) {
        return EpubLink(path.toList(), href, label, EpubLinkKind.Backlink)
    }
    val kind = when {
        hasSemantics(endnoteReferenceSemantics) -> EpubLinkKind.Endnote
        hasSemantics(footnoteReferenceSemantics) ||
            classTokens().any { "noteref" in it || "footnote" in it } -> EpubLinkKind.Footnote
        else -> EpubLinkKind.Link
    }
    // 多个注号可能共用整组注文作为 title。明确的脚注链接按 href 取单条定义及其 CSS。
    val linkedTitle = direct?.titleOnly == true && !href.isNullOrEmpty() && kind == EpubLinkKind.Footnote
    val inline = if (linkedTitle) null else direct?.text ?: direct?.imageSource
    val resolved = if (kind == EpubLinkKind.Link && direct != null) EpubLinkKind.Footnote else kind
    return EpubLink(path.toList(), href, label, resolved, inline)
}

// 数字注号既可指向注释段本身，也可指向段首的回链锚点。
internal fun EpubElement.isNoteParagraph(classes: List<String>) =
    tag == "p" && classes.any { it == "kindle-cn-note" || it == "fncontent" }

private fun EpubElement.definitionKind(): EpubLinkKind? {
    if (tag in nonDefinitionTags) return null
    val classes = classTokens()
    return when {
        hasSemantics(endnoteDefinitionSemantics) || classes.any { "endnote" in it } -> EpubLinkKind.Endnote
        isNoteParagraph(classes) || hasSemantics(footnoteDefinitionSemantics) || classes.any {
            it in definitionClasses || it == "footnote" && tag == "aside"
        } || attributes["id"]?.let { epubNoteLikeId.matches(it.trim().lowercase()) } == true -> EpubLinkKind.Footnote
        else -> null
    }
}

private fun EpubElement.isNoteGroup(): Boolean = hasSemantics(noteGroupSemantics) ||
    classTokens().any { it in noteGroupClasses }

private fun EpubElement.hasSemantics(names: Set<String>): Boolean = attributes.any { (key, value) ->
    if (key == "role") value.lowercase().let { it.startsWith("doc-") && it in names }
    else (key == "epub:type" || key.substringAfterLast(':') == "type" &&
        ("noteref" in value || "footnote" in value || "endnote" in value)) &&
        value.lowercase().split(whitespace).any { it in names }
}

private fun EpubElement.classTokens(): List<String> = attributes["class"]?.lowercase()?.split(whitespace).orEmpty()

private fun EpubElement.isBacklink(): Boolean = hasSemantics(backlinkSemantics) ||
    classTokens().any { it == "duokan-footnote-back" || it == "footnote-backref" }

/** 链接失效时只显示提示文字，不能把正文中的图片注号投影成注文。 */
private fun EpubElement.fallbackNote(): EpubFootnote? {
    if (tag != "a") return null
    val text = attributes["title"]?.trim()?.takeIf(String::isNotEmpty)
        ?: attributes["alt"]?.trim()?.takeIf { it.isNotEmpty() && "duokan-footnote" in classTokens() }
        ?: return null
    val root = EpubElement("body", emptyMap(), listOf(EpubText(text)))
    return EpubFootnote(EpubLinkKind.Footnote, text, emptyList(), root, null)
}

private data class DirectNote(val text: String?, val imageSource: String?, val titleOnly: Boolean)

private fun EpubElement.hasDirectNoteAttributes(): Boolean = attributes.keys.any { key ->
    val name = key.lowercase()
    name in directNoteAttributes || tag == "a" && name == "title" ||
        (tag == "img" || tag == "image") && (name == "alt" || name == "title")
}

private fun EpubElement.directNote(): DirectNote? =
    if (hasDirectNoteAttributes() && !isBacklink()) parseDirectNote() else null

private fun EpubElement.parseDirectNote(): DirectNote? {
    val attributes = attributes.mapKeys { it.key.lowercase() }
    val values = directNoteAttributes.mapNotNull { name ->
        attributes[name]?.trim()?.takeIf { it.isNotEmpty() }?.let { name to it }
    }
    val text = values.firstOrNull { (name, value) ->
        name !in directImageAttributes || !value.isNoteImageSource()
    }?.second
        ?: if (tag == "a") attributes["title"]?.trim()?.takeIf { it.isNotEmpty() }
        else if ((tag == "img" || tag == "image") && classTokens().any { "footnote" in it }) {
            listOfNotNull(attributes["alt"], attributes["title"]).firstOrNull { it.isNotBlank() }?.trim()
        } else null
    val image = values.firstOrNull { it.first in directImageAttributes && it.second.isNoteImageSource() }?.second
    return if (text != null || image != null) DirectNote(text, image, titleOnly = tag == "a" && values.isEmpty()) else null
}

private fun String.isNoteImageSource(): Boolean = startsWith("file:", ignoreCase = true) ||
    (!whitespace.containsMatchIn(this) && noteImageExtension.containsMatchIn(this))

private fun EpubElement.withoutBacklinks(checkCancellation: () -> Unit): EpubElement = copy(children = children.mapNotNull { child ->
    checkCancellation()
    when (child) {
        is EpubText -> child
        is EpubElement -> if (child.isBacklink() || child.tag in ignoredNoteTags) null else child.withoutBacklinks(checkCancellation)
    }
})

private fun EpubElement.noteText(
    label: String = "", includeBacklinks: Boolean = false, checkCancellation: () -> Unit = {},
): String {
    val text = StringBuilder()
    fun visit(node: EpubNode) {
        checkCancellation()
        if (node is EpubText) {
            text.append(node.text)
            checkCancellation()
            return
        }
        node as EpubElement
        if ((!includeBacklinks && node.isBacklink()) || node.tag in ignoredNoteTags) return
        if (node.tag == "br") text.append('\n')
        if (node.tag in noteBlockTags && text.isNotEmpty()) text.append('\n')
        for (child in node.children) visit(child)
        if (node.tag in noteBlockTags) text.append('\n')
    }
    visit(this)
    checkCancellation()
    var result = text.toString().split('\n').map { checkCancellation(); it.trim().replace(whitespace, " ") }
        .filter { checkCancellation(); it.isNotEmpty() }.joinToString("\n")
    checkCancellation()
    for (prefix in noteLabelPrefixes(label)) {
        if (result.startsWith(prefix)) { result = result.removePrefix(prefix).trim(); break }
    }
    if (label.isNotBlank()) result = result.replaceFirst(Regex("^[\\]\\)）:：、.]+"), "").trim()
    checkCancellation()
    return result
}

private fun EpubElement.noteImages(path: String, checkCancellation: () -> Unit): List<String> = buildList {
    fun visit(element: EpubElement) {
        checkCancellation()
        if (element.tag in setOf("img", "image")) {
            val href = element.attributes["src"] ?: element.attributes["href"] ?: element.attributes["xlink:href"]
            href?.trim()?.takeIf(String::isNotEmpty)?.let { add(resolveFootnoteImagePath(path, it)) }
        }
        for (child in element.children) {
            checkCancellation()
            if (child is EpubElement) visit(child)
        }
    }
    visit(this@noteImages)
}.distinct()

/** 脚注导出保留 query/# 的词法身份；资源索引只在随后读图时参与恢复。 */
internal fun resolveFootnoteImagePath(basePath: String, href: String): String {
    val decoded = decodeFootnoteImageUri(href)
    val directory = basePath.replace('\\', '/').substringBeforeLast('/', "")
    val joined = if (decoded.startsWith('/') || directory.isEmpty()) decoded else "$directory/$decoded"
    val segments = mutableListOf<String>()
    for (segment in joined.replace('\\', '/').trimStart('/').split('/')) when (segment) {
        "", "." -> Unit
        ".." -> if (segments.lastOrNull()?.let { it != ".." } == true) segments.removeAt(segments.lastIndex) else segments.add(segment)
        else -> segments.add(segment)
    }
    return segments.joinToString("/").ifEmpty { "." }
}

private fun decodeFootnoteImageUri(href: String): String {
    if ('%' !in href) return href
    require(href.none { it.code > 0x7f }) { "Illegal percent encoding in URI" }
    var index = 0
    while (index < href.length) {
        if (href[index] == '%') {
            require(href.getOrNull(index + 1)?.digitToIntOrNull(16) != null &&
                href.getOrNull(index + 2)?.digitToIntOrNull(16) != null) { "Invalid URL encoding" }
            index += 3
        } else index++
    }
    return decodeEpubResourceUrl(href) ?: href
}

private val whitespace = Regex("[\\s\\u00a0]+")
private val ignoredNoteTags = setOf("script", "style", "head", "noscript")
private val noteBlockTags = setOf("p", "div", "li", "aside", "section", "blockquote", "dd", "td", "ul", "ol")
internal val directNoteAttributes = listOf(
    "data-wr-footernote", "reader_footer_note", "js_readerfooternote", "data-reeden-footnote-body", "zy-footnote",
)
private val directImageAttributes = setOf("data-wr-footernote", "reader_footer_note", "js_readerfooternote", "zy-footnote")
private val noteImageExtension = Regex("\\.(?:apng|avif|bmp|gif|jpe?g|png|svg|webp)(?:[?#].*)?$", RegexOption.IGNORE_CASE)
private val nonDefinitionTags = setOf("a", "img", "image", "span", "sup", "sub")
private val endnoteReferenceSemantics = setOf("endnote", "rearnote", "doc-endnote")
private val footnoteReferenceSemantics = setOf("noteref", "footnote", "doc-noteref", "doc-footnote")
private val endnoteDefinitionSemantics = setOf("endnote", "endnotes", "rearnote", "doc-endnote", "doc-endnotes")
private val footnoteDefinitionSemantics = setOf("footnote", "footnotes", "doc-footnote")
private val noteContainerSemantics = footnoteDefinitionSemantics + endnoteDefinitionSemantics
private val noteGroupSemantics = setOf("footnotes", "endnotes", "doc-endnotes")
private val noteGroupClasses = setOf("footnotes", "endnotes", "duokan-footnote-content", "reeden-footnote-content")
private val backlinkSemantics = setOf("backlink", "doc-backlink")
private val definitionClasses = setOf(
    "duokan-footnote-content", "duokan-footnote-item", "reeden-footnote-content", "reeden-footnote-item",
    "qqreader-footnote", "zhangyue-footnote", "epub-footnote", "footnotes",
)

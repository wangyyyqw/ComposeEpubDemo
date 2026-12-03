package dev.composeepub.demo.epub

/** [chapterIndex] 可传给 [EpubBook.loadChapter]，[fragment] 是已解码的文档片段。 */
data class EpubDocumentTarget(val chapterIndex: Int, val path: String, val fragment: String? = null)

internal class EpubDocumentTargets(spine: List<EpubSpineItem>) {
    private val byPath = buildMap {
        for ((index, item) in spine.withIndex()) {
            getOrPut(item.path) { EpubDocumentTarget(index, item.path) }
        }
        for ((index, item) in spine.withIndex()) {
            getOrPut(item.declaredPath) { EpubDocumentTarget(index, item.path) }
        }
    }
    private val byLowercasePath = byPath.entries.groupBy({ it.key.lowercase() }, { it.value })
    private val byFileName = byPath.entries.groupBy({ it.key.substringAfterLast('/') }, { it.value })

    fun resolve(reference: EpubDocumentReference): EpubDocumentTarget? {
        val path = reference.path
        val target = byPath[path] ?: byLowercasePath[path.lowercase()]?.distinct()?.singleOrNull()
            ?: byFileName[path.substringAfterLast('/')]?.distinct()?.singleOrNull()
        return target?.copy(fragment = reference.fragment)
    }
}

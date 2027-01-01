package dev.composeepub.engine

/** 目录来源。缺少导航文档时由阅读顺序生成目录。 */
enum class EpubContentsSource { Nav, Ncx, Spine }

class EpubChapterInfo internal constructor(val index: Int, val path: String, val title: String?)

/** 目录项保留原有分组和锚点。纯分组的 chapterIndex 为空。 */
class EpubContentsEntry internal constructor(internal val entry: EpubTocEntry) {
    val title: String = entry.title
    val chapterIndex: Int? = entry.target?.chapterIndex
    val path: String? = entry.target?.path
    val fragment: String? = entry.target?.fragment
    val playOrder: Int? = entry.playOrder
    val children: List<EpubContentsEntry> = entry.children.map(::EpubContentsEntry)
}

/** 可在开书前读取的目录。章节按阅读顺序排列，目录项按导航文档顺序排列。 */
class EpubContents internal constructor(metadata: EpubMetadata) {
    val source: EpubContentsSource = when (metadata.tocSource) {
        EpubTocSource.Nav -> EpubContentsSource.Nav
        EpubTocSource.Ncx -> EpubContentsSource.Ncx
        EpubTocSource.Spine -> EpubContentsSource.Spine
    }
    val chapters: List<EpubChapterInfo> = metadata.chapters.mapIndexed { index, chapter ->
        EpubChapterInfo(index, chapter.path, chapter.title)
    }
    val entries: List<EpubContentsEntry> = metadata.toc.map(::EpubContentsEntry)
}

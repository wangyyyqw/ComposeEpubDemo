package dev.composeepub.engine

import dev.composeepub.demo.css.hasCssToken
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.hasEpubUriScheme
import dev.composeepub.demo.epub.resolveEpubPath

/** 仅提供书内资源键，播放、缩放及控制栏由宿主决定。 */
sealed class EpubMedia {
    class Image internal constructor(
        val resourcePath: String, val title: String?, val subtitle: String?,
    ) : EpubMedia()

    class Playback internal constructor(
        chapter: EpubChapter, node: EpubElement, val sources: List<EpubMediaSource>,
    ) : EpubMedia() {
        val video: Boolean = node.tag == "video"
        val title: String? = node.attributes["title"]
        val controls: Boolean = "controls" in node.attributes
        val previewImagePath: String? = chapter.resource(node.attributes[if (video) "poster" else "placeholder"])
        val activeImagePath: String? = if (video) null else chapter.resource(node.attributes["activestate"])
    }
}

/** 类型来自作者声明，未经解码验证。 */
class EpubMediaSource internal constructor(val resourcePath: String, val mediaType: String?)

private val whitespace = Regex("\\s+")

internal fun EpubChapter.mediaAt(sourcePath: List<Int>, page: EpubPage): EpubMedia? {
    var node = root
    var container: EpubElement? = null
    for (index in sourcePath) {
        val classes = node.attributes["class"]
        if (classes.hasCssToken("duokan-image-single") || classes.hasCssToken("duokan-image-gallery-cell")) {
            container = node
        }
        node = node.children.getOrNull(index) as? EpubElement ?: return null
    }
    return when (node.tag) {
        "img", "image", "object" -> {
            val fullPage = interactiveImagePath(page, sourcePath)
            if (node.tag == "img" && container != null) {
                val path = fullPage ?: resource(node.attributes["src"]) ?: return null
                imageDetails(container, node, path)
            } else fullPage?.let { EpubMedia.Image(it, null, null) }
        }
        "video" -> playback(node)
        "audio" -> if (node.attributes["class"].hasCssToken("duokan-audio")) playback(node) else null
        else -> null
    }
}

/** 按实际绘制的归档键取图，保留横竖屏切换时选择的 ~slim 变体。 */
private fun EpubChapter.interactiveImagePath(page: EpubPage, sourcePath: List<Int>): String? {
    val image = page.images.singleOrNull() ?: return null
    if (image.fullPagePaint == null || image.domPath != sourcePath) return null
    if (!spineProperties.interactiveFullScreen && !spineProperties.spreadLeft && !spineProperties.spreadRight) return null
    val key = image.resourcePath ?: return null
    return key.takeIf { !hasEpubUriScheme(it) && resourcePaths?.containsExact(it) == true }
}

private fun EpubChapter.resource(href: String?): String? {
    val value = href?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (resolveEpubPath(path, value) == null) return null
    return resourcePaths?.resolve(path, value)
}

private fun EpubChapter.playback(node: EpubElement): EpubMedia.Playback {
    val sources = buildList {
        fun addSource(element: EpubElement) {
            val path = resource(element.attributes["src"]) ?: return
            add(EpubMediaSource(path, element.attributes["type"]))
        }
        addSource(node)
        for (child in node.children) if (child is EpubElement && child.tag == "source") addSource(child)
    }
    return EpubMedia.Playback(this, node, sources)
}

private fun imageDetails(container: EpubElement, image: EpubElement, path: String): EpubMedia.Image {
    var last: EpubElement? = null
    var title: EpubElement? = null
    var subtitle: EpubElement? = null
    fun visit(node: EpubElement) {
        if (node.tag == "img") last = node
        val classes = node.attributes["class"]
        if (classes.hasCssToken("duokan-image-maintitle")) title = node
        if (classes.hasCssToken("duokan-image-subtitle")) subtitle = node
        for (child in node.children) if (child is EpubElement) visit(child)
    }
    visit(container)
    if (last !== image) return EpubMedia.Image(path, null, null)
    return EpubMedia.Image(path, title?.caption(), subtitle?.caption())
}

private fun EpubElement.caption(): String = buildString {
    fun collect(node: EpubElement) {
        for (child in node.children) when (child) {
            is EpubText -> append(child.text)
            is EpubElement -> if (child.tag == "br") append(' ') else collect(child)
        }
    }
    collect(this@caption)
}.trim().replace(whitespace, " ")

package dev.composeepub.demo.ui

import dev.composeepub.demo.css.AuthorRules
import dev.composeepub.demo.css.ChapterStyleOptions
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssStyleSheets
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.DEFAULT_FONT_SIZE
import dev.composeepub.demo.css.DEFAULT_LINE_HEIGHT
import dev.composeepub.demo.css.FootnoteStyleContext
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.prepareChapterStylesWithCancellation
import dev.composeepub.demo.css.prepareDirectFootnoteFallbackWithCancellation
import dev.composeepub.demo.css.prepareFootnotePopupWithCancellation
import dev.composeepub.demo.css.prepareStyles
import dev.composeepub.demo.epub.ChapterDocumentIndex
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubResolvedLink

internal class FootnoteDisplayPreparation(
    val resolved: EpubResolvedLink,
    val styled: StyledChapter?,
    val display: ReaderFootnoteDisplay? = null,
    val chapter: EpubChapter? = null,
)

internal class ReaderFootnotePreparation(
    private val book: EpubBook,
    private val authorRules: AuthorRules,
    private val contentCache: ReaderContentCache,
    private val fonts: BookFonts,
) {
    /** 链接注释沿用当前视口的章节样式；未变时直接复用分页缓存，避免每次弹窗重算整章。 */
    fun prepare(
        resolved: EpubResolvedLink, checkCancellation: () -> Unit, dialog: Boolean,
        viewport: CssViewport?, readerStyle: CssReaderStyle?,
    ): FootnoteDisplayPreparation {
        val note = resolved.footnote ?: return FootnoteDisplayPreparation(resolved, null)
        val loadResource: (String) -> ByteArray? = { path ->
            checkCancellation()
            book.readResource(path).also { checkCancellation() }
        }
        val chapter = note.directReferenceChapter ?: note.sourceChapter ?: return FootnoteDisplayPreparation(resolved, null)
        val styles = viewport?.let {
            val author = authorRules.read(chapter.styleSheets, viewport) {
                CssStyleSheets(chapter.resourcePaths, viewport, loadResource).readAuthor(chapter.styleSheets, checkCancellation)
            }
            FootnoteStyleContext(readerStyle, viewport, author)
        }
        if (note.directReferenceChapter != null) {
            val generated = note.directNoteText?.takeIf(String::isNotEmpty)?.let { text ->
                val popup = prepareFootnotePopupWithCancellation(chapter, resolved.reference.sourcePath,
                    styles, loadResource, checkCancellation)
                readerGeneratedFootnoteDisplay(popup?.root, text, checkCancellation, dialog)?.let { display ->
                    FootnoteDisplayPreparation(resolved.copy(footnote = note.copy(displayText = display.text,
                        displayContent = display.content)), popup, display, chapter)
                }
            }
            if (generated != null) return generated
            val styled = prepareDirectFootnoteFallbackWithCancellation(chapter,
                resolved.reference.sourcePath, styles, loadResource, checkCancellation)
            val fallback = styled?.let { readerStyledFootnoteDisplay(it.root, resolved.reference.label, checkCancellation, dialog) }
            return FootnoteDisplayPreparation(resolved.copy(footnote = note.copy(
                displayText = fallback?.text?.takeIf(String::isNotEmpty),
                displayContent = fallback?.content?.takeIf { it.text.isNotEmpty() },
            )), styled, fallback, chapter)
        }
        val styled = prepareFootnoteStyledChapter(chapter, note.definitionPath, styles, loadResource, checkCancellation)
        val display = readerFootnoteDisplay(note, styled.root, resolved.reference.label, checkCancellation, dialog)
        return FootnoteDisplayPreparation(resolved.copy(footnote = note.copy(
            displayText = display?.text?.takeIf(String::isNotEmpty),
            displayContent = display?.content?.takeIf { it.text.isNotEmpty() },
        )), styled, display, chapter)
    }

    private fun prepareFootnoteStyledChapter(
        chapter: EpubChapter, definitionPath: List<Int>?, styles: FootnoteStyleContext?,
        loadResource: (String) -> ByteArray?, checkCancellation: () -> Unit,
    ): StyledChapter {
        val readerStyle = styles?.readerStyle
        val baseFontSize = if (readerStyle == null) DEFAULT_FONT_SIZE else 16f
        val baseLineHeight = if (readerStyle == null) DEFAULT_LINE_HEIGHT else null
        if (styles == null) return prepareChapterStylesWithCancellation(
            chapter, baseFontSize, baseLineHeight, null, loadResource, checkCancellation,
        )
        val viewport = styles.viewport
        return contentCache.prepared(chapter, styles.author, viewport.size.width, viewport.size.height, viewport.dark,
            baseFontSize, baseLineHeight, readerStyle)?.styled
            ?: ChapterDocumentIndex(chapter, checkCancellation).prepareStyles(
                ChapterStyleOptions(readerStyle, viewport, styles.author), loadResource, checkCancellation,
                definitionPath = definitionPath,
            )
    }

    /** 图片元数据可能需要读取归档，在取得字体锁前完成。 */
    fun inlineImages(
        prepared: FootnoteDisplayPreparation, width: Float, checkCancellation: () -> Unit,
    ): List<ReaderFootnoteProjectedLine> {
        val display = prepared.display ?: return emptyList()
        val chapter = prepared.chapter ?: return emptyList()
        return resolveFootnoteInlineImages(display, chapter, book, width, checkCancellation)
    }

    /** 字体锁内完成投影。登记到弹窗前出现取消或异常，由当前调用归还租约。 */
    fun project(
        prepared: FootnoteDisplayPreparation, lines: List<ReaderFootnoteProjectedLine>,
        checkCancellation: () -> Unit, acquired: (ReaderFootnoteFonts) -> Unit,
        release: (BookFonts.ChapterLease) -> Unit,
    ): PreparedReaderFootnote {
        val content = prepared.resolved.footnote?.displayContent
        val hasImages = lines.any { line -> line.items.any { it is ReaderFootnoteProjectedImage } }
        val root = content?.let { readerFootnoteFontRoot(it, checkCancellation) }
        if (!hasImages && root == null) return PreparedReaderFootnote(prepared.resolved, null)
        val lease = root?.let { fontRoot ->
            val styled = checkNotNull(prepared.styled).copy(root = fontRoot)
            fonts.chapterLease(styled) { path ->
                checkCancellation()
                book.readFont(path).also { checkCancellation() }
            }
        }
        var transferred = false
        try {
            val text = if (hasImages) {
                projectReaderFootnoteDisplay(lines, lease?.resolve ?: { null }, checkCancellation)
            } else {
                projectReaderFootnoteText(checkNotNull(content), checkNotNull(lease).resolve, checkCancellation)
            }
            checkCancellation()
            val holder = ReaderFootnoteFonts(text) { lease?.let(release) }
            acquired(holder)
            transferred = true
            return PreparedReaderFootnote(prepared.resolved, holder)
        } finally {
            if (!transferred) lease?.close()
        }
    }
}

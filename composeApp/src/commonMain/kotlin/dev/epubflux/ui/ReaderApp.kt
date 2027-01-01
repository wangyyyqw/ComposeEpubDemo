package dev.epubflux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.epubflux.epub.EpubBook
import dev.epubflux.library.BookEntry
import dev.epubflux.library.BookMetadataException
import dev.epubflux.library.LibraryStore
import dev.epubflux.library.LibraryBookExport
import dev.epubflux.library.LibraryBookExportResult
import dev.epubflux.library.ShelfPreferences
import dev.epubflux.library.ShelfGroupException
import dev.epubflux.library.ShelfTag
import dev.epubflux.library.ShelfTagException
import dev.epubflux.library.TxtChapterPreview
import dev.epubflux.library.TxtChapterRule
import dev.epubflux.library.TxtChapterRuleException
import dev.epubflux.library.CompiledTxtChapterRule
import dev.epubflux.library.TxtImportException
import dev.epubflux.library.TxtRuleHeading
import dev.epubflux.library.TxtRulePreview
import dev.epubflux.library.TxtRuleStore
import dev.epubflux.library.convertTxtFile
import dev.epubflux.library.extractEpubPreviewText
import dev.epubflux.library.previewTxtFile
import dev.epubflux.library.previewTxtChapters
import dev.epubflux.library.txtBookTitle
import dev.epubflux.library.shelfGroupIds
import dev.epubflux.library.projectShelf
import dev.epubflux.position.ReaderPosition
import dev.epubflux.engine.EpubFlux
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path

data class PickedBook(val path: Path, val displayName: String = path.name, val cleanup: () -> Unit = {})

data class PickedBookSelection(
    val book: PickedBook?,
    val displayName: String,
    val failure: String? = null,
    private val cleanup: () -> Unit = {},
    private val openBook: (suspend () -> PickedBook)? = null,
) {
    /** 批量导入轮到当前项时才创建临时副本，未消费项无需打开。 */
    internal suspend fun resolve(): PickedBookSelection {
        val open = openBook ?: return this
        return try {
            copy(book = open(), openBook = null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            copy(failure = "无法读取文件", openBook = null)
        }
    }

    fun release() { (book?.cleanup ?: cleanup).invoke() }
}

internal val ReaderBackground = Color(0xFFF2EFE7)
internal val ReaderPaperColor = Color(0xFFFFFCF4)
private val ReaderColors = lightColorScheme(
    primary = Color(0xFF3D5B4B),
    onPrimary = Color.White,
    background = ReaderBackground,
    surface = ReaderPaperColor,
    onSurface = Color(0xFF242722),
    onSurfaceVariant = Color(0xFF585A50),
)

internal val ShelfColors = lightColorScheme(
    primary = Color(0xFF096B81),
    background = Color(0xFFF3F5F9),
    surface = Color(0xFFFCFDFE),
    surfaceContainer = Color(0xFFFCFDFE),
    surfaceContainerHigh = Color(0xFFFCFDFE),
    surfaceVariant = Color(0xFFE6EBF0),
    onSurface = Color(0xFF1C2129),
    onSurfaceVariant = Color(0xFF596372),
)

/** 平台提供本地文件与图片解码。图片解码及已接收文件的清理由后台线程调用。 */
@Composable
fun ReaderApp(
    libraryDirectory: Path,
    pickBook: suspend () -> PickedBook?,
    decodeImage: (ByteArray) -> ImageBitmap?,
    onBack: (@Composable (enabled: Boolean, action: () -> Unit) -> Unit)? = null,
    pickBooks: (suspend () -> List<PickedBookSelection>?)? = null,
    sampleImage: ((ByteArray, Int) -> ImageBitmap?)? = null,
    planImageDecode: ((ByteArray, Int?) -> ReaderImageDecodePlan?)? = null,
    onLifecycleReady: (((suspend () -> Unit)?, (suspend () -> String?)?) -> Unit)? = null,
    exportEpub: (suspend (Path, String) -> Boolean)? = null,
    sampleFullPage: ((ByteArray, Int) -> ImageBitmap?)? = null,
    planCoverDecode: ((ByteArray, Int?) -> ReaderImageDecodePlan?)? = planImageDecode,
) {
    val scope = rememberCoroutineScope()
    val coverResources = remember(planCoverDecode) {
        planCoverDecode?.let { BookshelfCoverResources(it, BookshelfCoverPolicy(maxSize = IntSize(320, 480))) }
    }
    DisposableEffect(coverResources) { onDispose { coverResources?.close() } }
    val picker = remember(libraryDirectory, coverResources) {
        ReaderPicker(
            scope, LibraryStore(libraryDirectory), decodeImage, libraryDirectory / "images", ReaderPreferencesStore(libraryDirectory),
            sampleImage, planImageDecode, coverResources, sampleFullPage = sampleFullPage,
            useManagedCovers = coverResources != null,
            txtRuleStore = TxtRuleStore(libraryDirectory), exportEpub = exportEpub,
        )
    }
    val lifecycleCallback by rememberUpdatedState(onLifecycleReady)
    DisposableEffect(picker) {
        lifecycleCallback?.invoke(picker::flushProgress, picker::closeAndJoin)
        onDispose {
            picker.close()
            lifecycleCallback?.invoke(null, null)
        }
    }
    val fontPlatform = rememberReaderFontPlatform(useBundledFonts = true)
    val session = picker.session
    LaunchedEffect(picker) { picker.loadLibrary() }
    MaterialTheme(colorScheme = if (session == null) ShelfColors else ReaderColors) {
        Box(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .then(if (session == null) Modifier.windowInsetsPadding(WindowInsets.safeDrawing) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            if (session == null) {
                BookshelfScreen(
                    picker.shelf.copy(error = picker.shelf.error ?: picker.readerPreferencesError),
                    BookshelfActions(
                        onImport = {
                            if (pickBooks == null) picker.importBook(pickBook) else picker.importBooks(pickBooks)
                        },
                        onExport = picker::exportBook,
                        onOpen = { picker.open(it, fontPlatform) },
                        onCovers = picker::showCovers,
                        onUpdateMetadata = picker::updateBookMetadata,
                        onRetry = picker::loadLibrary,
                        onCancel = picker::leave,
                        onConfirmTxtPreview = picker::confirmTxtPreview,
                        onCancelTxtPreview = picker::cancelTxtPreview,
                        onPreferencesChange = picker::changePreferences,
                        txtRules = TxtRuleActions(picker::saveTxtRule, picker::deleteTxtRule, picker::setTxtRuleAutoEnabled, picker::previewTxtRule),
                    ),
                    onQueryChange = picker::search,
                    groups = ShelfGroupActions(picker::selectGroup, picker::saveGroup, picker::deleteGroup, picker::moveBooks, picker::reorderGroups),
                    selection = ShelfSelectionActions(picker::toggleSelection, picker::selectAll, picker::removeSelected),
                    tags = ShelfTagActions(picker::createTag, picker::renameTag, picker::deleteTag, picker::setBookTags),
                    onBack = onBack,
                )
            } else {
                ReadingScreenWithMenu(session, picker::leave,
                    ReaderSettingsUi(picker.readerPreferences, picker::saveReaderPreferences,
                        picker.savingReaderPreferences, picker.readerPreferencesError), onBack, picker.bookmarks, picker.readerSearch)
            }
        }
    }
}

internal class ReaderPicker(
    private val scope: CoroutineScope,
    private val library: LibraryStore,
    private val decodeImage: (ByteArray) -> ImageBitmap?,
    private val imageCacheDirectory: Path,
    private val preferencesStore: ReaderPreferencesStore,
    private val sampleImage: ((ByteArray, Int) -> ImageBitmap?)? = null,
    private val planImageDecode: ((ByteArray, Int?) -> ReaderImageDecodePlan?)? = null,
    private val coverResources: BookshelfCoverResources? = null,
    private val txtRuleStore: TxtRuleStore? = null,
    private val exportEpub: (suspend (Path, String) -> Boolean)? = null,
    private val sampleFullPage: ((ByteArray, Int) -> ImageBitmap?)? = null,
    useManagedCovers: Boolean = planImageDecode != null,
) {
    var session by mutableStateOf<ReaderSession?>(null)
        private set
    var bookmarks by mutableStateOf<ReaderBookmarkController?>(null)
        private set
    var readerSearch by mutableStateOf<ReaderSearchController?>(null)
        private set
    var shelf by mutableStateOf(BookshelfState())
        private set
    var readerPreferences by mutableStateOf(ReaderPreferences())
        private set
    var readerPreferencesError by mutableStateOf<String?>(null)
        private set
    var savingReaderPreferences by mutableStateOf(false)
        private set
    private var operation: Job? = null
    private var progressSave: Job? = null
    private var preferencesSave: Job? = null
    private var metadataSave: Job? = null
    private var tagSave: Job? = null
    private var txtRuleJob: Job? = null
    private var txtPreviewDecision: CompletableDeferred<Boolean>? = null
    private var closed = false
    private var recentCovers = emptyList<BookEntry>()
    private val coverOwner = coverResources?.takeIf { useManagedCovers }
        ?.openLibrary { !closed && operation?.isCancelled != true }

    fun loadLibrary() = run("正在载入书架…", "无法载入书架，请重试。") {
        val settings = preferencesStore.load()
        readerPreferences = settings.preferences
        readerPreferencesError = settings.error
        if (txtRuleStore != null) {
            try {
                val rules = txtRuleStore.load()
                if (!closed) shelf = shelf.copy(txtRules = rules, txtRuleError = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!closed) shelf = shelf.copy(txtRuleError = "TXT 规则加载失败，原文件已保留；可重试载入书架。")
            }
        }
        refresh()
        shelf = shelf.copy(ready = true)
    }

    /** 不复用开书 operation；保存失败保留已发布设置，也不结束正在阅读的会话。 */
    fun saveReaderPreferences(preferences: ReaderPreferences) {
        if (preferencesSave?.isActive == true) return
        savingReaderPreferences = true
        readerPreferencesError = null
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val saved = preferencesStore.save(preferences)
                ensureActive()
                readerPreferences = saved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                readerPreferencesError = "排版设置保存失败，已保留原设置。请检查设备存储空间后重试。"
            } finally {
                savingReaderPreferences = false
                preferencesSave = null
            }
        }
        preferencesSave = job.takeIf { it.isActive }
    }

    fun importBook(pickBook: suspend () -> PickedBook?) = importBooks {
        pickBook()?.let { listOf(PickedBookSelection(it, it.displayName)) }
    }

    fun importBooks(pickBooks: suspend () -> List<PickedBookSelection>?) = run(
        "正在导入 EPUB / TXT…",
        "未完成的书籍尚未加入书架。请检查文件后重新选择或重试。",
    ) {
        val selected = pickBooks() ?: return@run
        if (selected.isEmpty()) return@run
        if (selected.size > 1) return@run importSelectedBooks(selected)
        val selection = selected.single().resolve()
        val digest = if (selection.isPreviewableTxt()) prepareTxtPreview(selection) ?: return@run else null
        importSelectedBooks(listOf(selection), digest)
    }

    fun exportBook(entry: BookEntry) {
        if (metadataSave?.isActive == true || shelf.loading != null) return
        run("正在导出 EPUB…", "保存文件失败，请重试。") {
            shelf = shelf.copy(bookExportingId = entry.id)
            val result = exportEpub?.let { LibraryBookExport(library, it).export(entry) }
            val message = when (result) {
                LibraryBookExportResult.Saved -> "EPUB 已导出，书库未改变。"
                LibraryBookExportResult.Cancelled -> "已取消导出，书库未改变。"
                is LibraryBookExportResult.Failed -> result.message
                null -> "当前平台暂不支持 EPUB 导出。"
            }
            shelf = shelf.copy(bookExportMessage = BookExportMessage(entry.id, message))
        }
    }

    private fun PickedBookSelection.isPreviewableTxt(): Boolean =
        failure == null && book != null && displayName.substringAfterLast('.', "").equals("txt", ignoreCase = true)

    private suspend fun prepareTxtPreview(selection: PickedBookSelection): String? {
        var handedToImport = false
        try {
            val book = checkNotNull(selection.book)
            val preview = try {
                previewTxtFile(book.path, txtBookTitle(selection.displayName))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val detail = error.message ?: "TXT 预览失败。"
                shelf = shelf.copy(error = "$detail 尚未加入书架。请检查 TXT 文件后重新选择导入。")
                return null
            }
            currentCoroutineContext().ensureActive()
            val accepted = awaitTxtPreview(preview, selection.displayName)
            if (accepted) handedToImport = true
            return preview.sourceDigest.takeIf { accepted }
        } finally {
            if (!handedToImport) {
                withContext(NonCancellable + Dispatchers.IO) { releaseSelection(selection) }
            }
        }
    }

    private suspend fun awaitTxtPreview(preview: TxtChapterPreview, displayName: String): Boolean {
        val decision = CompletableDeferred<Boolean>()
        txtPreviewDecision = decision
        shelf = shelf.copy(loading = "等待确认 TXT 章节…", txtImportPreview = TxtImportPreview(displayName, preview))
        return try {
            decision.await()
        } finally {
            if (txtPreviewDecision === decision) txtPreviewDecision = null
            shelf = shelf.copy(txtImportPreview = null)
        }
    }

    fun confirmTxtPreview() {
        val decision = txtPreviewDecision ?: return
        if (decision.isCompleted) return
        shelf.txtImportPreview?.let { preview ->
            shelf = shelf.copy(
                loading = "正在准备导入 TXT…",
                txtImportPreview = preview.copy(confirming = true),
            )
        }
        decision.complete(true)
    }

    fun cancelTxtPreview() {
        if (shelf.txtImportPreview?.confirming != true) txtPreviewDecision?.complete(false)
    }

    private suspend fun importSelectedBooks(selected: List<PickedBookSelection>, expectedTxtDigest: String? = null) {
        shelf = shelf.copy(loading = "正在导入 EPUB / TXT…", error = null)
        var originalIds = emptySet<String>()
        val knownIds = mutableSetOf<String>()
        val failures = mutableListOf<String>()
        var duplicates = 0
        var nextUnconsumed = 0
        var cancelled = false
        try {
            originalIds = library.books().mapTo(mutableSetOf()) { it.id }
            knownIds.addAll(originalIds)
            for ((index, candidate) in selected.withIndex()) {
                currentCoroutineContext().ensureActive()
                val selection = candidate.resolve()
                val book = selection.book
                if (selection.failure != null || book == null) {
                    releaseSelection(selection)
                    nextUnconsumed = index + 1
                    failures += "${selection.displayName}（${selection.failure ?: "无法读取文件"}）"
                    continue
                }
                // 当前项始终由导入流程释放；后续项由本批次负责清理。
                nextUnconsumed = index + 1
                try {
                    val entry = importPickedBook(selection, expectedTxtDigest.takeIf { index == 0 })
                    if (!knownIds.add(entry.id)) duplicates++
                    if (shelf.books.none { it.id == entry.id }) shelf = shelf.copy(query = "", activeGroupId = entry.groupId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val detail = if (error is TxtImportException) error.message ?: "TXT 导入失败" else "不是有效的 EPUB 或 TXT"
                    failures += "${selection.displayName}（$detail）"
                }
            }
        } catch (cancellation: CancellationException) {
            cancelled = true
            throw cancellation
        } finally {
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { selected.drop(nextUnconsumed).forEach(::releaseSelection) }
                val currentIds = try {
                    library.books().mapTo(mutableSetOf()) { it.id }
                } catch (_: Exception) {
                    originalIds
                }
                val imported = currentIds.count { it !in originalIds }
                try {
                    refresh()
                } catch (_: Exception) {
                    shelf = shelf.copy(error = "无法载入书架，请重试。")
                }
                val status = if (cancelled) "已停止导入" else "导入完成"
                val remaining = selected.size - nextUnconsumed
                val details = buildString {
                    append("$status：已导入 $imported 本，重复 $duplicates 本，失败 ${failures.size} 本")
                    if (cancelled && remaining > 0) append("，另有 $remaining 本未处理")
                    append('。')
                    if (failures.isNotEmpty()) append("\n失败项目：${failures.joinToString("、")}")
                }
                shelf = shelf.copy(importSummary = details)
            }
        }
    }

    private fun releaseSelection(selection: PickedBookSelection) {
        try {
            selection.release()
        } catch (_: Exception) {
            // 继续释放批次中的其余临时文件。
        }
    }

    private suspend fun importPickedBook(selection: PickedBookSelection, expectedTxtDigest: String? = null): BookEntry {
        val book = checkNotNull(selection.book)
        return when (selection.displayName.substringAfterLast('.', "").lowercase()) {
            "epub" -> library.importBook(book.path, selection.displayName, book.cleanup)
            "txt" -> {
                var delegatedCleanup = false
                try {
                    val title = txtBookTitle(selection.displayName)
                    val output = convertTxtFile(book.path, title, expectedTxtDigest)
                    delegatedCleanup = true
                    library.importBook(
                        output.path,
                        selection.displayName,
                        cleanup = {
                            try {
                                FileSystem.SYSTEM.delete(output.path, mustExist = false)
                            } finally {
                                book.cleanup()
                            }
                        },
                        sourceIdentity = output.sourceDigest,
                    )
                } finally {
                    if (!delegatedCleanup) releaseSelection(selection)
                }
            }
            else -> {
                releaseSelection(selection)
                throw TxtImportException("仅支持 .epub 和 .txt 文件。")
            }
        }
    }

    fun open(entry: BookEntry, fontPlatform: ReaderFontPlatform) {
        if (shelf.loading != null) return
        if (shelf.selection.active) shelf = shelf.copy(selection = shelf.selection.toggle(entry.id))
        else run("正在打开 EPUB…", "无法打开 EPUB，请检查书籍文件后重试。") { read(entry, fontPlatform) }
    }

    fun changePreferences(change: (ShelfPreferences) -> ShelfPreferences) = run("正在保存书架设置…", "书架设置保存失败，请检查设备存储空间。") {
        try {
            library.updatePreferences(change)
        } finally {
            // 原子替换已完成后才收到取消时，仍以已发布快照更新界面。
            withContext(NonCancellable) { shelf = shelf.copy(preferences = library.snapshot().preferences) }
        }
    }

    fun search(query: String) { shelf = shelf.copy(query = query) }

    fun createTag(name: String, onResult: (ShelfTag?, String?) -> Unit) = tagEdit(
        onResult,
        resolveCommitted = { library.snapshot().tags.firstOrNull { it.name == name.trim() }?.takeIf { name.isNotBlank() } },
    ) { library.createTag(name) }

    fun renameTag(id: String, name: String, onResult: (Boolean, String?) -> Unit) =
        tagEdit<Boolean>({ saved, failure -> onResult(saved == true, failure) },
            resolveCommitted = { true.takeIf { name.isNotBlank() && library.snapshot().tags.any { it.id == id && it.name == name.trim() } } }) {
            library.renameTag(id, name)
            true
        }

    fun deleteTag(id: String, onResult: (Boolean, String?) -> Unit) =
        tagEdit<Boolean>({ deleted, failure -> onResult(deleted == true, failure) },
            resolveCommitted = { true.takeIf { library.snapshot().tags.none { it.id == id } } }) {
            library.deleteTag(id)
            true
        }

    fun setBookTags(bookId: String, tagIds: Set<String>, newTagNames: List<String>, onResult: (BookEntry?, String?) -> Unit) =
        tagEdit(onResult, resolveCommitted = { resolvedBookTags(bookId, tagIds, newTagNames) }) {
            library.setBookTags(bookId, tagIds, newTagNames)
        }

    fun saveTxtRule(rule: TxtChapterRule, onResult: (TxtChapterRule?, String?) -> Unit) = txtRuleEdit(
        onResult,
        resolveCommitted = { rules -> rules.firstOrNull { it.id == rule.id }?.takeIf { it == rule } },
    ) { requireTxtRuleStore().save(rule) }

    fun deleteTxtRule(id: String, onResult: (Boolean, String?) -> Unit) = txtRuleEdit(
        { result, error -> onResult(result == true, error) },
        resolveCommitted = { rules -> true.takeIf { rules.none { it.id == id } } },
    ) {
        requireTxtRuleStore().delete(id)
        true
    }

    fun setTxtRuleAutoEnabled(id: String, enabled: Boolean, onResult: (Boolean, String?) -> Unit) = txtRuleEdit(
        { result, error -> onResult(result == true, error) },
        resolveCommitted = { rules -> true.takeIf { rules.any { it.id == id && it.autoEnabled == enabled } } },
    ) {
        requireTxtRuleStore().setAutoEnabled(id, enabled)
        true
    }

    fun previewTxtRule(bookId: String, ruleId: String, onResult: (TxtRulePreview?, String?) -> Unit) = txtRuleTask(onResult) {
        val entry = library.books().firstOrNull { it.id == bookId }
            ?: throw IllegalArgumentException("书籍不存在或已从书架移除。")
        val rule = requireTxtRuleStore().load().firstOrNull { it.id == ruleId }
            ?: throw IllegalArgumentException("TXT 规则不存在，请重新载入规则列表。")
        withContext(Dispatchers.IO) {
            var book: EpubBook? = null
            try {
                currentCoroutineContext().ensureActive()
                val compiledRule = rule.compile()
                val openedBook = EpubBook.open(library.bookPath(entry))
                book = openedBook
                val context = currentCoroutineContext()
                val headings = buildList {
                    for (index in openedBook.chapters.indices) {
                        context.ensureActive()
                        val chapterHeadings = previewEpubChapter(openedBook, index, compiledRule) { context.ensureActive() }
                        addAll(chapterHeadings.second.map { it.copy(textIndex = chapterHeadings.first) })
                    }
                }
                currentCoroutineContext().ensureActive()
                TxtRulePreview(headings)
            } finally {
                withContext(NonCancellable) { book?.close() }
            }
        }
    }

    private fun <T : Any> txtRuleEdit(
        onResult: (T?, String?) -> Unit,
        resolveCommitted: (List<TxtChapterRule>) -> T?,
        action: suspend () -> T,
    ) {
        if (!canStartTxtRuleTask()) {
            if (!closed) onResult(null, "书架正忙，请稍后重试；草稿已保留。")
            return
        }
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var result: T? = null
            var failure: String? = null
            var wasCancelled = false
            try {
                ensureActive()
                result = action()
            } catch (_: CancellationException) {
                wasCancelled = true
            } catch (error: Exception) {
                failure = txtRuleFailure(error)
            } finally {
                withContext(NonCancellable) {
                    if (!closed) {
                        try {
                            val rules = refreshTxtRules()
                            if (wasCancelled && result == null) {
                                result = resolveCommitted(rules)
                                if (result != null) failure = null
                            }
                        } catch (_: Exception) {
                            failure = failure ?: "规则操作已完成，但列表刷新失败；草稿已保留，请重新载入书架。"
                        }
                    }
                }
                if (wasCancelled && result == null && failure == null) failure = "规则操作已取消，草稿已保留。"
                txtRuleJob = null
                if (!closed) onResult(result.takeIf { failure == null }, failure)
            }
        }
        txtRuleJob = job.takeIf { it.isActive }
    }

    private suspend fun refreshTxtRules(): List<TxtChapterRule> {
        val rules = requireTxtRuleStore().load()
        if (!closed) shelf = shelf.copy(txtRules = rules, txtRuleError = null)
        return rules
    }

    private fun <T : Any> txtRuleTask(onResult: (T?, String?) -> Unit, action: suspend () -> T) {
        if (!canStartTxtRuleTask()) {
            if (!closed) onResult(null, "书架正忙，请稍后重试。")
            return
        }
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var result: T? = null
            var failure: String? = null
            try {
                ensureActive()
                result = action()
            } catch (_: CancellationException) {
                failure = "规则预览已取消。"
            } catch (error: Exception) {
                failure = txtRuleFailure(error)
            } finally {
                txtRuleJob = null
                if (!closed) onResult(result.takeIf { failure == null }, failure)
            }
        }
        txtRuleJob = job.takeIf { it.isActive }
    }

    private fun canStartTxtRuleTask(): Boolean =
        !closed && shelf.loading == null && txtRuleJob == null && operation == null && tagSave == null && metadataSave?.isActive != true

    private fun requireTxtRuleStore(): TxtRuleStore =
        txtRuleStore ?: throw IllegalStateException("TXT 规则存储不可用。")

    private fun txtRuleFailure(error: Exception): String = when (error) {
        is TxtChapterRuleException -> error.message ?: "TXT 规则无效。"
        else -> error.message?.takeIf(String::isNotBlank) ?: "TXT 规则操作失败；草稿已保留，请检查设备存储空间后重试。"
    }

    private suspend fun resolvedBookTags(bookId: String, tagIds: Set<String>, newNames: List<String>): BookEntry? {
        val snapshot = library.snapshot()
        val names = newNames.map(String::trim).toSet()
        val nameIds = snapshot.tags.filter { it.name in names }.map { it.id }.toSet()
        if (nameIds.size != names.size) return null
        return snapshot.books.firstOrNull { it.id == bookId && it.removedAt == null && it.tagIds == tagIds + nameIds }
    }

    /** 取消或失败后按快照核对提交结果，再刷新 UI 并释放调用方忙碌态。 */
    private fun <T : Any> tagEdit(
        onResult: (T?, String?) -> Unit,
        resolveCommitted: suspend () -> T?,
        action: suspend () -> T,
    ) {
        if (closed || shelf.loading != null || tagSave != null || txtRuleJob != null || operation != null || metadataSave?.isActive == true) {
            onResult(null, "书架正忙，请稍后重试。")
            return
        }
        shelf = shelf.copy(loading = "正在保存标签…", error = null, importSummary = null)
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var saved: T? = null
            var failure: String? = null
            var wasCancelled = false
            try {
                ensureActive()
                // 保持提交前可取消；原子替换后的结果由 finally 核对已发布快照。
                saved = action()
            } catch (_: CancellationException) {
                wasCancelled = true
            } catch (error: Exception) {
                failure = if (error is ShelfTagException) error.message else "标签保存失败，草稿已保留，请检查设备存储空间后重试。"
            } finally {
                withContext(NonCancellable) {
                    if (wasCancelled && saved == null) {
                        try {
                            saved = resolveCommitted()
                            if (saved != null) failure = null
                        } catch (_: Exception) {
                            failure = failure ?: "无法确认标签操作结果，请重新载入书架后重试。"
                        }
                    }
                    try {
                        refresh()
                    } catch (_: Exception) {
                        failure = failure ?: "书架刷新失败，请重新载入书架确认标签状态。"
                        shelf = shelf.copy(error = failure)
                    }
                }
                if (wasCancelled && saved == null && failure == null) failure = "标签操作已取消，草稿已保留；已发布状态已刷新。"
                tagSave = null
                shelf = shelf.copy(loading = null)
                onResult(saved.takeIf { failure == null }, failure)
            }
        }
        if (!job.isCompleted) tagSave = job
    }

    fun updateBookMetadata(id: String, title: String, author: String, onResult: (BookEntry?, String?) -> Unit) {
        if (metadataSave?.isActive == true || shelf.bookExportingId != null) {
            onResult(null, "书籍信息正在保存，请稍后重试。")
            return
        }
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                var updated: BookEntry? = null
                var failure: String? = null
                try {
                    updated = library.updateBookMetadata(id, title, author)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failure = if (error is BookMetadataException) error.message
                        else "书籍信息保存失败，旧信息已保留。请检查设备存储空间后重试。"
                } finally {
                    withContext(NonCancellable) {
                        try {
                            shelf = shelf.copy(books = library.books())
                        } catch (_: Exception) {
                            if (failure == null) failure = "书籍信息已保存，但书架刷新失败，请重新载入书架。"
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                val current = shelf.books.firstOrNull { it.id == id }
                if (failure == null && updated != null && current != null) onResult(current, null)
                else onResult(null, failure ?: "书籍不存在或已移除。")
            } finally {
                metadataSave = null
            }
        }
        metadataSave = job.takeIf { it.isActive }
    }

    fun selectGroup(id: String?) { shelf = shelf.copy(activeGroupId = id) }

    fun toggleSelection() {
        if (shelf.loading == null) shelf = shelf.copy(selection = shelf.selection.toggleMode())
    }

    fun selectAll() {
        if (shelf.loading != null) return
        val visible = projectShelf(shelf.books, shelf.preferences, shelf.query, shelf.activeGroupId)
        shelf = shelf.copy(selection = shelf.selection.toggleAll(visible))
    }

    fun removeSelected(onRemoved: () -> Unit) = run("正在移除书籍…", "书籍移除失败，请检查设备存储空间。") {
        try {
            library.removeBooks(shelf.selection.ids)
            shelf = shelf.copy(selection = ShelfSelection())
            onRemoved()
        } finally {
            withContext(NonCancellable) { refresh() }
        }
    }

    fun saveGroup(id: String?, name: String, bookIds: Set<String>, onSaved: () -> Unit) = groupEdit {
        if (id == null) {
            val group = library.createGroup(name, bookIds)
            shelf = shelf.copy(activeGroupId = group.id, query = "", selection = ShelfSelection())
        } else library.renameGroup(id, name)
        onSaved()
    }

    fun deleteGroup(id: String, onDeleted: () -> Unit) = groupEdit {
        library.deleteGroup(id)
        onDeleted()
    }

    fun moveBooks(ids: Set<String>, groupId: String?, onMoved: () -> Unit) = groupEdit {
        library.moveBooks(ids, groupId)
        shelf = shelf.copy(activeGroupId = groupId, query = "", selection = ShelfSelection())
        onMoved()
    }

    fun reorderGroups(ids: List<String>) = groupEdit { library.setGroupOrder(ids) }

    private fun groupEdit(action: suspend () -> Unit) = run("正在保存分组…", "分组保存失败，请检查设备存储空间。") {
        try {
            action()
        } finally {
            withContext(NonCancellable) { refresh() }
        }
    }

    private fun run(message: String, failure: String, action: suspend () -> Unit) {
        if (closed || operation != null || tagSave != null || txtRuleJob != null) return
        shelf = shelf.copy(loading = message, error = null, importSummary = null, bookExportMessage = null)
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                ensureActive()
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                shelf = shelf.copy(error = if (error is ShelfGroupException) error.message else failure)
            } finally {
                readerSearch?.close()
                readerSearch = null
                bookmarks?.close()
                bookmarks = null
                session = null
                shelf = shelf.copy(loading = null, txtImportPreview = null, bookExportingId = null)
                operation = null
            }
        }
        operation = job.takeIf { it.isActive }
    }

    fun leave() {
        val job = operation
        if (tagSave != null) {
            shelf = shelf.copy(loading = "正在取消…")
            tagSave?.cancel()
            return
        }
        if (job == null) {
            if (shelf.selection.active) shelf = shelf.copy(selection = ShelfSelection())
            return
        }
        val reading = session != null
        session?.flushScrollPosition()
        readerSearch?.close()
        readerSearch = null
        bookmarks?.close()
        bookmarks = null
        session = null
        shelf = shelf.copy(loading = if (reading) "正在关闭 EPUB…" else "正在取消…")
        job.cancel()
    }

    /** 切库或退出组合；普通关书仍走 leave 并保留现有封面。 */
    fun close() {
        if (closed) return
        closed = true
        recentCovers = emptyList()
        shelf = shelf.copy(covers = emptyMap())
        coverOwner?.close()
        txtRuleJob?.cancel()
        leave()
    }

    /** 后台只提交当前纸面并等待已排队的进度，保持阅读会话及资源。 */
    suspend fun flushProgress() {
        session?.flushScrollPosition()
        progressSave?.join()
    }

    /** 宿主退出前等待原有 read.finally 完成保存与资源释放；错误沿书架原提示返回。 */
    suspend fun closeAndJoin(): String? {
        val reading = operation
        close()
        reading?.join()
        progressSave?.join()
        return shelf.error
    }

    private suspend fun refresh() {
        val snapshot = library.snapshot()
        val books = snapshot.books.filter { it.removedAt == null }
        if (closed) return
        // 只有一行的小书架可直接交付。其余先发布目录，等界面给出实际排序和可见范围。
        val current = books.associateBy { it.id }
        val retained = if (books.size <= 3) books else recentCovers.mapNotNull { current[it.id] }
        loadCovers(retained) { covers ->
            val groupIds = shelfGroupIds(books, snapshot.groups, snapshot.preferences.groupOrder)
            val active = shelf.activeGroupId.takeIf { it in groupIds } ?: groupIds.firstOrNull()
            shelf = shelf.copy(books = books, covers = covers, preferences = snapshot.preferences, groups = snapshot.groups,
                tags = snapshot.tags, activeGroupId = active, selection = shelf.selection.retain(books), pendingRemovalCount = library.pendingRemovalIds.size)
        }
    }

    suspend fun showCovers(window: List<BookEntry>) {
        if (closed || window.isEmpty() || shelf.loading != null) return
        // 最近使用的排在前面。48 张 320×480 的缩略图最多占 28.125 MiB，换屏交付时仍有解码余量。
        val requested = window.filter { it.hasCover || it.needsCoverCheck }
        val books = (requested + recentCovers).distinctBy { it.id }.take(maxOf(48, requested.size))
        if (books.all { it.id in shelf.covers } && books.size == shelf.covers.size) {
            recentCovers = books
            return
        }
        loadCovers(books) { covers -> shelf = shelf.copy(covers = covers) }
    }

    private suspend fun loadCovers(books: List<BookEntry>, publish: (Map<String, ImageBitmap>) -> Unit) {
        val deliver = { covers: Map<String, ImageBitmap> ->
            if (!closed) {
                recentCovers = books.filter { it.id in covers }
                publish(covers)
            }
        }
        val owner = coverOwner
        if (owner != null) {
            checkNotNull(coverResources).refresh(owner, books, library::cover, deliver)
            return
        }
        val previousCovers = shelf.covers
        val covers = withContext(Dispatchers.IO) {
            buildMap {
                for (book in books) {
                    if (closed || operation?.isCancelled == true) break
                    val cover = previousCovers[book.id] ?: try {
                        if (operation?.isCancelled == true) null else library.cover(book)?.let { bytes ->
                            if (closed || operation?.isCancelled == true) null else decodeImage(bytes)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null }
                    if (cover != null && !closed && operation?.isCancelled != true) put(book.id, cover)
                }
            }
        }
        deliver(if (operation?.isCancelled == true) previousCovers.filterKeys { id -> books.any { it.id == id } } else covers)
    }

    private fun savePosition(entry: BookEntry, position: ReaderPosition, markRead: Boolean) {
        val previous = progressSave
        progressSave = scope.launch {
            previous?.join()
            persistPosition(entry.id, position, markRead)
        }
    }

    private suspend fun persistPosition(id: String, position: ReaderPosition, markRead: Boolean = false) {
        try {
            library.saveProgress(id, position.cfi, markRead, position.pageHint)
            shelf = shelf.copy(books = library.books())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            shelf = shelf.copy(error = "阅读进度保存失败，请检查设备存储空间。")
        }
    }

    private suspend fun read(entry: BookEntry, fontPlatform: ReaderFontPlatform) {
        val engine = EpubFlux(fontPlatform, imageCacheDirectory, decodeImage, sampleImage, planImageDecode, sampleFullPage)
        var firstPosition = true
        var reader: ReaderSession? = null
        try {
            engine.withBook(library.bookPath(entry), entry.cfi?.let { ReaderPosition(it, entry.pageHint) }, entry.id,
                onPositionChanged = {
                    val markRead = firstPosition
                    firstPosition = false
                    savePosition(entry, it, markRead)
                }) { opened ->
                reader = opened
                bookmarks = ReaderBookmarkController(library, entry.id, opened, this).also { it.load() }
                readerSearch = ReaderSearchController(opened, this)
                session = opened
                awaitCancellation()
            }
        } finally {
            withContext(NonCancellable) {
                progressSave?.join()
                reader?.currentPosition?.let { persistPosition(entry.id, it, markRead = true) }
            }
        }
    }
}

private fun previewEpubChapter(
    book: EpubBook,
    index: Int,
    rule: CompiledTxtChapterRule,
    checkCancellation: () -> Unit,
): Pair<Int, List<TxtRuleHeading>> {
    val chapter = book.loadChapterWithCancellation(index, checkCancellation)
    val text = extractEpubPreviewText(chapter, checkCancellation)
    return chapter.spineIndex to previewTxtChapters(listOf(text), rule).headings
}

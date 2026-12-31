package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 仅约束受管引用和解码几何报价，不代表 encoded、native、GPU 或 RSS 上限。 */
data class BookshelfCoverPolicy(
    val maxSize: IntSize = IntSize(512, 768),
    val maxEstimatedPixelBytes: Long = 64L * 1024 * 1024,
) {
    init {
        require(maxSize.width > 0 && maxSize.height > 0 && maxEstimatedPixelBytes >= 0)
    }
}

/** 跨书库共用同一账本；只有已发布封面和本轮待交付分配，没有空闲缓存。 */
class BookshelfCoverResources(
    private val planner: (ByteArray, Int?) -> ReaderImageDecodePlan?,
    private val policy: BookshelfCoverPolicy = BookshelfCoverPolicy(),
) {
    private val nativeSampling = usesNativeImageSampling(planner)
    private data class Cover(val bitmap: ImageBitmap, val lease: ReaderImageOwnership.Lease)
    private data class LibraryState(
        val covers: Map<String, Cover> = emptyMap(),
        val leases: Set<ReaderImageOwnership.Lease> = emptySet(),
    )
    private data class State(
        val libraries: Map<LibraryOwner, LibraryState> = emptyMap(),
        val nextIdentity: Long = 0,
        val active: Int = 0,
        val closing: Boolean = false,
    )
    private data class Planned(val plan: ReaderImageDecodePlan, val request: ReaderImageDecodeRequest)

    private val state = MutableStateFlow(State())
    private val gate = Mutex()
    private val ownership = ReaderImageOwnership(policy.maxEstimatedPixelBytes)

    inner class LibraryOwner internal constructor(internal val identity: Long, internal val canLoad: () -> Boolean) {
        fun close() = closeLibrary(this)
    }

    /** canLoad 只停止新增工作；不可取消磁盘收尾仍可发布原有封面与 metadata 对账。 */
    fun openLibrary(canLoad: () -> Boolean = { true }): LibraryOwner {
        while (true) {
            val current = state.value
            check(!current.closing) { "封面资源池已关闭" }
            val owner = LibraryOwner(current.nextIdentity, canLoad)
            val next = current.copy(libraries = current.libraries + (owner to LibraryState()), nextIdentity = current.nextIdentity + 1)
            if (state.compareAndSet(current, next)) return owner
        }
    }

    internal val usage: ReaderImageOwnershipUsage get() = ownership.usage

    /** 等锁前不读取、不预留；publish 回到调用方上下文，失败则回滚本轮新租约。 */
    suspend fun <T : CoverSource> refresh(
        owner: LibraryOwner,
        books: List<T>,
        readCover: suspend (T) -> ByteArray?,
        publish: (Map<String, ImageBitmap>) -> Unit,
    ) = gate.withLock {
        if (!begin(owner)) return@withLock
        val provisional = mutableSetOf<ReaderImageOwnership.Lease>()
        try {
            val covers = withContext(Dispatchers.IO) { prepare(owner, books, readCover, provisional) }
            currentCoroutineContext().ensureActive()
            if (!isOpen(owner)) return@withLock
            val selected = if (mayLoad(owner)) covers else {
                val activeIds = books.mapTo(mutableSetOf()) { it.id }
                state.value.libraries[owner]?.covers.orEmpty().filterKeys { it in activeIds }
            }
            if (!isOpen(owner)) return@withLock
            publish(selected.mapValues { it.value.bitmap })
            if (commit(owner, selected)) {
                selected.values.mapTo(mutableSetOf()) { it.lease }.forEach(provisional::remove)
            }
        } finally {
            provisional.forEach { release(owner, it) }
            state.update { it.copy(active = it.active - 1) }
        }
    }

    private fun begin(owner: LibraryOwner): Boolean {
        while (true) {
            val current = state.value
            if (current.closing || owner !in current.libraries) return false
            if (state.compareAndSet(current, current.copy(active = current.active + 1))) return true
        }
    }

    private fun isOpen(owner: LibraryOwner): Boolean = state.value.let { !it.closing && owner in it.libraries }

    private suspend fun mayLoad(owner: LibraryOwner): Boolean {
        val context = currentCoroutineContext()
        context.ensureActive()
        val allowed = isOpen(owner) && owner.canLoad()
        context.ensureActive()
        return allowed && isOpen(owner)
    }

    private suspend fun <T : CoverSource> prepare(
        owner: LibraryOwner,
        books: List<T>,
        readCover: suspend (T) -> ByteArray?,
        provisional: MutableSet<ReaderImageOwnership.Lease>,
    ): Map<String, Cover> {
        val previous = state.value.libraries[owner]?.covers.orEmpty()
        val covers = linkedMapOf<String, Cover>()
        for (book in books) {
            currentCoroutineContext().ensureActive()
            if (!isOpen(owner)) break
            val cover = previous[book.id] ?: load(owner, book, readCover, provisional)
            if (cover != null) covers[book.id] = cover
        }
        return covers
    }

    private suspend fun <T : CoverSource> load(
        owner: LibraryOwner,
        book: T,
        readCover: suspend (T) -> ByteArray?,
        provisional: MutableSet<ReaderImageOwnership.Lease>,
    ): Cover? = try {
        if (!mayLoad(owner)) null else {
            val bytes = readCover(book)
            if (!mayLoad(owner) || bytes == null || bytes.isEmpty()) null else {
                val planned = plan(owner, bytes)
                if (planned == null || !mayLoad(owner)) null
                else decode(owner, book.id, bytes, planned).also { cover -> cover?.let { provisional.add(it.lease) } }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun plan(owner: LibraryOwner, bytes: ByteArray): Planned? {
        if (!mayLoad(owner)) return null
        fun coverPlan(width: Int) = planSvgImage(bytes, width, nativeSampling) ?: planner(bytes, width)
        val first = coverPlan(policy.maxSize.width) ?: return null
        if (!mayLoad(owner)) return null
        val source = first.sourceSize
        val initial = readerImageDecodeRequest(source, policy.maxSize.width, nativeSampling) ?: return null
        if (!matches(first, initial)) return null
        val width = minOf(source.width.toLong(), policy.maxSize.width.toLong(),
            source.width.toLong() * policy.maxSize.height / source.height).toInt()
        if (width < 1) return null
        val request = readerImageDecodeRequest(source, width, nativeSampling) ?: return null
        if (request.outputSize.width > policy.maxSize.width || request.outputSize.height > policy.maxSize.height) return null
        val selected = if (request.outputSize == first.outputSize) first else {
            if (!mayLoad(owner)) return null
            coverPlan(width) ?: return null
        }
        if (!mayLoad(owner) || !matches(selected, request)) return null
        return Planned(selected, request)
    }

    private fun matches(plan: ReaderImageDecodePlan, request: ReaderImageDecodeRequest): Boolean =
        plan.sourceSize == request.expectedSourceSize && plan.outputSize == request.outputSize &&
            plan.peakEstimatedPixelBytes == request.peakEstimatedPixelBytes

    private suspend fun decode(owner: LibraryOwner, id: String, bytes: ByteArray, planned: Planned): Cover? {
        val key = ReaderImageDecodeKey("shelf-${owner.identity}/$id", planned.request.outputSize.width, pixelPlanned = true)
        val lease = ownership.lease(ReaderImageOwnerKind.Presenting)
        var delivered = false
        try {
            ownership.request(lease, key)
            if (!register(owner, lease) || !mayLoad(owner)) return null
            val task = ownership.taskStarted(key, planned.request.peakEstimatedPixelBytes) ?: return null
            try {
                if (!mayLoad(owner)) return null
                val bitmap = planned.plan.decode(bytes) ?: return null
                if (IntSize(bitmap.width, bitmap.height) != planned.request.outputSize) return null
                // 同步 callback 返回后的首笔转账；取消和 close 不能提前归还真实任务。
                ownership.recordDecoded(task, bitmap)
                ownership.complete(key, bitmap)
                if (!mayLoad(owner)) return null
                delivered = true
                return Cover(bitmap, lease)
            } finally {
                ownership.taskStopped(task)
            }
        } finally {
            ownership.finishRequest(lease, key)
            if (!delivered) release(owner, lease)
        }
    }

    private fun register(owner: LibraryOwner, lease: ReaderImageOwnership.Lease): Boolean {
        while (true) {
            val current = state.value
            val library = current.libraries[owner] ?: return false
            if (current.closing) return false
            val next = library.copy(leases = library.leases + lease)
            if (state.compareAndSet(current, current.copy(libraries = current.libraries + (owner to next)))) return true
        }
    }

    private fun release(owner: LibraryOwner, lease: ReaderImageOwnership.Lease) {
        state.update { current ->
            val library = current.libraries[owner]
            if (library == null) current else current.copy(libraries = current.libraries +
                (owner to library.copy(leases = library.leases - lease)))
        }
        lease.close()
    }

    private fun commit(owner: LibraryOwner, covers: Map<String, Cover>): Boolean {
        val retained = covers.values.mapTo(mutableSetOf()) { it.lease }
        while (true) {
            val current = state.value
            val previous = current.libraries[owner] ?: return false
            if (current.closing) return false
            val next = LibraryState(covers, retained)
            if (state.compareAndSet(current, current.copy(libraries = current.libraries + (owner to next)))) {
                (previous.leases - retained).forEach { it.close() }
                return true
            }
        }
    }

    private fun closeLibrary(owner: LibraryOwner) {
        while (true) {
            val current = state.value
            val library = current.libraries[owner] ?: return
            val next = current.copy(libraries = current.libraries - owner, active = current.active + 1)
            if (state.compareAndSet(current, next)) {
                try { library.leases.forEach { it.close() } }
                finally { state.update { it.copy(active = it.active - 1) } }
                return
            }
        }
    }

    /** 仅封闭准入并归还 owner；不取 gate、不等待同步 callback、不回收最终 bitmap。 */
    fun close() {
        while (true) {
            val current = state.value
            if (current.closing) return
            val next = current.copy(closing = true, libraries = emptyMap(), active = current.active + 1)
            if (state.compareAndSet(current, next)) {
                try {
                    ownership.closing()
                    current.libraries.values.forEach { library -> library.leases.forEach { it.close() } }
                } finally { state.update { it.copy(active = it.active - 1) } }
                return
            }
        }
    }

    suspend fun awaitClosed() {
        check(state.value.closing) { "等待封面任务前必须先关闭资源池" }
        state.first { it.active == 0 }
    }
}

/** 封面缓存只要求宿主提供稳定的书籍标识。 */
interface CoverSource { val id: String }

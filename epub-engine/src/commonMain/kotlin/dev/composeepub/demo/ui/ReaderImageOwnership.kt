package dev.composeepub.demo.ui

import androidx.compose.runtime.RememberObserver
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.layout.ReaderPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** 分配身份不同于来源身份；相同像素的独立ImageBitmap不能合并计量。 */
internal class ReaderBitmapIdentity(val bitmap: ImageBitmap) {
    val estimatedBytes: Long get() = readerRgbaEstimatedBytes(IntSize(bitmap.width, bitmap.height)) ?: Long.MAX_VALUE
    override fun equals(other: Any?): Boolean = other is ReaderBitmapIdentity && bitmap === other.bitmap
    override fun hashCode(): Int = bitmap.hashCode()
}

internal data class ReaderImageDecodeKey(
    val sourceKey: String,
    val targetWidth: Int? = null,
    val pixelPlanned: Boolean = false,
    val purpose: ReaderImagePurpose = ReaderImagePurpose.Page,
)
internal enum class ReaderImagePurpose { Page, Footnote }
enum class ReaderImageOwnerKind { Preparing, Chapter, Presenting }

/** 只观察受管引用与任务，不代表原字节、解码scratch、native/GPU或RSS。 */
internal data class ReaderImageOwnershipUsage(
    val owners: Map<ReaderImageOwnerKind, Int>,
    val variants: Int,
    val bitmapCount: Int,
    val estimatedBitmapBytes: Long,
    val tasks: Int,
    /** 包括已经没有请求所有者、但回调尚未实际返回的旧API任务。 */
    val retiringTasks: Int,
    val presentedLayerBytes: Long,
)

/** 每个ReaderImageResources独有，无空闲缓存；状态更新不执行IO或等待任务。 */
class ReaderImageOwnership internal constructor(private val maxEstimatedPixelBytes: Long = DEFAULT_READER_PIXEL_BYTES) {
    internal class PresentedLayer(val bytes: Long, val turnWindow: Any?)

    private data class Owner(
        val kind: ReaderImageOwnerKind,
        val requests: Map<ReaderImageDecodeKey, Int> = emptyMap(),
        val bitmaps: Set<ReaderBitmapIdentity> = emptySet(),
        val surfaces: Map<Any, PresentedLayer> = emptyMap(),
    )
    internal class Task(val key: ReaderImageDecodeKey)
    private data class State(
        val owners: Map<Lease, Owner> = emptyMap(),
        val completed: Map<ReaderImageDecodeKey, ImageBitmap> = emptyMap(),
        val tasks: Set<Task> = emptySet(),
        val retiring: Set<Task> = emptySet(),
        val decodeReservations: Map<Task, Long> = emptyMap(),
        val decodedResults: Map<Task, ReaderBitmapIdentity> = emptyMap(),
        val closing: Boolean = false,
    )
    private val state = MutableStateFlow(State())

    /** 也作为remember值，废弃组合和离开组合均归还，避免组合未提交的租约泄漏。 */
    inner class Lease internal constructor() : RememberObserver {
        fun retain(pages: List<ReaderPage>) = retain(pages, 1f)

        internal fun retain(pages: List<ReaderPage>, pixelRatio: Float, turnWindow: Any? = null) {
            val bitmaps = readerPageBitmaps(pages)
            state.update { current ->
                val owner = checkNotNull(current.owners[this]) { "图片所有者已归还" }
                val surfaces = if (owner.kind != ReaderImageOwnerKind.Presenting) owner.surfaces else
                    owner.surfaces + pages.associate { page ->
                        val size = IntSize((page.viewportWidth * pixelRatio).toInt(), (page.viewportHeight * pixelRatio).toInt())
                        page.presentationKey to PresentedLayer(readerRgbaEstimatedBytes(size) ?: 0L, turnWindow)
                    }
                current.copy(owners = current.owners + (this to owner.copy(bitmaps = owner.bitmaps + bitmaps, surfaces = surfaces)))
            }
        }

        /** 先保护同一批真实分配，再允许准备者归还；不复制请求或制造页面。 */
        fun fork(kind: ReaderImageOwnerKind): Lease? {
            val lease = Lease()
            while (true) {
                val current = state.value
                val owner = current.owners[this] ?: return null
                val next = current.copy(owners = current.owners + (lease to Owner(kind, bitmaps = owner.bitmaps)))
                if (state.compareAndSet(current, next)) return lease
            }
        }

        fun close() {
            state.update { current -> current.copy(owners = current.owners - this).pruned() }
        }

        override fun onRemembered() = Unit
        override fun onForgotten() = close()
        override fun onAbandoned() = close()
    }

    internal fun lease(kind: ReaderImageOwnerKind): Lease = Lease().also { lease ->
        state.update { current -> current.copy(owners = current.owners + (lease to Owner(kind))) }
    }

    /** 先登记请求，完成态命中和拥有权在同一次原子状态替换内成立。 */
    internal fun request(lease: Lease, key: ReaderImageDecodeKey): ImageBitmap? {
        var bitmap: ImageBitmap? = null
        state.update { current ->
            val owner = checkNotNull(current.owners[lease]) { "图片所有者已归还" }
            bitmap = current.completed[key]
            val images = bitmap?.let { owner.bitmaps + ReaderBitmapIdentity(it) } ?: owner.bitmaps
            val requests = owner.requests + (key to ((owner.requests[key] ?: 0) + 1))
            current.copy(owners = current.owners + (lease to owner.copy(requests = requests, bitmaps = images)))
        }
        return bitmap
    }

    internal fun finishRequest(lease: Lease, key: ReaderImageDecodeKey) {
        state.update { current ->
            val owner = current.owners[lease] ?: return@update current
            val count = owner.requests[key] ?: return@update current
            val requests = if (count == 1) owner.requests - key else owner.requests + (key to count - 1)
            current.copy(owners = current.owners + (lease to owner.copy(requests = requests))).pruned()
        }
    }

    /** 登记任务与保守峰值在同一次 CAS 完成；拒绝不建立等待任务。 */
    internal fun taskStarted(key: ReaderImageDecodeKey, peakBytes: Long? = null): Task? {
        val task = Task(key)
        while (true) {
            val current = state.value
            if (peakBytes != null && (current.closing || peakBytes <= 0 || peakBytes > current.availablePixelBytes())) return null
            val reservations = if (peakBytes == null) current.decodeReservations else current.decodeReservations + (task to peakBytes)
            val next = current.copy(tasks = current.tasks + task, decodeReservations = reservations)
            if (state.compareAndSet(current, next)) return task
        }
    }

    /** 同步 decoder 返回后、任何取消检查或挂起前，按真实分配身份转账。 */
    internal fun recordDecoded(task: Task, bitmap: ImageBitmap) {
        val identity = ReaderBitmapIdentity(bitmap)
        state.update { current ->
            check(task in current.tasks && task in current.decodeReservations)
            current.copy(decodeReservations = current.decodeReservations - task,
                decodedResults = current.decodedResults + (task to identity))
        }
    }

    internal fun complete(key: ReaderImageDecodeKey, bitmap: ImageBitmap) {
        val identity = ReaderBitmapIdentity(bitmap)
        state.update { current ->
            val owners = current.owners.mapValues { (_, owner) ->
                if (key in owner.requests) owner.copy(bitmaps = owner.bitmaps + identity) else owner
            }
            current.copy(owners = owners, completed = current.completed + (key to bitmap)).pruned()
        }
    }

    /** 仅在Deferred真正完成的回调调用，cancel请求本身不能提前扣掉任务。 */
    internal fun taskStopped(task: Task) {
        state.update { current -> current.copy(tasks = current.tasks - task, retiring = current.retiring - task,
            decodeReservations = current.decodeReservations - task, decodedResults = current.decodedResults - task).pruned() }
    }

    internal fun taskRetiring(task: Task) {
        state.update { current ->
            if (task in current.tasks) current.copy(retiring = current.retiring + task) else current
        }
    }

    internal fun closing() { state.update { it.copy(closing = true) } }

    /** 按唯一呈现页估算一份 RGBA 纸面，实际图层分配由平台决定。 */
    internal val presentedLayers: Collection<PresentedLayer> get() = state.value.presentedLayers()

    private fun State.presentedLayers(): Collection<PresentedLayer> {
        if (owners.values.none { it.surfaces.isNotEmpty() }) return emptyList()
        return buildMap { owners.values.forEach { putAll(it.surfaces) } }.values
    }

    internal val usage: ReaderImageOwnershipUsage
        get() {
            val current = state.value
            val images = current.accountedBitmaps()
            val requests = current.owners.values.flatMap { it.requests.keys }.toSet()
            return ReaderImageOwnershipUsage(current.owners.values.groupingBy { it.kind }.eachCount(),
                current.completed.size, images.size, images.fold(0L) { total, image ->
                    total + image.estimatedBytes.coerceAtMost(Long.MAX_VALUE - total)
                }, current.tasks.size,
                current.tasks.count { current.closing || it in current.retiring || it.key !in requests },
                current.presentedLayers().sumOf { it.bytes })
        }

    private fun State.pruned(): State {
        val held = heldBitmaps()
        val running = tasks.mapTo(mutableSetOf()) { it.key }
        return copy(completed = completed.filter { (key, image) -> key in running || ReaderBitmapIdentity(image) in held })
    }

    private fun State.heldBitmaps(): Set<ReaderBitmapIdentity> =
        owners.values.flatMap { it.bitmaps }.toSet() + decodedResults.values

    private fun State.accountedBitmaps(): Set<ReaderBitmapIdentity> =
        heldBitmaps() + completed.values.map(::ReaderBitmapIdentity)

    /** 仅供画廊决定采样尺寸，实际解码仍需在 taskStarted 中原子预留。 */
    internal fun availablePixelBytes(): Long = state.value.availablePixelBytes()

    private fun State.availablePixelBytes(): Long {
        var remaining = maxEstimatedPixelBytes
        for (image in accountedBitmaps()) {
            if (image.estimatedBytes > remaining) return 0L
            remaining -= image.estimatedBytes
        }
        for (bytes in decodeReservations.values) {
            if (bytes > remaining) return 0L
            remaining -= bytes
        }
        return remaining
    }
}

/** 与章节计量覆盖相同正文、三类装饰及画廊帧；不改变页面载荷。 */
internal fun readerPageBitmaps(pages: List<ReaderPage>): Set<ReaderBitmapIdentity> = buildSet {
    fun visit(page: ReaderPage) {
        page.images.forEach { it.bitmap?.let { image -> add(ReaderBitmapIdentity(image)) } }
        page.backgrounds.forEach { it.image?.forEachBitmap { image -> add(ReaderBitmapIdentity(image)) } }
        page.borders.forEach { it.borderImage?.bitmap?.let { image -> add(ReaderBitmapIdentity(image)) } }
        page.authorPageBackgroundImage?.forEachBitmap { add(ReaderBitmapIdentity(it)) }
        page.galleries.forEach { gallery -> gallery.frames.forEach { frame -> frame.pages.forEach(::visit) } }
    }
    pages.forEach(::visit)
}

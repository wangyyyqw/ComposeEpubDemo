package dev.composeepub.engine

import kotlinx.coroutines.CoroutineScope
import okio.Path

/** 可持久化的已确认位置。按书保存，CFI 是恢复依据，页号只用于消歧。 */
data class EpubLocation(val cfi: String, val pageHint: EpubLocationHint? = null)

/** 章内页号从零开始。连续滚动的偏移以切片顶部为原点，单位为 CSS 像素。 */
data class EpubLocationHint(
    val pageIndex: Int,
    val contentRevision: String,
    val layoutFingerprint: String? = null,
    val scrollOffset: Float? = null,
)

/** [contentRevision] 由宿主根据当前文件提供，未提供或版本不符时仅使用原文 CFI。 */
class EpubResumeRequest(
    val file: Path,
    val initialLocation: EpubLocation? = null,
    val contentRevision: String? = null,
)

internal fun EpubPosition.location() = EpubLocation(cfi, pageHint?.let {
    EpubLocationHint(it.pageIndex, it.contentRevision, it.layoutFingerprint, it.scrollOffset)
})

/** 与 [read] 共用开书和资源生命周期。连续阅读请在首次排版前启用滚动。 */
suspend fun <T> EpubEngine.readWithLocation(
    request: EpubResumeRequest,
    onLocationChanged: (EpubLocation) -> Unit = {},
    block: suspend CoroutineScope.(EpubReadingSession) -> T,
): T = withBook(
    request.file,
    initialPosition = request.initialLocation?.let { position ->
        EpubPosition(position.cfi, position.pageHint?.let {
            EpubPageHint(it.pageIndex, it.contentRevision, it.layoutFingerprint, it.scrollOffset)
        })
    },
    contentRevision = request.contentRevision,
    onPositionChanged = { onLocationChanged(it.location()) },
) { session ->
    val reader = session.reading
    try {
        block(reader)
    } finally {
        reader.scrolling.flush()
    }
}

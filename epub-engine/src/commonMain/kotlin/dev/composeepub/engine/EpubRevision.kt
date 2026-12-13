package dev.composeepub.engine

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.position.RevisionRelocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Path

enum class EpubRevisionKind { Progress, Bookmark, Note }

/** 已核实原位置、迁移到新位置、仅进度可用的近似位置、保留原记录待确认。 */
enum class EpubRevisionStatus { Verified, Relocated, Approximate, Pending }

/** [location] 接受点 CFI 或同章范围 CFI。旧页码提示仅随原记录返回，不参与匹配。 */
class EpubRevisionRecord(val kind: EpubRevisionKind, val location: EpubLocation)

/**
 * [location] 是新书的起点。范围还会返回 [endCfi]，两端同章时另有合并的 [rangeCfi]。
 * [status] 为 Pending 时三个位置均为空，宿主应保留 [original]。近似结果仅提供起点。
 */
class EpubRevisionResult internal constructor(
    val original: EpubRevisionRecord,
    val status: EpubRevisionStatus,
    val location: EpubLocation? = null,
    val endCfi: String? = null,
    val rangeCfi: String? = null,
)

/**
 * 按输入顺序返回迁移建议。宿主提供与旧记录对应的原书和修订版，并自行决定是否采纳结果。
 * 在后台读取两份 EPUB，不分页、不写文件。无效 CFI 逐条待确认，文件读取失败和取消向调用方传播。
 */
suspend fun relocateEpubPositions(
    oldFile: Path,
    newFile: Path,
    records: List<EpubRevisionRecord>,
): List<EpubRevisionResult> = withContext(Dispatchers.IO) {
    if (records.isEmpty()) return@withContext emptyList()
    val old = EpubBook.open(oldFile)
    try {
        ensureActive()
        val new = EpubBook.open(newFile)
        try {
            RevisionRelocator(old, new) { ensureActive() }.relocate(records)
        } finally {
            new.close()
        }
    } finally {
        old.close()
    }
}

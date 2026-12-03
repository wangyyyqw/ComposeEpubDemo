package dev.composeepub.demo.position

data class BookProgressLocation(val chapterIndex: Int, val chapterRatio: Double)

/** ZIP 未压缩字节权重乘以章内原文 UTF-16 比例；不持有归档、DOM 或分页结果。 */
class BookProgressIndex private constructor(
    val chapterWeights: List<Long>,
    val excluded: Set<Int>,
    val estimated: Boolean,
) {
    val chapterStarts: List<Long> = chapterWeights.runningFold(0L, Long::plus).dropLast(1)
    val totalWeight: Long = chapterWeights.sum()
    private val readable = chapterWeights.indices.filter { chapterWeights[it] > 0 }

    fun percentOf(chapterIndex: Int, chapterRatio: Double): Double = when {
        totalWeight <= 0 || chapterIndex < 0 -> 0.0
        chapterIndex >= chapterWeights.size -> 1.0
        else -> ((chapterStarts[chapterIndex] + chapterWeights[chapterIndex] * chapterRatio.unitRatio()) /
            totalWeight).coerceIn(0.0, 1.0)
    }

    /** 精确章边界选下一可读章；100% 选最后可读章尾，全部排除时为空。 */
    fun locate(percent: Double): BookProgressLocation? {
        if (totalWeight <= 0) return null
        val target = percent.unitRatio() * totalWeight
        if (target >= totalWeight) return BookProgressLocation(readable.last(), 1.0)
        var low = 0
        var high = readable.lastIndex
        while (low < high) {
            val middle = (low + high) ushr 1
            val chapter = readable[middle]
            if (target >= chapterStarts[chapter] + chapterWeights[chapter]) low = middle + 1 else high = middle
        }
        val chapter = readable[low]
        return BookProgressLocation(chapter, ((target - chapterStarts[chapter]) / chapterWeights[chapter]).unitRatio())
    }

    companion object {
        const val algorithmVersion: Int = 1

        /** 任一可读章大小未知/非法或全部为空时，整本可读章等权，不混用字节与单位权重。 */
        fun fromUncompressedSizes(sizes: List<Long?>, excluded: Set<Int> = emptySet()): BookProgressIndex {
            val omitted = excluded.filterTo(mutableSetOf()) { it in sizes.indices }
            val unknown = sizes.indices.any { it !in omitted && (sizes[it] == null || sizes[it]!! < 0) }
            val weights = sizes.mapIndexed { index, size -> if (index in omitted) 0L else size ?: 0L }
            val estimated = unknown || weights.all { it == 0L }
            return BookProgressIndex(
                if (estimated) sizes.indices.map { if (it in omitted) 0L else 1L } else weights,
                omitted.toSet(), estimated,
            )
        }
    }
}

internal fun Double.unitRatio(): Double = if (isNaN()) 0.0 else coerceIn(0.0, 1.0)

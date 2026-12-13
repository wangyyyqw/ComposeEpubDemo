package dev.composeepub.engine

import okio.Path

/**
 * [EpubEngine.withPaginationCache] 的独立缓存目录和磁盘字节预算。零预算禁用缓存。
 * [EpubEngine.withBook] 的 contentRevision 应在书籍内容变化时更新，未提供时不读写索引。
 * 索引用于优先交付目标页与复用已验证的文字页界，不持久化正文、位图、阅读进度或绘制对象。
 */
class EpubPaginationCacheOptions(
    val directory: Path,
    val maxBytes: Long = 64L * 1024 * 1024,
) {
    init {
        require(maxBytes >= 0) { "分页缓存容量不能为负数" }
    }
}

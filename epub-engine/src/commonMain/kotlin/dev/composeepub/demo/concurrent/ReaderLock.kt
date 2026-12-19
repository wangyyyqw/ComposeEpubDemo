package dev.composeepub.demo.concurrent

/** 保护跨线程同步读取的短临界区；同线程重入不阻塞。 */
@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
internal expect class ReaderLock() {
    fun <T> withLock(block: () -> T): T
}

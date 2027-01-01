package dev.epubflux.ui

internal actual fun usesNativeImageSampling(planner: ((ByteArray, Int?) -> ReaderImageDecodePlan?)?): Boolean = false

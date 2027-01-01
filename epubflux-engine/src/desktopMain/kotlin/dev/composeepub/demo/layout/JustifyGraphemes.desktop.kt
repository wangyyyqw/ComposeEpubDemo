package dev.composeepub.demo.layout

import org.jetbrains.skia.BreakIterator

internal actual fun justifyGraphemeBoundaries(text: String, checkCancellation: () -> Unit): List<Int> {
    val iterator = BreakIterator.makeCharacterInstance("und")
    try {
        iterator.setText(text)
        return buildList {
            var offset = iterator.first()
            while (offset != BreakIterator.DONE) {
                checkCancellation()
                add(offset)
                offset = iterator.next()
            }
        }
    } finally {
        iterator.close()
    }
}

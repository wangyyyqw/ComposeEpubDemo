package dev.composeepub.demo.layout

import android.icu.text.BreakIterator
import java.util.Locale

internal actual fun justifyGraphemeBoundaries(text: String, checkCancellation: () -> Unit): List<Int> {
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(text)
    return buildList {
        var offset = iterator.first()
        while (offset != BreakIterator.DONE) {
            checkCancellation()
            add(offset)
            offset = iterator.next()
        }
    }
}

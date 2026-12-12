package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.composeepub.demo.library.BookEntry

@Composable
internal fun ShelfBookExportControls(
    book: BookEntry,
    enabled: Boolean,
    exporting: Boolean,
    message: String?,
    onExport: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        TextButton(
            onClick = onExport,
            enabled = enabled && !exporting,
            modifier = Modifier.semantics { contentDescription = "导出《${book.title}》原书 EPUB" },
        ) {
            Text(if (exporting) "正在导出…" else "导出原书 EPUB")
        }
        message?.let { ReaderNotice(it, Modifier.fillMaxWidth()) }
    }
}

package dev.epubflux.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ShelfSearch(state: BookshelfState, onChange: (String) -> Unit, onImport: () -> Unit) {
    val enabled = state.ready && state.loading == null
    val focus = LocalFocusManager.current
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 11.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicTextField(
            value = state.query, onValueChange = onChange, enabled = enabled, singleLine = true,
            modifier = Modifier.weight(1f).semantics { contentDescription = "搜索书名或作者" },
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Serif, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        ) { field ->
            SearchContent(state.query.isEmpty(), enabled, { onChange("") }, field)
        }
        IconButton(onClick = { focus.clearFocus(); onImport() }, enabled = enabled) {
            Box(Modifier.size(38.dp).alpha(if (enabled) 1f else 0.45f).background(Color(0xFFE9ECF1), CircleShape), contentAlignment = Alignment.Center) {
                Icon(ImportIcon, "导入 EPUB 或 TXT", Modifier.size(21.dp), tint = Color.Unspecified)
            }
        }
    }
}

@Composable
private fun SearchContent(empty: Boolean, enabled: Boolean, onClear: () -> Unit, field: @Composable () -> Unit) {
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.fillMaxWidth().background(Color(0xFFF8F9FC), CircleShape)
                .border(1.dp, Color(0xFFE9EDF3), CircleShape).padding(start = 10.dp).heightIn(min = 38.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(ReaderMenuIcons.Search, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(end = if (empty) 12.dp else 44.dp), contentAlignment = Alignment.CenterStart) {
                if (empty) Text("搜索书名或作者", color = Color(0xFF717985), fontFamily = FontFamily.Serif,
                    style = MaterialTheme.typography.bodyMedium, fontSize = 13.sp, maxLines = 1)
                field()
            }
        }
        if (!empty) IconButton(onClick = onClear, enabled = enabled, modifier = Modifier.align(Alignment.CenterEnd)) {
            Icon(CloseIcon, "清除搜索", Modifier.size(16.dp))
        }
    }
}

@Composable
internal fun ShelfViewControls(state: BookshelfState, actions: BookshelfActions, onSelect: () -> Unit) {
    val enabled = state.ready && state.loading == null
    val selecting = state.selection.active
    val grid = state.preferences.grid
    val colors = MaterialTheme.colorScheme
    val canSelect = enabled && (state.books.isNotEmpty() || selecting)
    IconButton(onClick = onSelect, enabled = canSelect, modifier = Modifier.alpha(if (canSelect) 1f else 0.4f)) {
        Icon(if (selecting) CloseIcon else SelectIcon, if (selecting) "退出多选" else "多选", Modifier.size(21.dp),
            tint = if (selecting) colors.primary else Color.Unspecified)
    }
    IconButton(onClick = { actions.onPreferencesChange { it.copy(grid = !it.grid) } }, enabled = enabled) {
        Icon(if (grid) ReaderMenuIcons.Contents else GridIcon, if (grid) "列表视图" else "宫格视图",
            Modifier.size(22.dp), tint = colors.onSurfaceVariant)
    }
}

private fun shelfIcon(name: String, fill: (PathBuilder.() -> Unit)? = null, draw: PathBuilder.() -> Unit) = ImageVector.Builder(
    name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    if (fill != null) path(fill = SolidColor(ShelfColors.onSurfaceVariant), pathBuilder = fill)
    path(stroke = SolidColor(ShelfColors.primary), strokeLineWidth = 2.1f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = draw)
}.build()

private val ImportIcon = shelfIcon("导入", fill = {
    moveTo(3f, 17f); lineTo(6f, 13f); lineTo(9f, 16f); lineTo(15f, 16f)
    lineTo(18f, 13f); lineTo(21f, 17f); lineTo(21f, 20f); lineTo(3f, 20f); close()
}) {
    moveTo(12f, 3f); lineTo(12f, 14f)
    moveTo(7.5f, 10f); lineTo(12f, 14.5f); lineTo(16.5f, 10f)
}

private val SelectIcon = shelfIcon("多选", fill = {
    moveTo(7f, 7f); lineTo(21f, 7f); lineTo(21f, 21f); lineTo(7f, 21f); close()
    moveTo(9f, 14f); lineTo(13f, 18f); lineTo(19f, 11f); lineTo(17.5f, 10f)
    lineTo(13f, 15f); lineTo(10.5f, 12.5f); close()
}) {
    moveTo(3f, 15f); lineTo(3f, 3f); lineTo(15f, 3f)
}

private val GridIcon = shelfIcon("宫格") {
    for (x in listOf(4f, 14f)) for (y in listOf(4f, 14f)) {
        moveTo(x, y); lineTo(x + 6f, y); lineTo(x + 6f, y + 6f); lineTo(x, y + 6f); close()
    }
}

private val CloseIcon = shelfIcon("关闭") {
    moveTo(5f, 5f); lineTo(19f, 19f); moveTo(19f, 5f); lineTo(5f, 19f)
}

internal val ShelfChevron = shelfIcon("展开") {
    moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f)
}

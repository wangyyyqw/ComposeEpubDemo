package dev.composeepub.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.engine.EpubGallery
import dev.composeepub.engine.galleryItems
import dev.composeepub.engine.selectGalleryFrame
import kotlin.math.roundToInt

/** 选帧只属于当前阅读窗口，原始页仍用于进度、翻页和异步资源校验。 */
internal class ReaderGallerySelection {
    private val selected = mutableStateMapOf<ReaderPage, ReaderPage>()

    fun displayed(source: ReaderPage): ReaderPage = selected[source] ?: source

    fun move(source: ReaderPage, index: Int, direction: Int) {
        val page = displayed(source)
        val gallery = page.galleryItems()[index]
        val next = (gallery.selectedFrameIndex + direction).mod(gallery.frames.size)
        selected[source] = page.selectGalleryFrame(index, next)
    }
}

@Composable
internal fun ReaderGallerySelection.Controls(source: ReaderPage, origin: Offset) {
    val page = displayed(source)
    val galleries = remember(page) { page.galleryItems() }
    galleries.forEachIndexed { index, gallery ->
        if (gallery.frames.size > 1 && gallery.indicatorHeight > 0f) {
            GalleryStepper(gallery, origin) { move(source, index, it) }
        }
    }
}

@Composable
private fun GalleryStepper(gallery: EpubGallery, origin: Offset, move: (Int) -> Unit) {
    val rect = gallery.rect
    val width = minOf(132f, rect.width)
    val count = gallery.frames.size
    val current = gallery.selectedFrameIndex + 1
    Row(Modifier.absoluteOffset {
        IntOffset((origin.x + (rect.center.x - width / 2) * density).roundToInt(),
            (origin.y + (rect.bottom - gallery.indicatorHeight) * density).roundToInt())
    }.size(width.dp, gallery.indicatorHeight.dp).background(Color(0xD9212121), CircleShape)) {
        for (direction in -1..1) {
            val label = when (direction) {
                -1 -> "上一张"
                1 -> "下一张"
                else -> "第 $current 张，共 $count 张，点击切换下一张"
            }
            Box(Modifier.weight(1f).height(gallery.indicatorHeight.dp)
                .semantics { contentDescription = label }
                .clickable(role = Role.Button) { move(if (direction == -1) -1 else 1) },
                contentAlignment = Alignment.Center) {
                val text = when (direction) {
                    -1 -> "‹"
                    1 -> "›"
                    else -> "$current / $count"
                }
                Text(text, color = Color.White, fontSize = if (direction == 0) 12.sp else 18.sp,
                    lineHeight = 20.sp, maxLines = 1)
            }
        }
    }
}

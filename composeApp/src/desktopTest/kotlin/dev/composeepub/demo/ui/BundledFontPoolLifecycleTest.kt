package dev.composeepub.demo.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class BundledFontPoolLifecycleTest {
    @Test
    fun 固定字体池复用租约并在新解析器中重新校验资源() {
        val reads = AtomicInteger()
        val parent = Thread.currentThread().contextClassLoader
        val loader = object : ClassLoader(parent) {
            override fun getResourceAsStream(name: String): InputStream? {
                if (name == "reader-fonts/MoyuSerif-Regular.otf") reads.incrementAndGet()
                return parent?.getResourceAsStream(name)
            }
        }
        val supply = desktopApplicationFontSupply(loader)
        val chapter = StyledChapter(
            StyledElement("body", emptyMap(), CssStyle(), emptyList()),
            listOf(CssFontFace("builtin_song", listOf(CssFontSource.Resource("MoyuSerif-Regular.otf")))),
        )
        val widths = mutableListOf<Int>()

        fun measure(platform: ReaderFontPlatform, resolver: Lazy<androidx.compose.ui.text.font.FontFamily.Resolver>) {
            val fonts = platform.bookFonts(resolver)
            val lease = fonts.chapterLease(chapter) { error("固定应用字体不应读取 EPUB 字体") }
            try {
                val family = assertNotNull(lease.resolve(listOf("builtin_song")), "应保留应用字体覆盖信息")
                assertTrue(lease.resolutions.last().loaded.contains("builtin_song"), "应用字体应进入解析结果")
                val layout = TextMeasurer(resolver.value, Density(1f), LayoutDirection.Ltr).measure(
                    AnnotatedString("天地玄黄"), TextStyle(fontFamily = family, fontSize = 18.sp),
                )
                assertTrue(layout.size.width > 0, "池中字体应可实际排版")
                widths += layout.size.width
            } finally { lease.close(); fonts.close() }
        }

        val platform = desktopReaderFontPlatform().withApplicationFonts(supply)
        val resolver = lazy(platform.createResolver)
        measure(platform, resolver)
        measure(platform, resolver)
        assertEquals(1, reads.get(), "同一解析器的第二次租约应复用已校验字体")

        val nextPlatform = desktopReaderFontPlatform().withApplicationFonts(supply)
        measure(nextPlatform, lazy(nextPlatform.createResolver))
        assertEquals(2, reads.get(), "新解析器重载字体时应经原供给重新校验摘要")
        assertEquals(widths.first(), widths[1], "同一解析器复用不应改变字形度量")
        assertEquals(widths.first(), widths.last(), "新解析器重载不应改变字形度量")
    }
}

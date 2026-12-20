import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class MediaTest {
    private val png = ByteArrayOutputStream().use {
        ImageIO.write(BufferedImage(36, 24, BufferedImage.TYPE_INT_RGB), "png", it)
        it.toByteArray()
    }

    @Test
    fun 多看封面返回书内资源并限制读取大小() = withFixture(
        cover = png,
        resources = mapOf("active.png" to png, "曲 目.mp3" to byteArrayOf(1, 2), "movie.mp4" to byteArrayOf(3)),
        firstBody = """<p><audio class="duokan-audio" placeholder="cover.png" title="海" controls="controls"
            activestate="active.png"><source src="https://example.org/movie.mp4"/>
            <source src="//example.org/movie.mp4"/><source src="曲%20目.mp3" type="audio/mpeg"/></audio>
            <video class="duokan-video" poster="cover.png" src="movie.mp4"/></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val points = page.data.images.map { it.contentRect.center }
                val audio = assertIs<EpubMedia.Playback>(page.mediaAt(points.first()))
                assertFalse(audio.video)
                assertTrue(audio.controls)
                assertEquals("海", audio.title)
                assertEquals("active.png", audio.activeImagePath)
                assertEquals("cover.png", audio.previewImagePath)
                val source = audio.sources.single()
                assertEquals("audio/mpeg", source.mediaType)
                assertEquals("曲 目.mp3", source.resourcePath)
                assertNull(book.readResource(source.resourcePath, 1))
                assertContentEquals(byteArrayOf(1, 2), book.readResource(source.resourcePath, 2))
                val video = assertIs<EpubMedia.Playback>(page.mediaAt(points.last()))
                assertTrue(video.video)
                assertEquals("movie.mp4", video.sources.single().resourcePath)
                assertNull(page.mediaAt(Offset(-1f, -1f)))
            }
        }
    }

    @Test
    fun 交互图标题仅随末图返回且滚动图集按当前帧命中() = withFixture(
        cover = png,
        firstBody = """<div class="duokan-image-single"><p class="duokan-image-maintitle">山<b>海</b></p>
            <img src="cover.png"/><img src="cover.png"/><p class="duokan-image-subtitle">灯塔</p></div>
            <div class="duokan-image-gallery">
            <div class="duokan-image-gallery-cell"><img src="cover.png"/></div>
            <div class="duokan-image-gallery-cell"><img src="cover.png"/><p class="duokan-image-maintitle">帆</p></div>
            </div>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 480)
                val images = page.data.images.map { assertIs<EpubMedia.Image>(page.mediaAt(it.contentRect.center)) }
                assertNull(images.first().title)
                assertEquals("山海", images.last().title)
                assertEquals("灯塔", images.last().subtitle)
                book.scrolling.enabled = true
                val view = book.scrolling.slices.first { it.data.galleries.isNotEmpty() }.withGalleryFrame(0, 1)
                val gallery = view.data.galleries.single()
                assertEquals("cover.png", gallery.frames.last().imageResourcePath)
                val point = gallery.rect.topLeft + Offset(10f, 10f)
                assertEquals("帆", assertIs<EpubMedia.Image>(view.mediaAt(point)).title)
            }
        }
    }

    @Test
    fun 重叠的多看音频与脚注按层级和点击穿透规则响应() = withFixture(
        cover = png, resources = mapOf("song.mp3" to byteArrayOf(1, 2)),
        firstBody = """
            <style>
                audio,p{position:relative;display:block;width:120px;height:40px;margin:0}
                audio{z-index:1} p{margin-top:-40px;z-index:2;font:20px/40px sans-serif}
                p{pointer-events:none} a{pointer-events:auto}
            </style>
            <audio class="duokan-audio" placeholder="cover.png" src="song.mp3"/>
            <p><a class="duokan-footnote" href="#missing" alt="海上灯塔">山</a>海</p>
        """,
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val start = page.sourceText.indexOf("山海")
                val (first, second) = page.boundsForRange(start, start + 2).map { it.center }
                val image = page.data.images.single()
                assertTrue(image.contentRect.contains(first) && image.contentRect.contains(second))
                assertNull(page.mediaAt(first))
                assertEquals(EpubLinkResult.Footnote, page.openLinkAt(first))
                assertEquals("海上灯塔", book.footnote.value?.text)
                book.dismissFootnote()
                assertEquals(image.cfi, page.cfiAt(second))
                assertIs<EpubMedia.Playback>(page.mediaAt(second))
                book.scrolling.enabled = true
                val slice = book.scrolling.slices.first { it.chapterIndex == 0 }
                val (note, audio) = slice.boundsForRange(start, start + 2).map { it.center }
                assertNull(slice.mediaAt(note))
                assertIs<EpubMedia.Playback>(slice.mediaAt(audio))
                assertEquals(EpubLinkResult.Footnote, slice.openLinkAt(note))
            }
        }
    }

    @Test
    fun 图集帧预览优先使用正文图并保留纯背景帧() = withFixture(
        cover = png, resources = mapOf("frame.png" to png),
        firstBody = """<div class="custom duokan-image-gallery extra">
            <div class="duokan-image-gallery-cell extra" style="background-image:url(frame.png)">
                <img src="cover.png" style="display:block"/>
            </div>
            <div class="extra duokan-image-gallery-cell" style="height:24px;background-image:url(frame.png)"></div>
            </div>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val gallery = page.data.galleries.single()
                val hit = assertIs<EpubMedia.Image>(page.mediaAt(gallery.rect.topLeft + Offset(8f, 8f)))
                assertEquals("cover.png", hit.resourcePath)
                assertEquals(listOf(hit.resourcePath, "frame.png"), gallery.frames.map { it.imageResourcePath })
                val preview = page.data.withGalleryFrame(0, 1).galleries.single()
                assertEquals("frame.png", preview.frames[preview.selectedFrameIndex].imageResourcePath)
            }
        }
    }

    @Test
    fun 全屏交互图在重排后返回实际变体并保留原文位置() {
        val slim = ByteArrayOutputStream().use {
            ImageIO.write(BufferedImage(24, 36, BufferedImage.TYPE_INT_RGB), "png", it)
            it.toByteArray()
        }
        withFixture(
            cover = png, resources = mapOf("cover~slim.png" to slim),
            firstProperties = "page-spread-left duokan-page-fullscreen-interactive",
            firstBody = """<img width="32" src="cover.png"/>""",
        ) { file, cache ->
            runBlocking {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val point = Offset(120f, 120f)
                    val page = book.layout(360, 240)
                    assertTrue(page.data.images.single().fullPage)
                    val cfi = assertNotNull(page.cfiAt(point))
                    val original = assertIs<EpubMedia.Image>(page.mediaAt(point))
                    assertEquals("cover.png", original.resourcePath)
                    assertContentEquals(png, book.readResource(original.resourcePath, 4096))
                    val portrait = book.layout(240, 360)
                    assertNull(page.mediaAt(point))
                    assertEquals(cfi, portrait.cfiAt(point))
                    val media = assertIs<EpubMedia.Image>(portrait.mediaAt(point))
                    assertEquals("cover~slim.png", media.resourcePath)
                    assertEquals(portrait.data.images.single().resourcePath, media.resourcePath)
                    assertContentEquals(slim, book.readResource(media.resourcePath, 4096))
                    book.scrolling.enabled = true
                    val slice = book.scrolling.slices.first { it.chapterIndex == 0 }
                    assertEquals(cfi, slice.cfiAt(point))
                    assertEquals(media.resourcePath, assertIs<EpubMedia.Image>(slice.mediaAt(point)).resourcePath)
                }
            }
        }
    }

    @Test
    fun 全屏交互与左右跨页使用整图资源且保留裁切方向() {
        for ((flag, left) in listOf("interactive" to -60f, "spread-left" to 0f, "spread-right" to -120f)) {
            withFixture(
                cover = png, firstProperties = "duokan-page-fullscreen-$flag",
                firstBody = """<img src="cover.png"/>""",
            ) { file, cache ->
                runBlocking {
                    desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                        val page = book.layout(240, 240)
                        val image = page.data.images.single()
                        assertEquals(left, assertNotNull(image.bitmapDestination()).left, flag)
                        val hit = assertIs<EpubMedia.Image>(page.mediaAt(Offset(8f, 8f)), flag)
                        assertContentEquals(png, book.readResource(hit.resourcePath, 4096))
                    }
                }
            }
        }
    }

    @Test
    fun 全屏交互与适窗并存时留白不接收点击() = withFixture(
        cover = png, firstProperties = "duokan-page-fullscreen-interactive duokan-page-fitwindow",
        firstBody = """<object data="cover.png" type="image/png"/>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(240, 240)
                assertNull(page.mediaAt(Offset(8f, 8f)))
                val hit = assertIs<EpubMedia.Image>(page.mediaAt(Offset(120f, 120f)))
                assertEquals("cover.png", hit.resourcePath)
            }
        }
    }

    @Test
    fun 全屏交互不吞正文也不为普通图和无效来源添加点击() {
        val flag = "duokan-page-fullscreen-interactive"
        val image = """<img src="cover.png"/>"""
        for ((properties, body) in listOf(
            "duokan-page-fullscreen" to image, "page-spread-left" to image, "$flag-extra" to image,
            flag to "<p>正文</p>$image", flag to image + image,
            flag to """<img src="data:image/png;base64,YQ=="/>""",
            flag to """<img style="pointer-events:none" src="cover.png"/>""",
            flag to """<img src="missing.png"/>""", flag to """<img src="https://example.org/cover.png"/>""",
        )) {
            withFixture(cover = png, firstProperties = properties, firstBody = body) { file, cache ->
                runBlocking {
                    val options = EpubImageOptions(sources = EpubImageSources(remote = EpubRemoteMode.Disabled))
                    desktopEpubEngine(cache).withImages(options).read(EpubReadingRequest(file)) { book ->
                        val page = book.layout(240, 240)
                        if ("正文" in body) assertTrue("正文" in page.sourceText)
                        assertTrue(page.data.images.isNotEmpty())
                        for (item in page.data.images) assertNull(page.mediaAt(item.contentRect.center), body)
                    }
                }
            }
        }
    }

    @Test
    fun 全屏交互的矢量图片按精确键读取且翻页预览不会提交位置() = withFixture(
        firstProperties = "duokan-page-fullscreen-interactive",
        resources = mapOf("图#片.png" to png),
        firstBody = """<svg xmlns="http://www.w3.org/2000/svg"><image href="图%23片.png"/></svg>""",
        secondBody = """<img src="图%23片.png"/>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(240, 240)
                val point = Offset(120f, 120f)
                val cfi = assertNotNull(page.cfiAt(point))
                val media = assertIs<EpubMedia.Image>(page.mediaAt(point))
                assertEquals("图#片.png", media.resourcePath)
                assertContentEquals(png, book.readResource(media.resourcePath, 4096))
                assertFalse(book.turnPageWithPreview(true) { target ->
                    assertEquals(media.resourcePath, target.images.single().resourcePath)
                    false
                })
                assertEquals(cfi, page.cfiAt(point))
                assertTrue(book.turnPage(true))
                assertNull(page.mediaAt(point))
                assertNull(assertNotNull(book.currentPage).mediaAt(point))
            }
        }
    }
}

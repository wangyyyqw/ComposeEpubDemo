@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.composeepub.demo.ui

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.ReaderQuitLifecycle
import dev.composeepub.demo.ReaderWindowLifecycle
import dev.composeepub.demo.rememberReaderCloseRequest
import java.awt.Frame
import java.awt.desktop.QuitHandler
import java.awt.desktop.QuitResponse
import java.awt.event.WindowEvent
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import org.jetbrains.skia.Surface

class ReaderAppLifecycleTest {
    @Test
    fun `系统退出先取消即时quit并与关闭按钮共用一次等待屏障`() = runBlocking {
        val scene = CanvasLayersComposeScene(size = IntSize(120, 120), density = Density(1f), coroutineContext = coroutineContext)
        val surface = Surface.makeRasterN32Premul(120, 120)
        val saved = CompletableDeferred<Unit>()
        var handler: QuitHandler? = null
        var windowClose: (() -> Unit)? = null
        var closing = 0
        var exited = 0
        var cancelled = 0
        var performed = 0
        val register: (QuitHandler?) -> Unit = { handler = it }
        val response = object : QuitResponse {
            override fun cancelQuit() { cancelled++ }
            override fun performQuit() { performed++ }
        }
        try {
            scene.setContent {
                val scope = rememberCoroutineScope()
                val request = rememberReaderCloseRequest(scope, { closing++; saved.await(); null }, { exited++ })
                windowClose = request
                ReaderQuitLifecycle(scope, request, register)
            }
            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
            withContext(Dispatchers.Default) { repeat(2) { assertNotNull(handler).handleQuitRequestWith(null, response) } }
            withTimeout(5_000) { while (closing == 0) delay(1) }
            assertNotNull(windowClose).invoke()
            assertEquals(2, cancelled)
            assertEquals(0, performed)
            assertEquals(1, closing)
            assertEquals(0, exited, "保存屏障未完成时不能退出")
            saved.complete(Unit)
            withTimeout(5_000) { while (exited == 0) delay(1) }
            assertEquals(1, exited)
            scene.setContent { }
            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
            assertNull(handler, "组合释放应把平台退出handler恢复默认null")
        } finally { saved.complete(Unit); scene.close(); surface.close() }
    }

    @Test
    fun `隐藏Frame真实注册失焦和最小化监听并在组合卸载后移除`() = runBlocking {
        val window = withContext(Dispatchers.Swing) { Frame() }
        val focusCount = window.windowFocusListeners.size
        val stateCount = window.windowStateListeners.size
        val scene = CanvasLayersComposeScene(size = IntSize(120, 120), density = Density(1f), coroutineContext = coroutineContext)
        val surface = Surface.makeRasterN32Premul(120, 120)
        var flushed = 0
        try {
            scene.setContent { ReaderWindowLifecycle(window) { flushed++ } }
            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
            assertEquals(focusCount + 1, window.windowFocusListeners.size)
            assertEquals(stateCount + 1, window.windowStateListeners.size)
            withContext(Dispatchers.Swing) {
                window.windowFocusListeners.forEach { it.windowLostFocus(WindowEvent(window, WindowEvent.WINDOW_LOST_FOCUS)) }
                window.windowStateListeners.forEach { it.windowStateChanged(WindowEvent(window,
                    WindowEvent.WINDOW_STATE_CHANGED, Frame.NORMAL, Frame.ICONIFIED)) }
                window.windowStateListeners.forEach { it.windowStateChanged(WindowEvent(window,
                    WindowEvent.WINDOW_STATE_CHANGED, Frame.ICONIFIED, Frame.ICONIFIED)) }
            }
            assertEquals(2, flushed, "同一次iconify状态不重复刷新，失焦和首次最小化只提交进度")
            scene.setContent { }
            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
            assertEquals(focusCount, window.windowFocusListeners.size)
            assertEquals(stateCount, window.windowStateListeners.size)
        } finally {
            scene.close()
            surface.close()
            withContext(Dispatchers.Swing) { window.dispose() }
        }
    }

    @Test
    fun `正式App组合向宿主注册等待入口且卸载后解除绑定`() = runBlocking {
        val root = Files.createTempDirectory("reader-app-lifecycle-").toString().toPath()
        val scene = CanvasLayersComposeScene(size = IntSize(640, 800), density = Density(1f), coroutineContext = coroutineContext)
        val surface = Surface.makeRasterN32Premul(640, 800)
        var flush: (suspend () -> Unit)? = null
        var close: (suspend () -> String?)? = null
        try {
            scene.setContent {
                ReaderApp(root / "library", { null }, { null }, onLifecycleReady = { readyFlush, readyClose ->
                    flush = readyFlush
                    close = readyClose
                })
            }
            withTimeout(5_000) {
                while (flush == null || close == null) {
                    scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                    delay(1)
                }
            }
            assertNotNull(flush).invoke()
            val beforeExit = assertNotNull(close)
            assertNull(withTimeout(5_000) { beforeExit() })
            scene.setContent { }
            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
            assertNull(flush)
            assertNull(close)
            assertNull(beforeExit(), "组合卸载后的重复关闭仍有界完成")
        } finally {
            scene.close()
            surface.close()
            FileSystem.SYSTEM.deleteRecursively(root)
        }
    }
}

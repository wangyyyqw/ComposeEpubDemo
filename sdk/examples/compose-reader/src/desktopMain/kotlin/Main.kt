import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import dev.composeepub.engine.desktopEpubEngine
import java.io.File
import java.util.Properties
import okio.Path.Companion.toPath

fun main(args: Array<String>) {
    require(args.size == 1) { "请传入一本 EPUB 的绝对路径" }
    val book = File(args.single()).canonicalFile
    val engine = desktopEpubEngine("build/epub-images".toPath())
    val progress = File("build/reading.properties")
    val positions = Properties()
    if (progress.exists()) progress.inputStream().use { positions.load(it) }
    val saved = positions.getProperty(book.path)
    application {
        Window(title = book.name, onCloseRequest = ::exitApplication) {
            Reader(engine, book.path.toPath(), saved) { cfi ->
                // 系统直接退出时可能跳过窗口关闭回调，位置确认后即保存。
                if (positions.setProperty(book.path, cfi) != cfi) {
                    progress.outputStream().use { positions.store(it, null) }
                }
            }
        }
    }
}

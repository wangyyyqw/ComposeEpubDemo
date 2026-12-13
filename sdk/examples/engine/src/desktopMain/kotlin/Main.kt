import dev.composeepub.engine.desktopEpubEngine
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath

fun main(args: Array<String>) {
    require(args.size == 1) { "请传入一本 EPUB 的绝对路径" }
    val engine = desktopEpubEngine("build/epub-images".toPath())
    runBlocking { readPages(engine, args.single().toPath()) }
}

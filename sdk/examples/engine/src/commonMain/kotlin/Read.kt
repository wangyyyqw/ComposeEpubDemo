import dev.composeepub.engine.EpubEngine
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.read
import okio.Path

suspend fun readPages(engine: EpubEngine, path: Path) {
    engine.read(EpubReadingRequest(path)) { book ->
        val first = book.layout(360, 480, fontSize = 18f)
        println("《${book.title}》  ${book.chapterTitle}")
        println(first.sourceText)
        if (book.turnPage(forward = true)) {
            println("—— 下一页 ——")
            println(book.currentPage?.sourceText)
        }
        println("原文位置 ${book.currentCfi}")
    }
}

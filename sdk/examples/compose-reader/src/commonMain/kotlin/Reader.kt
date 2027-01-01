import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import dev.epubflux.compose.EpubReader
import dev.epubflux.engine.EpubFlux
import dev.epubflux.engine.EpubReadingRequest
import okio.Path

@Composable
fun Reader(engine: EpubFlux, file: Path, saved: String?, save: (String) -> Unit) {
    EpubReader(
        engine = engine,
        request = EpubReadingRequest(file, saved),
        onCfiChanged = save,
        showError = { BasicText("书籍打开失败，请检查文件是否可读。") },
    )
}

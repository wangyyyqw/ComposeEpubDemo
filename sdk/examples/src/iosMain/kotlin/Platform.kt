import dev.composeepub.engine.iosEpubEngine
import okio.Path.Companion.toPath

fun createEngine(cacheDirectory: String) = iosEpubEngine(cacheDirectory.toPath() / "epub-images")

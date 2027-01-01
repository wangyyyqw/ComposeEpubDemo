import dev.composeepub.engine.iosEpubFlux
import okio.Path.Companion.toPath

fun createEngine(cacheDirectory: String) = iosEpubFlux(cacheDirectory.toPath() / "epub-images")

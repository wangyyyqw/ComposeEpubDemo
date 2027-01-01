import dev.epubflux.engine.iosEpubFlux
import okio.Path.Companion.toPath

fun createEngine(cacheDirectory: String) = iosEpubFlux(cacheDirectory.toPath() / "epub-images")

import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.engine.desktopEpubEngine
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toPath

fun main(args: Array<String>) {
    require(args.size in 1..2) { "请传入 EPUB 绝对路径，可选第二个参数为待新建的帧输出目录" }
    val engine = desktopEpubEngine("build/epub-images".toPath())
    val output = args.getOrNull(1)?.let { Files.createDirectory(File(it).toPath()).toFile() }
    runBlocking {
        val path = args.first().toPath()
        if (output == null) readPages(engine, path)
        else readPages(engine, path) { name, image -> image.savePng(output.resolve("$name.png")) }
    }
}

private fun ImageBitmap.savePng(file: File) {
    val pixels = IntArray(width * height)
    readPixels(pixels)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    image.setRGB(0, 0, width, height, pixels, 0, width)
    check(ImageIO.write(image, "png", file)) { "无法保存 $file" }
    println("已保存 $file")
}

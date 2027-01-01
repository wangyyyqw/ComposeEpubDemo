import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest

plugins {
    kotlin("multiplatform")
    id("com.android.application")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

description = "用于验证 EpubFlux 排版和交互的示例阅读器"

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "EpubFlux"
            isStatic = true
        }
    }

    sourceSets {
        // 桌面和 iOS 使用相同的 Skia 封面解码器，Android 保留原生采样。
        matching { it.name == "desktopMain" || it.name == "iosMain" }.configureEach {
            kotlin.srcDir("src/skiaMain/kotlin")
        }
        commonMain.dependencies {
            implementation(project(":epub-compose"))
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("com.squareup.okio:okio:3.15.0")
            implementation("com.fleeksoft.ksoup:ksoup:0.2.5")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// 切换思源字体目录时，不能复用上一次跳过字体验证的结果。
tasks.withType<Test>().configureEach {
    if (name == "desktopTest") {
        inputs.property("captureFonts", providers.environmentVariable("COMPOSE_EPUB_CAPTURE_FONTS").orElse(""))
    }
}

// Windows 构建机没有 macOS 系统字体和仓外验收样本。完整桌面任务默认仍执行全部断言。
if (providers.gradleProperty("portableDesktopTests").orNull == "true") {
    tasks.withType<Test>().configureEach {
        if (name == "desktopTest") {
            systemProperty("portableDesktopTests", true)
            val fixtureSuites = listOf(
                "CaptureListMarkerTest", "FallbackLineHeightC19Test", "PageEdgeTrimC20Test",
                "InlineBaselineExtentC23Test", "InlineImageMiddleAlignmentTest", "VerticalPaintedOverlapTest",
                "RunFontClusterSelectionTest", "RunFontProjectionProductTest", "ReaderPagePaintSpanOrderTest",
                "GenericAutoHyphenPublicationTest", "ManualHyphenPublicationTest", "PureAutoHyphenPublicationTest",
                "ReaderManualHyphenSessionTest", "ProseSpacingDefaultsLayoutTest", "SpacedParagraphIndentTest",
                "ProseLineFillProductTest", "JustifySpacingPlanTest", "PresentationAlignProseDefaultsTest",
                "TextSpacingTrimLayoutTest", "TextSpacingTrimFrozenOracleTest", "ReaderBackgroundSyntaxPaintTest",
                "ReaderFootnoteImageArrangementTest", "ReaderFootnoteImageFinishTest", "ReaderFootnoteImageRatioTest",
                "ReaderFootnoteImageStateTest", "ReaderFootnoteOverlineMultilinePaintTest", "ReaderFootnoteOverlinePaintTest",
                "ReaderFootnoteOverlineWordPaintTest", "ReaderVerticalDecorationPaintTest", "ReaderVerticalDecorationStrokePaintTest",
            )
            fixtureSuites.forEach { filter.excludeTestsMatching("*.$it") }
            filter.excludeTestsMatching("*.CssTextAutospaceLayoutTest.同字节正式正文*")
            filter.excludeTestsMatching("*.CssTextAutospaceLayoutTest.仅改变挤压模式*")
        }
    }
}

val prepareReaderFontAssets by tasks.registering {
    val manifest = layout.projectDirectory.file("reader-fonts.tsv")
    val directory = providers.gradleProperty("readerFontsDir").orElse(providers.environmentVariable("EPUB_READER_FONTS_DIR"))
    val generated = layout.buildDirectory.dir("generated/readerFontAssets")
    inputs.file(manifest)
    inputs.property("readerFontsDir", directory.orElse(""))
    inputs.files(directory.orNull?.let { fileTree(it) } ?: files())
    outputs.dir(generated)
    doLast {
        val input = file(checkNotNull(directory.orNull) { "请通过 -PreaderFontsDir 或 EPUB_READER_FONTS_DIR 指定固定离线字体目录" })
        check(input.isDirectory) { "固定离线字体目录不存在：$input" }
        val records = manifest.asFile.readLines().filter { it.isNotBlank() && !it.startsWith('#') }.map { it.split('\t') }
        check(records.size == 3 && records.all { it.size == 6 }) { "正式字体清单必须包含两份字体和许可" }
        val sources = records.map { fields ->
            val source = input.resolve(fields[0])
            check(source.isFile && source.length() == fields[4].toLong()) { "字体资源缺失或字节数不符：${fields[0]}" }
            val digest = MessageDigest.getInstance("SHA-256")
            source.inputStream().use { stream ->
                val buffer = ByteArray(64 * 1024)
                var count = stream.read(buffer)
                while (count != -1) { digest.update(buffer, 0, count); count = stream.read(buffer) }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == fields[5]) { "字体资源 SHA-256 不符：${fields[0]}" }
            source
        }
        val output = generated.get().dir("reader-fonts").asFile
        sync { from(sources); into(output) }
        manifest.asFile.copyTo(output.resolve("manifest.tsv"), overwrite = true)
    }
}

if (System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) {
    kotlin.sourceSets.getByName("desktopMain").resources.srcDir(prepareReaderFontAssets)
}

tasks.configureEach {
    if (name.startsWith("merge") && name.endsWith("Assets")) dependsOn(prepareReaderFontAssets)
}

val readerVersion = rootProject.file("sdk/version.txt").readText().trim()

// 次版本和补丁各占两位，末三位留给候选序号，正式版排在同版本所有候选版之后。
fun androidVersionCode(version: String): Int {
    val parts = requireNotNull(Regex("""(\d{1,3})\.(\d{1,2})\.(\d{1,2})(?:-rc\.([1-9]\d{0,2}))?""").matchEntire(version)) {
        "Android 阅读器需要 x.y.z 或 x.y.z-rc.n 格式的 SDK 版本号，当前为 $version"
    }
    val (major, minor, patch, rc) = parts.destructured
    val build = if (rc.isEmpty()) 999 else rc.toInt().also { require(it < 999) { "候选版序号应为 1 至 998" } }
    val code = ((major.toLong() * 100 + minor.toInt()) * 100 + patch.toInt()) * 1000 + build
    require(code <= 2_100_000_000) { "SDK 版本号 $version 超出 Android 构建号范围" }
    return code.toInt()
}

android {
    namespace = "dev.epubflux"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.epubflux"
        minSdk = 24
        targetSdk = 35
        versionCode = androidVersionCode(readerVersion)
        versionName = readerVersion
    }
    sourceSets.getByName("main").assets.srcDir(prepareReaderFontAssets)
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

compose.desktop {
    application {
        mainClass = "dev.epubflux.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "EpubFlux"
            packageVersion = "0.1.0"
            macOS {
                bundleID = "dev.epubflux"
                packageVersion = "1.0.0"
            }
        }
    }
}

// 历史白盒回归跨越两个库。仅测试编译可访问内部实现，应用和库均按公开接口编译。
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (name == "compileTestKotlinDesktop" || name.endsWith("UnitTestKotlinAndroid")) {
        val modules = listOf("epubflux-engine", "epub-compose").map { rootProject.file("$it/build") }
        friendPaths.from(libraries.filter { file -> modules.any { file.startsWith(it) } })
    }
}

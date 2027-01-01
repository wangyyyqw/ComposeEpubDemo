plugins {
    kotlin("multiplatform") version "2.2.21"
    id("org.jetbrains.compose") version "1.9.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

val withReader = providers.gradleProperty("withReader").isPresent

val sdk = providers.gradleProperty("epubSdk").orNull
val epubVersion = if (sdk == null) {
    file("../../sdk/version.txt").readText().trim() + "-SNAPSHOT"
} else {
    val versionFile = file(sdk).resolve("version.txt")
    require(versionFile.isFile) { "请指定包含 version.txt 和 repository/ 的候选包解压根目录。0.1.0 首版不支持当前验收工程。" }
    versionFile.readText().trim()
}

kotlin {
    jvm("desktop")
    sourceSets {
        commonMain.dependencies {
            val library = if (withReader) "epub-compose" else "epubflux-engine"
            implementation("dev.composeepub:$library:$epubVersion")
        }
        val desktopTest by getting {
            if (withReader) kotlin.srcDir("src/readerTest/kotlin")
            dependencies {
                implementation(kotlin("test"))
                if (withReader) implementation(compose.desktop.currentOs)
                else runtimeOnly(compose.desktop.currentOs)
            }
        }
    }
}

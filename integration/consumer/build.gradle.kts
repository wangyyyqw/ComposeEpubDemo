plugins {
    kotlin("multiplatform") version "2.2.21"
    id("org.jetbrains.compose") version "1.9.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

val withReader = providers.gradleProperty("withReader").isPresent

val epubVersion = if (providers.gradleProperty("epubSdk").isPresent) "0.1.0" else "0.1.0-SNAPSHOT"

kotlin {
    jvm("desktop")
    sourceSets {
        commonMain.dependencies {
            val library = if (withReader) "epub-compose" else "epub-engine"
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

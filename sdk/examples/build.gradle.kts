import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.2.21"
    id("com.android.library") version "8.11.1"
    id("org.jetbrains.compose") version "1.9.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

val epubLibrary: String by project
val fromSource = providers.gradleProperty("epubFromSource").orNull.toBoolean()
val epubVersion = if (fromSource) {
    file("../version.txt").readText().trim() + "-SNAPSHOT"
} else {
    file("../../version.txt").readText().trim()
}

kotlin {
    androidTarget { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    jvm("desktop") { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        if (fromSource) {
            val example = if (epubLibrary == "epub-compose") "compose-reader" else "engine"
            commonMain { kotlin.srcDir("$example/src/commonMain/kotlin") }
            getByName("desktopMain").kotlin.srcDir("$example/src/desktopMain/kotlin")
        }
        commonMain.dependencies {
            implementation("dev.epubflux:$epubLibrary:$epubVersion")
            if (epubLibrary == "epub-compose") implementation(compose.foundation)
        }
        val desktopMain by getting {
            dependencies {
                if (epubLibrary == "epub-compose") implementation(compose.desktop.currentOs)
                else runtimeOnly(compose.desktop.currentOs)
            }
        }
    }
}

android {
    namespace = "dev.epubflux.example"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

compose.desktop.application { mainClass = "MainKt" }

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    `maven-publish`
}

description = "EpubFlux 的可选 Compose 阅读组件"

kotlin {
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation { enabled.set(true) }

    androidTarget {
        publishLibraryVariants("release")
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":epubflux-engine"))
            implementation(compose.foundation)
            implementation(compose.material3)
        }
        val desktopMain by getting {
            dependencies { implementation(compose.desktop.common) }
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

android {
    namespace = "dev.composeepub.compose"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

publishing.publications.withType<MavenPublication>().configureEach {
    pom.name.set("EpubFlux Compose 阅读组件")
    pom.description.set(project.description)
}

// 当前 Kotlin 插件将 ABI 检查注册为独立任务，常规检查也要复核公开签名。
tasks.named("check") { dependsOn("checkLegacyAbi") }

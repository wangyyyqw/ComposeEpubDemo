import org.gradle.jvm.tasks.Jar
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    id("com.android.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    `maven-publish`
}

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
            api(compose.runtime)
            api(compose.ui)
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("com.squareup.okio:okio:3.15.0")
            api("com.fleeksoft.ksoup:ksoup:0.2.5")
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}

android {
    namespace = "dev.composeepub.engine"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

description = "EpubFlux 跨平台 EPUB 排版与渲染引擎"

publishing.publications.withType<MavenPublication>().configureEach {
    pom.name.set("EpubFlux")
    pom.description.set(project.description)
}

// 各平台的源码包包含表情属性区间，随源码附上对应的许可。
tasks.withType<Jar>().configureEach {
    if (name.endsWith("sourcesJar", ignoreCase = true)) {
        from("src/commonMain/resources") { include("licenses/Unicode-3.0.txt") }
    }
}

// 当前 Kotlin 插件将 ABI 检查注册为独立任务，常规检查也要复核公开签名。
tasks.named("check") { dependsOn("checkLegacyAbi") }

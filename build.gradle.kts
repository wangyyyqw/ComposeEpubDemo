import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

plugins {
    kotlin("multiplatform") version "2.2.21" apply false
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.compose") version "1.9.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}

val sdkVersion = "0.1.0"
val sdkBuild = gradle.startParameter.taskNames.any { it.removePrefix(":") == "packageEpubSdk" }
val sdkRepository = layout.buildDirectory.dir("sdk/repository")
val libraries = listOf(project(":epub-engine"), project(":epub-compose"))

subprojects {
    group = "dev.composeepub"
    version = if (sdkBuild) sdkVersion else "$sdkVersion-SNAPSHOT"
}

tasks.register("checkPublicApi") {
    group = "verification"
    description = "对照已审核的桌面、Android 和 iOS 签名检查两个 EPUB 库"
    dependsOn(":epub-engine:checkLegacyAbi", ":epub-compose:checkLegacyAbi")
}

// 只在打包时注册文件仓库，日常 publishToMavenLocal 继续发布快照。
if (sdkBuild) {
    val resetRepository = tasks.register<Delete>("resetSdkRepository") { delete(sdkRepository) }
    configure(libraries) {
        pluginManager.withPlugin("maven-publish") {
            extensions.configure<PublishingExtension> {
                repositories.maven {
                    name = "sdk"
                    url = sdkRepository.get().asFile.toURI()
                }
                publications.withType<MavenPublication>().configureEach {
                    pom.licenses {
                        license {
                            name.set("Apache License, Version 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0")
                        }
                    }
                }
            }
            tasks.withType<PublishToMavenRepository>().configureEach { dependsOn(resetRepository) }
        }
    }
}

// 缺少平台产物或许可时，不为不完整的接入包生成校验文件。
fun ZipFile.verifySdk(version: String) {
    fun requireFile(path: String) {
        check((getEntry(path)?.size ?: 0) > 0) { "接入包缺少 $path" }
    }
    for (path in listOf("LICENSE", "THIRD_PARTY_NOTICES.md", "licenses/hyph_en_US.txt",
        "README.md", "CHANGELOG.md", "docs/快速接入.md", "docs/API使用指南.md")) {
        requireFile(path)
    }
    val targets = mapOf("" to "jar", "-android" to "aar", "-desktop" to "jar",
        "-iosarm64" to "klib", "-iossimulatorarm64" to "klib")
    for (library in listOf("epub-engine", "epub-compose")) {
        for ((suffix, type) in targets) {
            val module = library + suffix
            val path = "repository/dev/composeepub/$module/$version/$module-$version"
            for (file in listOf(".$type", ".module", ".pom", "-sources.jar")) requireFile(path + file)
        }
    }
}

tasks.register<Zip>("packageEpubSdk") {
    group = "distribution"
    description = "发布两个库到独立文件仓库，生成接入包和 SHA-256"
    dependsOn("checkPublicApi")
    dependsOn(libraries.map { "${it.path}:publishAllPublicationsToSdkRepository" })
    archiveFileName.set("compose-epub-$sdkVersion.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(sdkRepository) {
        include("dev/composeepub/*/$sdkVersion/**")
        into("repository")
    }
    from("LICENSE", "THIRD_PARTY_NOTICES.md", "CHANGELOG.md", "sdk/README.md")
    from("epub-engine/src/commonMain/resources/hyphenation/LICENSE.txt") {
        into("licenses")
        rename { "hyph_en_US.txt" }
    }
    from("docs") {
        include("快速接入.md", "API使用指南.md")
        into("docs")
    }
    for (example in listOf("engine", "compose-reader")) {
        into("examples/$example") {
            from("sdk/examples/$example") { include("src/**", "gradle.properties") }
            from("sdk/examples") { include("src/**", "settings.gradle.kts", "build.gradle.kts") }
            from("gradlew", "gradlew.bat")
            from("gradle/wrapper") {
                include("gradle-wrapper.properties", "bootstrap.ps1")
                into("gradle/wrapper")
            }
        }
    }
    val checksum = destinationDirectory.file(archiveFileName.map { "$it.sha256" })
    outputs.file(checksum)
    doLast {
        val zip = archiveFile.get().asFile
        ZipFile(zip).use { it.verifySdk(sdkVersion) }
        val hash = MessageDigest.getInstance("SHA-256").digest(zip.readBytes())
        checksum.get().asFile.writeText(hash.joinToString("") { "%02x".format(it) } + "  ${zip.name}\n")
    }
}

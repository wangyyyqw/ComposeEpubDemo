import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

plugins {
    kotlin("multiplatform") version "2.2.21" apply false
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.compose") version "1.9.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}

val sdkVersion = file("sdk/version.txt").readText().trim()
// 版本号也是清理临时仓库时的目录名。
require(sdkVersion.matches(Regex("""[0-9][A-Za-z0-9.-]*"""))) { "无效的 SDK 版本号：$sdkVersion" }
val sdkBuild = gradle.startParameter.taskNames.any { it.removePrefix(":") == "packageEpubSdk" }
val sdkRepository = layout.buildDirectory.dir("sdk/$sdkVersion/repository")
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

val sdkProjects = listOf("examples/engine", "examples/compose-reader", "integration/consumer")

// 按解压后的相对路径检查文档，不能用源码仓库中恰好存在的文件代替。
fun ZipFile.verifySdkGuides(version: String) {
    val link = Regex("""\]\(([^)\r\n]+)\)""")
    for (doc in entries().asSequence().filter { it.name.endsWith(".md") }) {
        val text = getInputStream(doc).bufferedReader().use { it.readText() }
        if (doc.name == "README.md" || doc.name == "docs/快速接入.md") {
            for (module in listOf("epub-engine", "epub-compose")) {
                check("dev.composeepub:$module:$version\"" in text) { "${doc.name} 缺少 $module 的 $version 接入坐标" }
            }
        }
        for (match in link.findAll(text)) {
            val path = match.groupValues[1].substringBefore('#')
            if (path.isEmpty() || "://" in path) continue
            val target = File(doc.name).resolveSibling(path).normalize().invariantSeparatorsPath
            check(getEntry(target) != null) { "接入包 ${doc.name} 的链接缺少目标 $path" }
        }
    }
}

// 缺少平台产物、许可或独立接入工程时，不为不完整的接入包生成校验文件。
fun ZipFile.verifySdk(version: String) {
    fun requireFile(path: String) {
        check((getEntry(path)?.size ?: 0) > 0) { "接入包缺少 $path" }
    }
    for (path in listOf("version.txt", "LICENSE", "THIRD_PARTY_NOTICES.md", "licenses/hyph_en_US.txt",
        "README.md", "CHANGELOG.md", "docs/快速接入.md", "docs/API使用指南.md", "docs/多看扩展兼容性.md")) {
        requireFile(path)
    }
    for (project in sdkProjects) {
        for (file in listOf("gradlew", "gradlew.bat", "gradle/wrapper/gradle-wrapper.properties",
            "gradle/wrapper/bootstrap.ps1", "build.gradle.kts", "settings.gradle.kts", "gradle.properties")) {
            requireFile("$project/$file")
        }
    }
    requireFile("examples/engine/src/desktopMain/kotlin/Main.kt")
    requireFile("examples/compose-reader/src/desktopMain/kotlin/Main.kt")
    requireFile("integration/consumer/src/desktopTest/kotlin/HostRenderingTest.kt")
    requireFile("integration/consumer/src/readerTest/kotlin/ReaderTest.kt")
    verifySdkGuides(version)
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

fun Zip.includeSdkGuides() {
    from("docs") {
        include("快速接入.md", "API使用指南.md", "多看扩展兼容性.md")
        // 书籍兼容说明中的内部测试仅随源码提供。保留定位信息，宿主用例仍可在解压包内打开。
        filesMatching("多看扩展兼容性.md") {
            val source = Regex("""\[([^\]]+)\]\(\.\./(?:composeApp|epub-engine)/src/[^)]+/([^/)]+\.kt)(?:#L(\d+))?\)""")
            filter { line: String ->
                source.replace(line) { match ->
                    val (label, file, number) = match.destructured
                    val location = if (number.isEmpty()) file else "$file:$number"
                    "$label（源码 `$location`）"
                }
            }
        }
        filteringCharset = "UTF-8"
        into("docs")
    }
}

fun Zip.includeSdkProjects() {
    for (example in listOf("engine", "compose-reader")) {
        into("examples/$example") {
            from("sdk/examples/$example") { include("src/**", "gradle.properties") }
            from("sdk/examples") { include("src/**", "settings.gradle.kts", "build.gradle.kts") }
        }
    }
    into("integration/consumer") {
        from("integration/consumer") { include("src/**/*.kt", "build.gradle.kts", "settings.gradle.kts") }
        from("sdk/consumer/gradle.properties")
    }
    for (project in sdkProjects) {
        into(project) {
            from("gradlew", "gradlew.bat")
            from("gradle/wrapper") {
                include("gradle-wrapper.properties", "bootstrap.ps1")
                into("gradle/wrapper")
            }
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
    from("LICENSE", "THIRD_PARTY_NOTICES.md", "CHANGELOG.md", "sdk/README.md", "sdk/version.txt")
    from("epub-engine/src/commonMain/resources/hyphenation/LICENSE.txt") {
        into("licenses")
        rename { "hyph_en_US.txt" }
    }
    includeSdkGuides()
    includeSdkProjects()
    val checksum = destinationDirectory.file(archiveFileName.map { "$it.sha256" })
    outputs.file(checksum)
    // 同名重打失败时，不能让新 ZIP 旁边仍留有上一次的摘要。
    doFirst { Files.deleteIfExists(checksum.get().asFile.toPath()) }
    doLast {
        val zip = archiveFile.get().asFile
        ZipFile(zip).use { it.verifySdk(sdkVersion) }
        val hash = MessageDigest.getInstance("SHA-256").digest(zip.readBytes())
        checksum.get().asFile.writeText(hash.joinToString("") { "%02x".format(it) } + "  ${zip.name}\n")
    }
}

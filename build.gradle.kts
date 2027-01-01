import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.gradle.api.publish.maven.tasks.PublishToMavenLocal
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository

plugins {
    kotlin("multiplatform") version "2.2.21" apply false
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.compose") version "1.9.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}

description = "跨平台 EPUB 排版与渲染引擎"

val sdkVersion = file("sdk/version.txt").readText().trim()
// 版本号也是清理临时仓库时的目录名。
require(sdkVersion.matches(Regex("""[0-9][A-Za-z0-9.-]*"""))) { "无效的 SDK 版本号：$sdkVersion" }
val sdkBuild = gradle.startParameter.taskNames.any { it.removePrefix(":") in setOf("stageEpubSdk", "packageEpubSdk") }
val sdkStage = layout.buildDirectory.dir("sdk/$sdkVersion")
val sdkRepository = sdkStage.map { it.dir("repository") }
val libraries = listOf(project(":epubflux-engine"), project(":epub-compose"))

subprojects {
    group = "dev.composeepub"
    version = if (sdkBuild) sdkVersion else "$sdkVersion-SNAPSHOT"
}

tasks.register("checkPublicApi") {
    group = "verification"
    description = "对照已审核的桌面、Android 和 iOS 签名检查两个 EPUB 库"
    dependsOn(":epubflux-engine:checkLegacyAbi", ":epub-compose:checkLegacyAbi")
}

// 只在打包时注册文件仓库，日常 publishToMavenLocal 继续发布快照。
if (sdkBuild) {
    gradle.taskGraph.whenReady {
        check(allTasks.none { it is PublishToMavenLocal }) { "请分开执行接入包打包与本地快照发布" }
    }
    val resetRepository = tasks.register<Delete>("resetSdkRepository") { delete(sdkRepository) }
    configure(libraries) {
        // 快照与候选版交替构建会重新生成 iOS 元数据，不能把生成时间写进归档。
        tasks.withType<AbstractArchiveTask>().configureEach {
            isPreserveFileTimestamps = false
            isReproducibleFileOrder = true
        }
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
            for (module in listOf("epubflux-engine", "epub-compose")) {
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

fun ByteArray.sha256() = MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

val unicodeLicense = "licenses/Unicode-3.0.txt"
// https://www.unicode.org/license.txt 的 Unicode License v3 原文。
val unicodeLicenseSha256 = "e7a93b009565cfce55919a381437ac4db883e9da2126fa28b91d12732bc53d96"

fun ZipFile.verifyEngineSources(path: String) {
    ZipInputStream(getInputStream(getEntry(path))).use { jar ->
        check(generateSequence { jar.nextEntry }.any { it.name == unicodeLicense }) {
            "$path 缺少 $unicodeLicense"
        }
        check(jar.readBytes().sha256() == unicodeLicenseSha256) { "$path 中的 Unicode 许可原文不完整" }
    }
}

fun ZipFile.verifySdkArtifacts(version: String) {
    val targets = mapOf("" to "jar", "-android" to "aar", "-desktop" to "jar",
        "-iosarm64" to "klib", "-iossimulatorarm64" to "klib")
    for (library in listOf("epubflux-engine", "epub-compose")) {
        for ((suffix, type) in targets) {
            val module = library + suffix
            val prefix = "repository/dev/composeepub/$module/$version/$module-$version"
            for (path in listOf(".$type", ".module", ".pom", "-sources.jar").map { prefix + it }) {
                val artifact = getEntry(path)
                val digest = getEntry("$path.sha256")
                check(artifact != null && artifact.size > 0 && digest != null) { "接入包缺少 $path 或其摘要" }
                val expected = getInputStream(digest).bufferedReader().use { it.readText().trim() }
                check(getInputStream(artifact).use { it.readBytes().sha256() } == expected) { "$path 摘要不匹配" }
            }
            if (library == "epubflux-engine") verifyEngineSources("$prefix-sources.jar")
        }
    }
}

fun ZipFile.verifySdk(version: String) {
    fun requireFile(path: String) {
        check((getEntry(path)?.size ?: 0) > 0) { "接入包缺少 $path" }
    }
    for (path in listOf("version.txt", "LICENSE", "THIRD_PARTY_NOTICES.md", "licenses/hyph_en_US.txt",
        "README.md", "CHANGELOG.md", "docs/快速接入.md", "docs/API使用指南.md", "docs/多看扩展兼容性.md")) {
        requireFile(path)
    }
    requireFile(unicodeLicense)
    check(getInputStream(getEntry(unicodeLicense)).use { it.readBytes().sha256() } == unicodeLicenseSha256) {
        "接入包 $unicodeLicense 与 Unicode 许可原文不一致"
    }
    check(getInputStream(getEntry("version.txt")).bufferedReader().use { it.readText().trim() } == version) {
        "接入包 version.txt 与发布版本 $version 不一致"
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
    requireFile("integration/consumer/src/desktopTest/kotlin/ReadingApiTest.kt")
    requireFile("integration/consumer/src/desktopTest/kotlin/PageDataTest.kt")
    requireFile("integration/consumer/src/readerTest/kotlin/ReaderTest.kt")
    verifySdkGuides(version)
    verifySdkArtifacts(version)
}

fun Zip.includeSdkGuides() {
    from("docs") {
        include("快速接入.md", "API使用指南.md", "多看扩展兼容性.md")
        // 书籍兼容说明中的内部测试仅随源码提供。保留定位信息，宿主用例仍可在解压包内打开。
        filesMatching("多看扩展兼容性.md") {
            val source = Regex("""\[([^\]]+)\]\(\.\./(?:composeApp|epubflux-engine)/src/[^)]+/([^/)]+\.kt)(?:#L(\d+))?\)""")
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

val stageSdk = tasks.register<Zip>("stageEpubSdk") {
    dependsOn("checkPublicApi")
    dependsOn(libraries.map { "${it.path}:publishAllPublicationsToSdkRepository" })
    archiveFileName.set("compose-epub-$sdkVersion.zip")
    destinationDirectory.set(sdkStage)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(sdkRepository) {
        include("dev/composeepub/*/$sdkVersion/**")
        into("repository")
    }
    from("LICENSE", "THIRD_PARTY_NOTICES.md", "CHANGELOG.md", "sdk/version.txt")
    from("sdk/README.md") {
        // SDK 首页从 sdk/ 移到归档根目录后，访问文档和宿主工程无需再返回上一级。
        filteringCharset = "UTF-8"
        filter { line: String -> line.replace("](../", "](") }
    }
    from("epubflux-engine/src/commonMain/resources") { include(unicodeLicense) }
    from("epubflux-engine/src/commonMain/resources/hyphenation/LICENSE.txt") {
        into("licenses")
        rename { "hyph_en_US.txt" }
    }
    includeSdkGuides()
    includeSdkProjects()
}

fun verifySdkHost(root: File, withReader: Boolean, offline: Boolean) {
    val host = root.resolve("integration/consumer")
    val mode = if (withReader) "含阅读组件" else "纯引擎"
    val command = mutableListOf("sh", "gradlew", "-PepubSdk=${root.absolutePath}")
    if (offline) command += "--offline"
    if (withReader) command += "-PwithReader"
    command += listOf("desktopTest", "--rerun")
    logger.lifecycle("验收解压包：$mode")
    val process = ProcessBuilder(command).directory(host).redirectErrorStream(true).start()
    process.inputStream.bufferedReader().forEachLine { logger.lifecycle(it) }
    check(process.waitFor() == 0) { "$mode 宿主验收失败" }
    val reports = host.resolve("build/test-results/desktopTest")
    for (suite in listOf("ReadingApiTest", "PageDataTest")) {
        check(reports.resolve("TEST-$suite.xml").isFile) { "$mode 缺少 $suite 验收结果" }
    }
    check(reports.resolve("TEST-ReaderTest.xml").isFile == withReader) { "$mode 的组件测试配置不符" }
    Files.move(reports.toPath(), reports.resolveSibling(if (withReader) "reader" else "engine").toPath())
}

fun deliverSdk(zip: File, directory: File) {
    val digest = "${zip.readBytes().sha256()}  ${zip.name}\n"
    val target = directory.resolve(zip.name)
    val checksum = directory.resolve("${zip.name}.sha256")
    if (target.exists() || checksum.exists()) {
        check(target.isFile && checksum.isFile && checksum.readText() == digest &&
            Files.mismatch(zip.toPath(), target.toPath()) == -1L) {
            "同名交付物已存在且不匹配，请使用新的 SDK 版本号：$target"
        }
        return
    }
    val pending = zip.resolveSibling(checksum.name)
    pending.writeText(digest)
    directory.mkdirs()
    val ready = zip.resolveSibling("${zip.name}.ready")
    zip.copyTo(ready, overwrite = true)
    Files.move(ready.toPath(), target.toPath())
    try {
        Files.move(pending.toPath(), checksum.toPath())
    } catch (failure: IOException) {
        Files.delete(target.toPath())
        throw failure
    }
}

// 每次都从实际 ZIP 重新解压，防止上一次验收的仓库、测试类或报告掩盖缺失内容。
tasks.register("packageEpubSdk") {
    group = "distribution"
    description = "验证接入包的两种独立宿主配置，通过后交付 ZIP 和 SHA-256"
    dependsOn(stageSdk)
    val offline = gradle.startParameter.isOffline
    val distribution = layout.buildDirectory.dir("distributions")
    doLast {
        val zip = stageSdk.get().archiveFile.get().asFile
        ZipFile(zip).use { it.verifySdk(sdkVersion) }
        val root = zip.resolveSibling("unpacked")
        delete(root)
        copy {
            from(zipTree(zip))
            into(root)
        }
        verifySdkHost(root, withReader = false, offline)
        verifySdkHost(root, withReader = true, offline)
        deliverSdk(zip, distribution.get().asFile)
    }
}

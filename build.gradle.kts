plugins {
    kotlin("multiplatform") version "2.2.21" apply false
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.compose") version "1.9.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}

subprojects {
    group = "dev.composeepub"
    version = "0.1.0-SNAPSHOT"
}

tasks.register("checkPublicApi") {
    group = "verification"
    description = "对照已审核的桌面、Android 和 iOS 签名检查两个 EPUB 库"
    dependsOn(":epub-engine:checkLegacyAbi", ":epub-compose:checkLegacyAbi")
}

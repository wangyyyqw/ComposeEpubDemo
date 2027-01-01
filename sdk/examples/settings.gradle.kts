pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// 源码目录共用两个示例，解压包中的独立工程只解析随包仓库。
val fromSource = providers.gradleProperty("epubFromSource").orNull.toBoolean()
if (fromSource) includeBuild("../..")

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (!fromSource) exclusiveContent {
            forRepository { maven { url = uri("../../repository") } }
            filter { includeGroup("dev.composeepub") }
        }
        google()
        mavenCentral()
    }
}

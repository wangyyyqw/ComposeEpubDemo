pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroup("dev.composeepub") } }
        google()
        mavenCentral()
    }
}

rootProject.name = "epub-consumer"

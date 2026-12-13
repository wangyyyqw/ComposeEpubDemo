pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        val sdk = providers.gradleProperty("epubSdk").orNull
        exclusiveContent {
            forRepository {
                if (sdk == null) mavenLocal()
                else maven { url = uri(file(sdk).resolve("repository")) }
            }
            filter { includeGroup("dev.composeepub") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "epub-consumer"

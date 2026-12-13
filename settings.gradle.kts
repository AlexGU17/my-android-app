pluginManagement {
    repositories {
        // Plugin Portal first: plugin marker artifacts are commonly served here.
        gradlePluginPortal()
        google()
        // Google-hosted mirror of Maven Central reduces dependence on a single endpoint.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Use the Google-hosted Maven Central mirror before the canonical endpoint.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "H-Orchestra"
include(":app")

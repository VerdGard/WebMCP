pluginManagement {
    // No repository content filtering here: the Kotlin plugin lives on Maven
    // Central while AGP lives on Google's repo, and a group filter silently hides
    // one of them (Gradle reports "plugin not found", not "filtered out").
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "WebMCP"
include(":app")

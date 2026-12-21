pluginManagement {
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
rootProject.name = "AetherTV"
include(
    ":core:model",
    ":core:prefs",
    ":core:tvinput",
    ":core:apps",
    ":core:remote",
    ":core:weather",
    ":core:perf",
    ":app"
)

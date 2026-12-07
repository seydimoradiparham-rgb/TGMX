pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "TGMX-Android"
include(":app", ":telegram-android-adapter")
project(":telegram-android-adapter").projectDir = file("../telegram-android-adapter")

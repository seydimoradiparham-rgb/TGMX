pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "TGMX-Android"
include(":app", ":telegram-android-adapter", ":TMessagesProj")
project(":TMessagesProj").projectDir = file("../../vendor/telegram-android/TMessagesProj")
project(":telegram-android-adapter").projectDir = file("../telegram-android-adapter")

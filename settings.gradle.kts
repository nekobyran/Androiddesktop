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
        maven(url = "https://jitpack.io")
    }
}

rootProject.name = "Androiddesktop"
include(":app", ":stage", ":hidden-api-stubs", ":wireless-adb")
project(":stage").projectDir = file("project/stage")
project(":hidden-api-stubs").projectDir = file("project/stage/hidden-api-stubs")
project(":wireless-adb").projectDir = file("project/stage/wireless-adb")

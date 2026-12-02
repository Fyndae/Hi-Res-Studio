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
        // Legacy Xposed API (compileOnly) – provided at runtime by LSPosed.
        maven("https://api.xposed.info/")
    }
}

rootProject.name = "HiResMic"
include(":core", ":xposed", ":app")

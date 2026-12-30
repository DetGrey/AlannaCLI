pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
        google()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "alanna"

include(":core-ir")
include(":design-common")
include(":compose")
include(":figma")
include(":penpot")
include(":diff")
include(":cli")

pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "slt-audio-hub"

include(":app")
include(":core:model")
include(":core:database")
include(":core:platform")
include(":audio:engine")
include(":audio:backend-native")
include(":audio:backend-fanout")
include(":audio:backend-le")
include(":audio:lan-core")
include(":audio:backend-network")
include(":feature:diagnostics")
include(":feature:groups")
include(":feature:player")
include(":feature:calibration")
include(":feature:channels")
include(":feature:motion")
include(":feature:soundcheck")
include(":receiver")
include(":lab:shizuku")

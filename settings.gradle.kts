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

rootProject.name = "PrivateSmsApp"

include(":app")
include(":core:model")
include(":core:security")
include(":core:database")
include(":core:telephony")
include(":core:notifications")
include(":core:designsystem")
include(":feature:backup")
include(":feature:inbox")
include(":feature:search")
include(":feature:settings")

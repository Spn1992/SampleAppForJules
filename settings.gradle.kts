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

rootProject.name = "MySMSApp"

include(":app")
include(":core:model")
include(":core:logging")
include(":core:telephony")
include(":core:database")
include(":core:designsystem")
include(":intelligence:rules")
include(":intelligence:extractors")
include(":feature:inbox")
include(":feature:backup")

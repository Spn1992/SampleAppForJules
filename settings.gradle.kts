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
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
    }
}

rootProject.name = "MySMSApp"

include(":app")
include(":lint-checks")
include(":core:model")
include(":core:common")
include(":core:logging")
include(":core:designsystem")
include(":core:security")
include(":core:database")
include(":core:telephony")
include(":feature:onboarding")
include(":feature:settings")
include(":feature:backup")

pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        mavenCentral()
    }
}

rootProject.name = "MySMSApp"

// Custom Android Lint check module + 27 planned modules from SPEC.md Section 3
include(":lint-checks")
include(":app")

include(
    ":core:model",
    ":core:common",
    ":core:database",
    ":core:telephony",
    ":core:security",
    ":core:notifications",
    ":core:designsystem",
    ":core:logging",
)

include(":domain")

include(
    ":intelligence:rules",
    ":intelligence:classifier",
    ":intelligence:extractors",
    ":intelligence:scam",
)

include(
    ":feature:onboarding",
    ":feature:inbox",
    ":feature:conversation",
    ":feature:compose",
    ":feature:reminders",
    ":feature:finance",
    ":feature:offers",
    ":feature:search",
    ":feature:scheduler",
    ":feature:blocking",
    ":feature:backup",
    ":feature:settings",
    ":feature:applock",
)

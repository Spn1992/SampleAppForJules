pluginManagement {
    repositories {
        google()
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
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

rootProject.name = "RupeeVaultSms"

include(":app")
include(":core:model")
include(":core:common")
include(":core:database")
include(":core:designsystem")
include(":core:telephony")
include(":core:security")
include(":intelligence:extractors")
include(":feature:reminders")
include(":feature:inbox")
include(":feature:finance")
include(":feature:backup")

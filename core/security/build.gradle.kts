import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

val appPackageId = providers.gradleProperty("app.packageId").get()
val appCompileSdk = providers.gradleProperty("app.compileSdk").get().toInt()
val appMinSdk = providers.gradleProperty("app.minSdk").get().toInt()

android {
    namespace = "$appPackageId.core.security"
    compileSdk = appCompileSdk

    defaultConfig {
        minSdk = appMinSdk
        consumerProguardFiles("consumer-rules.pro")
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("standard") {
            dimension = "distribution"
        }
        create("offline") {
            dimension = "distribution"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { test ->
            test.useJUnitPlatform()
            test.maxHeapSize = "256m"
        }
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(libs.tink.android)
    implementation(libs.argon2kt)
    implementation(libs.bouncycastle.bcprov)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

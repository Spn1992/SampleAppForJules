plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "${property("app.packageId")}.feature.backup"
    compileSdk = property("app.compileSdk").toString().toInt()

    defaultConfig {
        minSdk = property("app.minSdk").toString().toInt()
    }

    flavorDimensions += "connectivity"
    productFlavors {
        create("standard") {
            dimension = "connectivity"
        }
        create("offline") {
            dimension = "connectivity"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = true
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:common"))
    implementation(project(":core:logging"))
    implementation(project(":core:security"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit4)
}

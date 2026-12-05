plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    compileOnly(libs.android.lint.api)
    compileOnly(libs.android.lint.checks)

    testImplementation(libs.junit4)
    testImplementation(libs.android.lint.cli)
    testImplementation(libs.android.lint.tests)
}

tasks.jar {
    manifest {
        attributes("Lint-Registry-v2" to "com.mysmsapp.lint.MySmsAppIssueRegistry")
    }
}

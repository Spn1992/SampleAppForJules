import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.time.Duration

plugins {
    `kotlin-dsl`
}

group = "com.mysmsapp.privatesms.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
    compileOnly(libs.compose.gradlePlugin)
    compileOnly(libs.ksp.gradlePlugin)
    compileOnly(libs.room.gradlePlugin)
    implementation(libs.test.retry.gradlePlugin)
    implementation(project(":test-watchdog"))

    testImplementation(libs.junit4)
    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.junit.platform.launcher)
    testImplementation("org.ow2.asm:asm:9.11.1")
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.vintage.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
    testRuntimeOnly(project(":test-watchdog"))
}

val conventionTaskTimeoutMinutes =
    providers
        .gradleProperty("privatesms.unitTest.taskTimeoutMinutes")
        .orNull
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: 20L

val conventionPerTestTimeoutSeconds =
    providers
        .gradleProperty("privatesms.unitTest.perTestTimeoutSeconds")
        .orNull
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
        ?: 120L

class ConventionWatchdogReportDirArgumentProvider(
    @get:Internal
    val reportDir: Provider<Directory>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-Dprivatesms.unitTest.watchdogReportDir=${reportDir.get().asFile.absolutePath}")
}

val conventionBuildDirectory = layout.buildDirectory

tasks.withType<Test>().configureEach {
    val reportDir = conventionBuildDirectory.dir("test-results/$name")
    useJUnitPlatform()
    timeout.set(Duration.ofMinutes(conventionTaskTimeoutMinutes))
    systemProperty("junit.jupiter.execution.timeout.default", "${conventionPerTestTimeoutSeconds}s")
    systemProperty("privatesms.unitTest.perTestTimeoutSeconds", conventionPerTestTimeoutSeconds.toString())
    jvmArgumentProviders.add(ConventionWatchdogReportDirArgumentProvider(reportDir))
}

abstract class ResolveVerificationDependenciesTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val resolvedArtifacts: ConfigurableFileCollection

    @get:Input
    abstract val resolvedConfigurationNames: ListProperty<String>

    @TaskAction
    fun resolve() {
        val artifactCount = resolvedArtifacts.files.size
        val configCount = resolvedConfigurationNames.get().size
        logger.lifecycle(
            "Resolved $artifactCount external dependency artifact file(s) across $configCount configuration(s) in :build-logic:convention.",
        )
    }
}

tasks.register<ResolveVerificationDependenciesTask>("resolveVerificationDependencies") {
    group = "verification"
    description =
        "Resolves all resolvable external dependency configurations in build-logic:convention for dependency verification metadata capture."

    val resolvableConfigs =
        configurations
            .filter { it.isCanBeResolved }
            .sortedBy { it.name }

    resolvedConfigurationNames.set(resolvableConfigs.map { it.name })
    resolvableConfigs.forEach { cfg ->
        resolvedArtifacts.from(
            cfg.incoming
                .artifactView {
                    componentFilter { it is ModuleComponentIdentifier }
                }.files,
        )
    }
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "privatesms.android.application"
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "privatesms.android.library"
            implementationClass = "AndroidLibraryConventionPlugin"
        }
        register("androidCompose") {
            id = "privatesms.android.compose"
            implementationClass = "AndroidComposeConventionPlugin"
        }
        register("androidHilt") {
            id = "privatesms.android.hilt"
            implementationClass = "AndroidHiltConventionPlugin"
        }
        register("androidRoom") {
            id = "privatesms.android.room"
            implementationClass = "AndroidRoomConventionPlugin"
        }
        register("androidFeature") {
            id = "privatesms.android.feature"
            implementationClass = "AndroidFeatureConventionPlugin"
        }
        register("jvmLibrary") {
            id = "privatesms.jvm.library"
            implementationClass = "JvmLibraryConventionPlugin"
        }
        register("isolationVerification") {
            id = "privatesms.isolation.verification"
            implementationClass = "IsolationVerificationConventionPlugin"
        }
        register("verificationDependencies") {
            id = "privatesms.verification.dependencies"
            implementationClass = "VerificationDependenciesConventionPlugin"
        }
    }
}

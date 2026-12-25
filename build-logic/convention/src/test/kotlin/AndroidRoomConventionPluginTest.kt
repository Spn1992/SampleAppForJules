import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AndroidRoomConventionPluginTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `AndroidRoomConventionPlugin applies androidx room plugin and configures RoomExtension schema directory`() {
        val pluginSource =
            File(repoRoot, "build-logic/convention/src/main/kotlin/AndroidRoomConventionPlugin.kt").readText()

        assertTrue(
            pluginSource.contains("apply(\"androidx.room\")"),
            "AndroidRoomConventionPlugin must apply the official androidx.room Gradle plugin",
        )
        assertTrue(
            pluginSource.contains("apply(\"com.google.devtools.ksp\")"),
            "AndroidRoomConventionPlugin must apply KSP for Room annotation processing",
        )
        assertTrue(
            pluginSource.contains("extensions.configure<RoomExtension>"),
            "AndroidRoomConventionPlugin must configure RoomExtension",
        )
        assertTrue(
            pluginSource.contains("schemaDirectory(\"\$projectDir/schemas\")"),
            "AndroidRoomConventionPlugin must configure RoomExtension schemaDirectory to schemas",
        )
        assertFalse(
            pluginSource.contains("RoomSchemaArgProvider"),
            "AndroidRoomConventionPlugin must not retain manual RoomSchemaArgProvider",
        )
        assertFalse(
            pluginSource.contains("room.schemaLocation"),
            "AndroidRoomConventionPlugin must not manually wire room.schemaLocation KSP argument",
        )
    }

    @Test
    fun `AndroidRoomConventionPlugin omits obsolete KSP args and empty KTX redirects while keeping Room dependencies`() {
        val pluginSource =
            File(repoRoot, "build-logic/convention/src/main/kotlin/AndroidRoomConventionPlugin.kt").readText()

        assertTrue(
            pluginSource.contains("libs.findLibrary(\"androidx-room-runtime\")"),
            "AndroidRoomConventionPlugin must keep androidx-room-runtime dependency",
        )
        assertTrue(
            pluginSource.contains("libs.findLibrary(\"androidx-sqlite\")"),
            "AndroidRoomConventionPlugin must use base androidx-sqlite dependency",
        )
        assertTrue(
            pluginSource.contains("libs.findLibrary(\"sqlcipher-android\")"),
            "AndroidRoomConventionPlugin must keep sqlcipher-android dependency",
        )
        assertTrue(
            pluginSource.contains("libs.findLibrary(\"androidx-room-compiler\")"),
            "AndroidRoomConventionPlugin must keep androidx-room-compiler KSP dependency",
        )
        assertTrue(
            pluginSource.contains("libs.findLibrary(\"androidx-room-testing\")"),
            "AndroidRoomConventionPlugin must keep androidx-room-testing dependency",
        )
        assertFalse(
            pluginSource.contains("room.incremental"),
            "AndroidRoomConventionPlugin must omit KAPT-only room.incremental KSP argument",
        )
        assertFalse(
            pluginSource.contains("room.generateKotlin"),
            "AndroidRoomConventionPlugin must omit redundant room.generateKotlin KSP argument",
        )
        assertFalse(
            pluginSource.contains("androidx-room-ktx"),
            "AndroidRoomConventionPlugin must omit empty androidx-room-ktx compatibility artifact",
        )
        assertFalse(
            pluginSource.contains("androidx-sqlite-ktx"),
            "AndroidRoomConventionPlugin must omit empty androidx-sqlite-ktx redirect artifact",
        )
    }
}

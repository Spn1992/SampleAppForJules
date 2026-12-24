import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AndroidRoomConventionPluginTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `RoomSchemaArgProvider emits room schemaLocation argument and is not an inner class`(
        @TempDir tempDir: File,
    ) {
        val schemasDir = File(tempDir, "schemas").apply { mkdirs() }
        val provider = AndroidRoomConventionPlugin.RoomSchemaArgProvider(schemasDir)

        assertEquals(listOf("room.schemaLocation=${schemasDir.path}"), provider.asArguments().toList())
        assertFalse(AndroidRoomConventionPlugin.RoomSchemaArgProvider::class.isInner)
    }

    @Test
    fun `AndroidRoomConventionPlugin omits obsolete KSP args and empty KTX redirects while keeping schema provider`() {
        val pluginSource =
            File(repoRoot, "build-logic/convention/src/main/kotlin/AndroidRoomConventionPlugin.kt").readText()

        assertTrue(
            pluginSource.contains("arg(RoomSchemaArgProvider(schemasDir))"),
            "AndroidRoomConventionPlugin must keep RoomSchemaArgProvider configured in KspExtension",
        )
        assertTrue(
            pluginSource.contains("libs.findLibrary(\"androidx-room-runtime\")"),
            "AndroidRoomConventionPlugin must keep androidx-room-runtime dependency",
        )
        assertTrue(
            pluginSource.contains("libs.findLibrary(\"androidx-sqlite\")"),
            "AndroidRoomConventionPlugin must use base androidx-sqlite dependency",
        )
        assertTrue(
            pluginSource.contains("libs.findLibrary(\"androidx-room-compiler\")"),
            "AndroidRoomConventionPlugin must keep androidx-room-compiler KSP dependency",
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

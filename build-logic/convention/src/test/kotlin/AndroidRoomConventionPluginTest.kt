import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class AndroidRoomConventionPluginTest {
    @Test
    fun `RoomSchemaArgProvider emits room schemaLocation argument and is not an inner class`(
        @TempDir tempDir: File,
    ) {
        val schemasDir = File(tempDir, "schemas").apply { mkdirs() }
        val provider = AndroidRoomConventionPlugin.RoomSchemaArgProvider(schemasDir)

        assertEquals(listOf("room.schemaLocation=${schemasDir.path}"), provider.asArguments().toList())
        assertFalse(AndroidRoomConventionPlugin.RoomSchemaArgProvider::class.isInner)
    }
}

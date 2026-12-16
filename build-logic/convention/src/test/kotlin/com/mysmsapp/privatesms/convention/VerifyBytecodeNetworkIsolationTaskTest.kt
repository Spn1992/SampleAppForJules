package com.mysmsapp.privatesms.convention

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.io.File

class VerifyBytecodeNetworkIsolationTaskTest {
    @Test
    fun `isBannedInternalName distinguishes banned network APIs from safe java-net helpers`() {
        assertTrue(BannedBytecodeApis.isBannedInternalName("okhttp3/OkHttpClient"))
        assertTrue(BannedBytecodeApis.isBannedInternalName("retrofit2/Retrofit"))
        assertTrue(BannedBytecodeApis.isBannedInternalName("java/net/URL"))
        assertTrue(BannedBytecodeApis.isBannedInternalName("java/net/HttpURLConnection"))
        assertTrue(BannedBytecodeApis.isBannedInternalName("android/app/DownloadManager\$Request"))

        assertFalse(BannedBytecodeApis.isBannedInternalName("java/net/URI"))
        assertFalse(BannedBytecodeApis.isBannedInternalName("java/net/URLEncoder"))
        assertFalse(BannedBytecodeApis.isBannedInternalName("java/net/URLDecoder"))
        assertFalse(BannedBytecodeApis.isBannedInternalName("java/lang/String"))
    }

    @Test
    fun `scanClassBytes accepts clean bytecode and catches network fields, calls, and reflection strings`() {
        val cleanHits = BannedBytecodeApis.scanClassBytes(generateCleanClassBytes("com/example/CleanClass"))
        assertTrue(cleanHits.isEmpty())

        val fieldHits =
            BannedBytecodeApis.scanClassBytes(
                generateClassWithField(
                    className = "com/example/OkHttpHolder",
                    fieldDescriptor = "Lokhttp3/OkHttpClient;",
                ),
            )
        assertEquals(setOf("okhttp3/OkHttpClient"), fieldHits)

        val callHits =
            BannedBytecodeApis.scanClassBytes(
                generateClassCallingMethod(
                    className = "com/example/UrlOpener",
                    targetOwner = "java/net/URL",
                    targetMethod = "openConnection",
                    targetDesc = "()Ljava/net/URLConnection;",
                ),
            )
        assertTrue("java/net/URL" in callHits)
        assertTrue("java/net/URLConnection" in callHits)

        val reflectionHits =
            BannedBytecodeApis.scanClassBytes(
                generateClassWithStringConstant(
                    className = "com/example/ReflectiveSocket",
                    literal = "java.net.Socket",
                ),
            )
        assertEquals(setOf("java/net/Socket"), reflectionHits)
    }

    @Test
    fun `task action passes for clean bytecode and commented-out wildcard imports`(
        @TempDir tempDir: File,
    ) {
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val sourcesDir = File(tempDir, "src/main/kotlin").apply { mkdirs() }
        val report = File(tempDir, "reports/bytecode-pass.txt")

        File(classesDir, "CleanClass.class").writeBytes(generateCleanClassBytes("com/example/CleanClass"))
        File(sourcesDir, "Clean.kt").writeText(
            """
            package com.example

            // import java.net.*
            /* import okhttp3.* */
            import java.net.URI

            class Clean(val uri: URI)
            """.trimIndent(),
        )

        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        val task =
            project.tasks
                .register("verifyBytecodePass", VerifyBytecodeNetworkIsolationTask::class.java) {
                    modulePath.set(":feature:inbox")
                    variantName.set("debug")
                    classDirectories.from(classesDir)
                    sourceDirectories.from(sourcesDir)
                    reportFile.set(report)
                }.get()

        task.verify()

        assertTrue(report.isFile)
        val reportText = report.readText()
        assertTrue(reportText.contains("scannedClasses=1"))
        assertTrue(reportText.contains("scannedSources=1"))
        assertTrue(reportText.contains("violations=0"))
    }

    @Test
    fun `task action fails and writes report when bytecode references banned network API`(
        @TempDir tempDir: File,
    ) {
        val classesDir = File(tempDir, "classes").apply { mkdirs() }
        val report = File(tempDir, "reports/bytecode-fail.txt")

        File(classesDir, "LeakyClient.class").writeBytes(
            generateClassWithField(
                className = "com/example/LeakyClient",
                fieldDescriptor = "Lokhttp3/OkHttpClient;",
            ),
        )

        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        val task =
            project.tasks
                .register("verifyBytecodeFail", VerifyBytecodeNetworkIsolationTask::class.java) {
                    modulePath.set(":feature:finance")
                    variantName.set("release")
                    classDirectories.from(classesDir)
                    reportFile.set(report)
                }.get()

        val error = assertThrows(GradleException::class.java) { task.verify() }

        assertTrue(error.message.orEmpty().contains("okhttp3/OkHttpClient"))
        assertTrue(report.isFile)
        assertTrue(report.readText().contains("violations=1"))
    }

    @Test
    fun `task action fails when source declares banned wildcard network import`(
        @TempDir tempDir: File,
    ) {
        val sourcesDir = File(tempDir, "src/main/kotlin").apply { mkdirs() }
        val report = File(tempDir, "reports/wildcard-fail.txt")

        File(sourcesDir, "Wildcard.kt").writeText(
            """
            package com.example

            import java.net.*

            class Wildcard
            """.trimIndent(),
        )

        val project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        val task =
            project.tasks
                .register("verifyWildcardFail", VerifyBytecodeNetworkIsolationTask::class.java) {
                    modulePath.set(":core:telephony")
                    variantName.set("debug")
                    sourceDirectories.from(sourcesDir)
                    reportFile.set(report)
                }.get()

        val error = assertThrows(GradleException::class.java) { task.verify() }

        assertTrue(error.message.orEmpty().contains("import java.net.*"))
        assertTrue(report.isFile)
        assertTrue(report.readText().contains("violations=1"))
    }

    private fun generateCleanClassBytes(className: String): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PRIVATE, "uri", "Ljava/net/URI;", null, null)?.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun generateClassWithField(
        className: String,
        fieldDescriptor: String,
    ): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null)
        writer.visitField(Opcodes.ACC_PRIVATE, "client", fieldDescriptor, null, null)?.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun generateClassCallingMethod(
        className: String,
        targetOwner: String,
        targetMethod: String,
        targetDesc: String,
    ): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null)
        val mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "fetch", "(L$targetOwner;)V", null, null)
        mv.visitCode()
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, targetOwner, targetMethod, targetDesc, false)
        mv.visitInsn(Opcodes.POP)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(1, 2)
        mv.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }

    private fun generateClassWithStringConstant(
        className: String,
        literal: String,
    ): ByteArray {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null)
        val mv = writer.visitMethod(Opcodes.ACC_PUBLIC, "className", "()Ljava/lang/String;", null, null)
        mv.visitCode()
        mv.visitLdcInsn(literal)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(1, 1)
        mv.visitEnd()
        writer.visitEnd()
        return writer.toByteArray()
    }
}

package com.mysmsapp.privatesms.convention

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.FieldVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.Label
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.TypePath

@CacheableTask
abstract class VerifyBytecodeNetworkIsolationTask : DefaultTask() {
    @get:Input
    abstract val modulePath: Property<String>

    @get:Input
    abstract val variantName: Property<String>

    @get:InputFiles
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val classDirectories: ConfigurableFileCollection

    @get:InputFiles
    @get:Optional
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirectories: ConfigurableFileCollection

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val mod = modulePath.get()
        val variant = variantName.get()
        val violations = mutableListOf<String>()
        var scannedClasses = 0
        var scannedSources = 0

        // 1. Scan active source files for wildcard networking imports (e.g. `import java.net.*`)
        // that compilers erase when no symbol is referenced yet.
        for (srcDir in sourceDirectories.files.sortedBy { it.invariantSeparatorsPath }) {
            if (!srcDir.exists()) continue
            srcDir
                .walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .sortedBy { it.invariantSeparatorsPath }
                .forEach { srcFile ->
                    scannedSources++
                    val relPath = srcFile.relativeToOrSelf(srcDir).invariantSeparatorsPath
                    val codeOnly = stripComments(srcFile.readText())
                    for (wildcardImport in BannedBytecodeApis.BANNED_WILDCARD_IMPORTS) {
                        if (wildcardImport.regex.containsMatchIn(codeOnly)) {
                            violations +=
                                "Module $mod [variant=$variant] source=$relPath " +
                                "declares banned wildcard network import '${wildcardImport.label}'"
                        }
                    }
                }
        }

        // 2. Scan compiled .class files with ASM ClassReader (constant pool + visitor descriptors).
        for (rootDir in classDirectories.files.sortedBy { it.invariantSeparatorsPath }) {
            if (!rootDir.exists()) continue
            rootDir
                .walkTopDown()
                .filter { it.isFile && it.extension == "class" }
                .sortedBy { it.invariantSeparatorsPath }
                .forEach { classFile ->
                    scannedClasses++
                    val relClass = classFile.relativeToOrSelf(rootDir).invariantSeparatorsPath
                    val hits = BannedBytecodeApis.scanClassBytes(classFile.readBytes())
                    for (bannedDescriptor in hits) {
                        violations +=
                            "Module $mod [variant=$variant] class=$relClass " +
                            "references banned network API descriptor '$bannedDescriptor'"
                    }
                }
        }

        val outFile = reportFile.get().asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(
            buildString {
                appendLine("module=$mod")
                appendLine("variant=$variant")
                appendLine("scannedClasses=$scannedClasses")
                appendLine("scannedSources=$scannedSources")
                appendLine("violations=${violations.size}")
                violations.forEach { appendLine(it) }
            },
        )

        if (violations.isNotEmpty()) {
            throw GradleException(
                "Compiled bytecode network isolation check failed for $mod ($variant):\n" +
                    violations.joinToString(separator = "\n") { " - $it" },
            )
        }
    }

    private fun stripComments(content: String): String =
        content
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .lineSequence()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
}

object BannedBytecodeApis {
    data class WildcardImportRule(
        val label: String,
        val regex: Regex,
    )

    private fun wildcardRule(
        packageSegments: List<String>,
        regex: Regex,
    ): WildcardImportRule =
        WildcardImportRule(
            label = "import " + packageSegments.joinToString(".") + ".*",
            regex = regex,
        )

    val BANNED_WILDCARD_IMPORTS: List<WildcardImportRule> =
        listOf(
            wildcardRule(listOf("java", "net"), Regex("""^\s*import\s+java\.net\.\*""", RegexOption.MULTILINE)),
            wildcardRule(listOf("java", "net", "http"), Regex("""^\s*import\s+java\.net\.http\.\*""", RegexOption.MULTILINE)),
            wildcardRule(listOf("javax", "net"), Regex("""^\s*import\s+javax\.net\.(?:ssl\.)?\*""", RegexOption.MULTILINE)),
            wildcardRule(listOf("okhttp3"), Regex("""^\s*import\s+okhttp3\.(?:[A-Za-z0-9_.]+\.)?\*""", RegexOption.MULTILINE)),
            wildcardRule(listOf("retrofit2"), Regex("""^\s*import\s+retrofit2\.(?:[A-Za-z0-9_.]+\.)?\*""", RegexOption.MULTILINE)),
            wildcardRule(
                listOf("io", "ktor", "client"),
                Regex("""^\s*import\s+io\.ktor\.client\.(?:[A-Za-z0-9_.]+\.)?\*""", RegexOption.MULTILINE),
            ),
            wildcardRule(
                listOf("com", "android", "volley"),
                Regex("""^\s*import\s+com\.android\.volley\.(?:[A-Za-z0-9_.]+\.)?\*""", RegexOption.MULTILINE),
            ),
            wildcardRule(
                listOf("org", "chromium", "net"),
                Regex("""^\s*import\s+org\.chromium\.net\.(?:[A-Za-z0-9_.]+\.)?\*""", RegexOption.MULTILINE),
            ),
            wildcardRule(
                listOf("coil3", "network"),
                Regex("""^\s*import\s+coil3?\.network\.(?:[A-Za-z0-9_.]+\.)?\*""", RegexOption.MULTILINE),
            ),
            wildcardRule(
                listOf("org", "apache", "hc", "client5"),
                Regex("""^\s*import\s+org\.apache\.hc\.client5\.(?:[A-Za-z0-9_.]+\.)?\*""", RegexOption.MULTILINE),
            ),
        )

    private val BANNED_INTERNAL_PACKAGE_PREFIXES =
        listOf(
            "okhttp3/",
            "retrofit2/",
            "io/ktor/client/",
            "io/ktor/network/",
            "com/android/volley/",
            "org/chromium/net/",
            "coil3/network/",
            "coil/network/",
            "org/apache/hc/client5/",
            "org/apache/http/",
            "com/google/api/client/http/",
            "java/net/http/",
        )

    /**
     * Exact internal binary class names (also matching `$` inner classes such as
     * `android/app/DownloadManager$Request`).
     * Note: `java/net/URL` does NOT match `java/net/URLDecoder`, `java/net/URLEncoder`, or `java/net/URI`.
     */
    private val BANNED_EXACT_INTERNAL_CLASSES =
        setOf(
            // java.net.URL & URLConnection family
            "java/net/URL",
            "java/net/URLConnection",
            "java/net/HttpURLConnection",
            "java/net/JarURLConnection",
            "javax/net/ssl/HttpsURLConnection",
            // Raw TCP/UDP/SSL sockets
            "java/net/Socket",
            "java/net/ServerSocket",
            "java/net/DatagramSocket",
            "java/net/MulticastSocket",
            "java/net/Proxy",
            "javax/net/SocketFactory",
            "javax/net/ServerSocketFactory",
            "javax/net/ssl/SSLSocket",
            "javax/net/ssl/SSLSocketFactory",
            "javax/net/ssl/SSLServerSocket",
            "javax/net/ssl/SSLServerSocketFactory",
            "android/net/SSLCertificateSocketFactory",
            // Java NIO network channels
            "java/nio/channels/SocketChannel",
            "java/nio/channels/ServerSocketChannel",
            "java/nio/channels/DatagramChannel",
            "java/nio/channels/AsynchronousSocketChannel",
            "java/nio/channels/AsynchronousServerSocketChannel",
            // Android platform download / WebView / DNS / HTTP stack
            "android/app/DownloadManager",
            "android/webkit/WebView",
            "android/webkit/WebViewClient",
            "android/webkit/WebChromeClient",
            "android/webkit/ServiceWorkerController",
            "android/net/DnsResolver",
            "java/net/InetAddress",
            "java/net/Inet4Address",
            "java/net/Inet6Address",
            "java/net/InetSocketAddress",
            "android/net/http/HttpEngine",
            "android/net/http/HttpResponseCache",
        )

    private val OBJECT_DESCRIPTOR_REGEX = Regex("""L([A-Za-z0-9_/$]+?)[;<]""")

    // JVM Constant Pool tags (JVMS §4.4)
    private const val CONSTANT_CLASS_TAG = 7
    private const val CONSTANT_STRING_TAG = 8
    private const val CONSTANT_NAME_AND_TYPE_TAG = 12
    private const val CONSTANT_METHOD_TYPE_TAG = 16

    fun isBannedInternalName(rawInternalName: String): Boolean {
        val normalized = normalizeInternalName(rawInternalName) ?: return false
        if (BANNED_INTERNAL_PACKAGE_PREFIXES.any { normalized.startsWith(it) }) {
            return true
        }
        if (normalized in BANNED_EXACT_INTERNAL_CLASSES) {
            return true
        }
        val outerClass = normalized.substringBefore('$')
        return outerClass in BANNED_EXACT_INTERNAL_CLASSES
    }

    fun scanClassBytes(bytes: ByteArray): Set<String> {
        val reader = ClassReader(bytes)
        val found = sortedSetOf<String>()

        fun checkInternalName(candidate: String?) {
            if (candidate.isNullOrEmpty()) return
            val normalized = normalizeInternalName(candidate) ?: return
            if (isBannedInternalName(normalized)) {
                found += normalized
            }
        }

        fun checkDescriptorOrSignature(desc: String?) {
            if (desc.isNullOrEmpty()) return
            if (!desc.contains('L') && !desc.contains('/')) return
            for (match in OBJECT_DESCRIPTOR_REGEX.findAll(desc)) {
                checkInternalName(match.groupValues[1])
            }
        }

        fun checkType(type: Type?) {
            if (type == null) return
            when (type.sort) {
                Type.OBJECT -> checkInternalName(type.internalName)
                Type.ARRAY -> checkType(type.elementType)
                Type.METHOD -> {
                    checkType(type.returnType)
                    type.argumentTypes.forEach(::checkType)
                }
            }
        }

        // Pass 1: Direct JVM constant-pool scan via ClassReader
        val charBuffer = CharArray(reader.maxStringLength.coerceAtLeast(1024))
        for (cpIndex in 1 until reader.itemCount) {
            val offset = reader.getItem(cpIndex)
            if (offset <= 0) continue
            val tag = reader.readByte(offset - 1) and 0xFF
            when (tag) {
                CONSTANT_CLASS_TAG -> {
                    val classInfo = runCatching { reader.readUTF8(offset, charBuffer) }.getOrNull()
                    if (classInfo != null) {
                        if (classInfo.startsWith('[')) {
                            checkDescriptorOrSignature(classInfo)
                        } else {
                            checkInternalName(classInfo)
                        }
                    }
                }
                CONSTANT_NAME_AND_TYPE_TAG -> {
                    val descriptor = runCatching { reader.readUTF8(offset + 2, charBuffer) }.getOrNull()
                    checkDescriptorOrSignature(descriptor)
                }
                CONSTANT_METHOD_TYPE_TAG -> {
                    val descriptor = runCatching { reader.readUTF8(offset, charBuffer) }.getOrNull()
                    checkDescriptorOrSignature(descriptor)
                }
                CONSTANT_STRING_TAG -> {
                    val literal = runCatching { reader.readUTF8(offset, charBuffer) }.getOrNull()?.trim()
                    if (!literal.isNullOrEmpty() && ('.' in literal || '/' in literal) && ' ' !in literal) {
                        val candidate = literal.replace('.', '/')
                        if (isBannedInternalName(candidate)) {
                            found += candidate
                        }
                    }
                }
            }
        }

        // Pass 2: Full ASM ClassVisitor (instructions, fields, methods, signatures, annotations, locals)
        val annotationInspector =
            object : AnnotationVisitor(Opcodes.ASM9) {
                override fun visit(
                    name: String?,
                    value: Any?,
                ) {
                    if (value is Type) checkType(value)
                }

                override fun visitEnum(
                    name: String?,
                    descriptor: String?,
                    value: String?,
                ) {
                    checkDescriptorOrSignature(descriptor)
                }

                override fun visitAnnotation(
                    name: String?,
                    descriptor: String?,
                ): AnnotationVisitor {
                    checkDescriptorOrSignature(descriptor)
                    return this
                }

                override fun visitArray(name: String?): AnnotationVisitor = this
            }

        reader.accept(
            object : ClassVisitor(Opcodes.ASM9) {
                override fun visit(
                    version: Int,
                    access: Int,
                    name: String?,
                    signature: String?,
                    superName: String?,
                    interfaces: Array<out String>?,
                ) {
                    checkInternalName(superName)
                    checkDescriptorOrSignature(signature)
                    interfaces?.forEach(::checkInternalName)
                }

                override fun visitAnnotation(
                    descriptor: String?,
                    visible: Boolean,
                ): AnnotationVisitor {
                    checkDescriptorOrSignature(descriptor)
                    return annotationInspector
                }

                override fun visitTypeAnnotation(
                    typeRef: Int,
                    typePath: TypePath?,
                    descriptor: String?,
                    visible: Boolean,
                ): AnnotationVisitor {
                    checkDescriptorOrSignature(descriptor)
                    return annotationInspector
                }

                override fun visitField(
                    access: Int,
                    name: String?,
                    descriptor: String?,
                    signature: String?,
                    value: Any?,
                ): FieldVisitor {
                    checkDescriptorOrSignature(descriptor)
                    checkDescriptorOrSignature(signature)
                    if (value is Type) checkType(value)
                    return object : FieldVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(
                            descriptor: String?,
                            visible: Boolean,
                        ): AnnotationVisitor {
                            checkDescriptorOrSignature(descriptor)
                            return annotationInspector
                        }
                    }
                }

                override fun visitMethod(
                    access: Int,
                    name: String?,
                    descriptor: String?,
                    signature: String?,
                    exceptions: Array<out String>?,
                ): MethodVisitor {
                    checkDescriptorOrSignature(descriptor)
                    checkDescriptorOrSignature(signature)
                    exceptions?.forEach(::checkInternalName)
                    return object : MethodVisitor(Opcodes.ASM9) {
                        override fun visitAnnotation(
                            descriptor: String?,
                            visible: Boolean,
                        ): AnnotationVisitor {
                            checkDescriptorOrSignature(descriptor)
                            return annotationInspector
                        }

                        override fun visitParameterAnnotation(
                            parameter: Int,
                            descriptor: String?,
                            visible: Boolean,
                        ): AnnotationVisitor {
                            checkDescriptorOrSignature(descriptor)
                            return annotationInspector
                        }

                        override fun visitTypeInsn(
                            opcode: Int,
                            type: String?,
                        ) {
                            if (type != null && type.startsWith('[')) {
                                checkDescriptorOrSignature(type)
                            } else {
                                checkInternalName(type)
                            }
                        }

                        override fun visitFieldInsn(
                            opcode: Int,
                            owner: String?,
                            name: String?,
                            descriptor: String?,
                        ) {
                            checkInternalName(owner)
                            checkDescriptorOrSignature(descriptor)
                        }

                        override fun visitMethodInsn(
                            opcode: Int,
                            owner: String?,
                            name: String?,
                            descriptor: String?,
                            isInterface: Boolean,
                        ) {
                            if (owner != null && owner.startsWith('[')) {
                                checkDescriptorOrSignature(owner)
                            } else {
                                checkInternalName(owner)
                            }
                            checkDescriptorOrSignature(descriptor)
                        }

                        override fun visitInvokeDynamicInsn(
                            name: String?,
                            descriptor: String?,
                            bootstrapMethodHandle: Handle?,
                            vararg bootstrapMethodArguments: Any?,
                        ) {
                            checkDescriptorOrSignature(descriptor)
                            if (bootstrapMethodHandle != null) {
                                checkInternalName(bootstrapMethodHandle.owner)
                                checkDescriptorOrSignature(bootstrapMethodHandle.desc)
                            }
                            for (arg in bootstrapMethodArguments) {
                                when (arg) {
                                    is Type -> checkType(arg)
                                    is Handle -> {
                                        checkInternalName(arg.owner)
                                        checkDescriptorOrSignature(arg.desc)
                                    }
                                }
                            }
                        }

                        override fun visitLdcInsn(value: Any?) {
                            if (value is Type) checkType(value)
                        }

                        override fun visitMultiANewArrayInsn(
                            descriptor: String?,
                            numDimensions: Int,
                        ) {
                            checkDescriptorOrSignature(descriptor)
                        }

                        override fun visitTryCatchBlock(
                            start: Label?,
                            end: Label?,
                            handler: Label?,
                            type: String?,
                        ) {
                            checkInternalName(type)
                        }

                        override fun visitLocalVariable(
                            name: String?,
                            descriptor: String?,
                            signature: String?,
                            start: Label?,
                            end: Label?,
                            index: Int,
                        ) {
                            checkDescriptorOrSignature(descriptor)
                            checkDescriptorOrSignature(signature)
                        }
                    }
                }
            },
            0,
        )

        return found
    }

    private fun normalizeInternalName(raw: String): String? {
        var trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        while (trimmed.startsWith('[')) {
            trimmed = trimmed.removePrefix("[")
        }
        if (trimmed.startsWith('L') && trimmed.endsWith(';')) {
            trimmed = trimmed.substring(1, trimmed.length - 1)
        }
        return trimmed.takeIf { '/' in it }
    }
}

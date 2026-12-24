package com.mysmsapp.privatesms.core.security

import java.io.File

private val INVALID_TEST_SUBDIR_TOKENS = listOf("/", "\\", "..")

/**
 * Test-only helper checking whether a stored ciphertext attachment exists beneath [appFilesDir],
 * preserving canonical path-traversal rejection.
 */
fun ciphertextAttachmentExists(
    appFilesDir: File,
    relativeFilePath: String,
): Boolean {
    val resolved = File(appFilesDir, relativeFilePath).canonicalFile
    val rootCanonical = appFilesDir.canonicalFile
    if (!resolved.path.startsWith(rootCanonical.path + File.separator)) {
        throw AttachmentCryptoException("Rejected path traversal in attachment path.")
    }
    return resolved.exists()
}

/**
 * Test-only helper listing stored `.tink` ciphertext files under [appFilesDir]/[subdirectory].
 */
fun listStoredCiphertextFiles(
    appFilesDir: File,
    subdirectory: String = TinkStreamingAttachmentCrypto.VAULT_ATTACHMENTS_DIR_NAME,
): List<File> {
    val trimmed = subdirectory.trim()
    if (trimmed.isEmpty() || INVALID_TEST_SUBDIR_TOKENS.any { trimmed.contains(it) }) {
        throw AttachmentCryptoException("Rejected invalid attachment subdirectory.")
    }
    val dir = File(appFilesDir, trimmed)
    if (!dir.exists()) return emptyList()
    return dir
        .listFiles { f -> f.isFile && f.name.endsWith(".tink") }
        ?.toList()
        .orEmpty()
}

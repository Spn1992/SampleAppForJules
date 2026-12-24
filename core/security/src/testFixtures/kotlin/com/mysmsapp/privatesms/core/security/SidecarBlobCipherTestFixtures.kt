package com.mysmsapp.privatesms.core.security

private const val PLAINTEXT_SHA256_HEX_LENGTH = 64

/**
 * Test-only helper that extracts the leading 64-hex-character plaintext SHA-256 digest from a
 * validated key-bound (`<sha256>-<keyTag>`) or legacy (`<sha256>`) sidecar blob storage ID.
 */
fun extractPlaintextSha256(blobId: String): String =
    SidecarBlobCipher.validateBlobStorageId(blobId).substring(0, PLAINTEXT_SHA256_HEX_LENGTH)

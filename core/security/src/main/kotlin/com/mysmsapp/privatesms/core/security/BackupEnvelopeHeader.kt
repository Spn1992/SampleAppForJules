package com.mysmsapp.privatesms.core.security

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.util.UUID

/**
 * Versioned binary envelope header (`PSMSBK01`) preceding the Tink `StreamingAead` ciphertext stream.
 *
 * Layout (big-endian):
 * - `[0..7]`   `magic`: 8 bytes ASCII `"PSMSBK01"`
 * - `[8..9]`   `formatVersion`: uint16 (`1`)
 * - `[10..13]` `headerTotalLength`: int32 (`[128..16384]`)
 * - `[14..29]` `backupId`: 16-byte UUID (`msb`, `lsb`)
 * - `[30..37]` `createdAtEpochMillis`: int64
 * - `[38]`     `slot1KdfAlgorithm`: uint8 (`1` = Argon2id v1.3, `2` = PBKDF2-HMAC-SHA256)
 * - `[39..42]` `slot1MemoryKiB`: int32
 * - `[43..46]` `slot1Iterations`: int32
 * - `[47..50]` `slot1Parallelism`: int32
 * - `[51..66]` `slot1Salt`: 16 bytes
 * - `[67..68]` `slot1WrappedKeysetLength`: uint16 (`N`)
 * - `[..]`     `slot1WrappedKeyset`: `N` bytes (`TinkProtoKeysetFormat.serializeEncryptedKeyset`)
 * - `[..]`     `slot2KdfAlgorithm`: uint8 (`1` = HKDF-SHA256)
 * - `[..]`     `slot2Salt`: 16 bytes
 * - `[..]`     `slot2WrappedKeysetLength`: uint16 (`M`)
 * - `[..]`     `slot2WrappedKeyset`: `M` bytes (`TinkProtoKeysetFormat.serializeEncryptedKeyset`)
 * - `[..]`     `headerMacLength`: uint16 (`K`, 37 bytes for `HMAC_SHA256_256BITTAG`)
 * - `[..]`     `headerMacTag`: `K` bytes (`HMAC_SHA256_256BITTAG` over `rawHeaderBytes[0 until macFieldOffset]`)
 */
class BackupEnvelopeHeader internal constructor(
    val formatVersion: Int,
    val backupId: UUID,
    val createdAtEpochMillis: Long,
    val slot1KdfSpec: Slot1KdfSpec,
    private val slot1SaltInternal: ByteArray,
    private val slot1WrappedKeysetInternal: ByteArray,
    val slot2KdfAlgorithm: Slot2KdfAlgorithm,
    private val slot2SaltInternal: ByteArray,
    private val slot2WrappedKeysetInternal: ByteArray,
    private val headerPrefixForMacInternal: ByteArray,
    private val headerMacTagInternal: ByteArray,
    private val rawHeaderBytesInternal: ByteArray,
) {
    val slot1Salt: ByteArray get() = slot1SaltInternal.copyOf()
    val slot1WrappedKeyset: ByteArray get() = slot1WrappedKeysetInternal.copyOf()
    val slot2Salt: ByteArray get() = slot2SaltInternal.copyOf()
    val slot2WrappedKeyset: ByteArray get() = slot2WrappedKeysetInternal.copyOf()
    val headerPrefixForMac: ByteArray get() = headerPrefixForMacInternal.copyOf()
    val headerMacTag: ByteArray get() = headerMacTagInternal.copyOf()
    val rawHeaderBytes: ByteArray get() = rawHeaderBytesInternal.copyOf()
    val totalLengthBytes: Int get() = rawHeaderBytesInternal.size

    companion object {
        const val MAGIC_STRING = "PSMSBK01"
        val MAGIC_BYTES: ByteArray = MAGIC_STRING.toByteArray(Charsets.US_ASCII)
        const val CURRENT_FORMAT_VERSION = 1

        private const val PREAMBLE_LENGTH = 14 // 8B magic + 2B version + 4B total length
        private const val MIN_HEADER_LENGTH = 128
        private const val MAX_HEADER_LENGTH = 16_384
        private const val MIN_WRAPPED_KEYSET_BYTES = 32
        private const val MAX_WRAPPED_KEYSET_BYTES = 2_048
        private const val MIN_MAC_TAG_BYTES = 32
        private const val MAX_MAC_TAG_BYTES = 64

        internal fun assemble(
            backupId: UUID,
            createdAtEpochMillis: Long,
            slot1KdfSpec: Slot1KdfSpec,
            slot1Salt: ByteArray,
            slot1WrappedKeyset: ByteArray,
            slot2KdfAlgorithm: Slot2KdfAlgorithm,
            slot2Salt: ByteArray,
            slot2WrappedKeyset: ByteArray,
            expectedMacTagLength: Int,
            computeHeaderMac: (headerPrefixBytes: ByteArray) -> ByteArray,
        ): BackupEnvelopeHeader {
            slot1KdfSpec.validateOrThrow()
            require(slot1Salt.size == BackupKeyDerivation.SALT_LENGTH_BYTES) {
                "Slot 1 salt must be ${BackupKeyDerivation.SALT_LENGTH_BYTES} bytes"
            }
            require(slot2Salt.size == BackupKeyDerivation.SALT_LENGTH_BYTES) {
                "Slot 2 salt must be ${BackupKeyDerivation.SALT_LENGTH_BYTES} bytes"
            }
            require(slot1WrappedKeyset.size in MIN_WRAPPED_KEYSET_BYTES..MAX_WRAPPED_KEYSET_BYTES) {
                "Slot 1 wrapped keyset size out of range: ${slot1WrappedKeyset.size}"
            }
            require(slot2WrappedKeyset.size in MIN_WRAPPED_KEYSET_BYTES..MAX_WRAPPED_KEYSET_BYTES) {
                "Slot 2 wrapped keyset size out of range: ${slot2WrappedKeyset.size}"
            }
            require(expectedMacTagLength in MIN_MAC_TAG_BYTES..MAX_MAC_TAG_BYTES) {
                "Expected MAC tag length out of range: $expectedMacTagLength"
            }

            val bodyStream = ByteArrayOutputStream(512)
            DataOutputStream(bodyStream).use { out ->
                out.writeLong(backupId.mostSignificantBits)
                out.writeLong(backupId.leastSignificantBits)
                out.writeLong(createdAtEpochMillis)

                out.writeByte(slot1KdfSpec.algorithm.id.toInt())
                out.writeInt(slot1KdfSpec.memoryKiB)
                out.writeInt(slot1KdfSpec.iterations)
                out.writeInt(slot1KdfSpec.parallelism)
                out.write(slot1Salt)
                out.writeShort(slot1WrappedKeyset.size)
                out.write(slot1WrappedKeyset)

                out.writeByte(slot2KdfAlgorithm.id.toInt())
                out.write(slot2Salt)
                out.writeShort(slot2WrappedKeyset.size)
                out.write(slot2WrappedKeyset)
            }
            val bodyBytes = bodyStream.toByteArray()
            val totalLength = PREAMBLE_LENGTH + bodyBytes.size + 2 + expectedMacTagLength
            check(totalLength in MIN_HEADER_LENGTH..MAX_HEADER_LENGTH) {
                "Assembled header length $totalLength outside [$MIN_HEADER_LENGTH..$MAX_HEADER_LENGTH]"
            }

            val headerPrefix =
                ByteBuffer
                    .allocate(PREAMBLE_LENGTH + bodyBytes.size)
                    .order(ByteOrder.BIG_ENDIAN)
                    .put(MAGIC_BYTES)
                    .putShort(CURRENT_FORMAT_VERSION.toShort())
                    .putInt(totalLength)
                    .put(bodyBytes)
                    .array()

            val macTag = computeHeaderMac(headerPrefix)
            if (macTag.size != expectedMacTagLength) {
                throw GeneralSecurityException(
                    "Header MAC length mismatch: expected $expectedMacTagLength, got ${macTag.size}",
                )
            }

            val rawHeaderBytes =
                ByteBuffer
                    .allocate(totalLength)
                    .order(ByteOrder.BIG_ENDIAN)
                    .put(headerPrefix)
                    .putShort(macTag.size.toShort())
                    .put(macTag)
                    .array()

            return BackupEnvelopeHeader(
                formatVersion = CURRENT_FORMAT_VERSION,
                backupId = backupId,
                createdAtEpochMillis = createdAtEpochMillis,
                slot1KdfSpec = slot1KdfSpec,
                slot1SaltInternal = slot1Salt.copyOf(),
                slot1WrappedKeysetInternal = slot1WrappedKeyset.copyOf(),
                slot2KdfAlgorithm = slot2KdfAlgorithm,
                slot2SaltInternal = slot2Salt.copyOf(),
                slot2WrappedKeysetInternal = slot2WrappedKeyset.copyOf(),
                headerPrefixForMacInternal = headerPrefix,
                headerMacTagInternal = macTag.copyOf(),
                rawHeaderBytesInternal = rawHeaderBytes,
            )
        }

        /**
         * Reads and validates the structural framing of a [BackupEnvelopeHeader] from [inputStream],
         * leaving [inputStream] positioned at the exact first byte of the `StreamingAead` ciphertext.
         */
        @Throws(IOException::class, GeneralSecurityException::class)
        fun readFrom(inputStream: InputStream): BackupEnvelopeHeader {
            val preamble = readExact(inputStream, PREAMBLE_LENGTH, "backup envelope preamble")
            for (i in MAGIC_BYTES.indices) {
                if (preamble[i] != MAGIC_BYTES[i]) {
                    throw GeneralSecurityException("Invalid backup header magic bytes")
                }
            }

            val preambleBuffer =
                ByteBuffer
                    .wrap(preamble, MAGIC_BYTES.size, PREAMBLE_LENGTH - MAGIC_BYTES.size)
                    .order(ByteOrder.BIG_ENDIAN)
            val version = preambleBuffer.short.toInt() and 0xFFFF
            if (version != CURRENT_FORMAT_VERSION) {
                throw GeneralSecurityException("Unsupported backup envelope format version: $version")
            }

            val totalLength = preambleBuffer.int
            if (totalLength !in MIN_HEADER_LENGTH..MAX_HEADER_LENGTH) {
                throw GeneralSecurityException(
                    "Invalid backup envelope header length: $totalLength (allowed $MIN_HEADER_LENGTH..$MAX_HEADER_LENGTH)",
                )
            }

            val remainingLength = totalLength - PREAMBLE_LENGTH
            val remainingBytes = readExact(inputStream, remainingLength, "backup envelope header body")

            val rawHeaderBytes = ByteArray(totalLength)
            preamble.copyInto(rawHeaderBytes, endIndex = PREAMBLE_LENGTH)
            remainingBytes.copyInto(
                destination = rawHeaderBytes,
                destinationOffset = PREAMBLE_LENGTH,
                endIndex = remainingLength,
            )

            return parseRawHeader(rawHeaderBytes)
        }

        @Throws(GeneralSecurityException::class)
        fun parseRawHeader(rawHeaderBytes: ByteArray): BackupEnvelopeHeader {
            if (rawHeaderBytes.size !in MIN_HEADER_LENGTH..MAX_HEADER_LENGTH) {
                throw GeneralSecurityException("Raw header size out of bounds: ${rawHeaderBytes.size}")
            }
            for (i in MAGIC_BYTES.indices) {
                if (rawHeaderBytes[i] != MAGIC_BYTES[i]) {
                    throw GeneralSecurityException("Invalid backup header magic bytes")
                }
            }

            val buf = ByteBuffer.wrap(rawHeaderBytes).order(ByteOrder.BIG_ENDIAN)
            buf.position(MAGIC_BYTES.size)
            val version = buf.short.toInt() and 0xFFFF
            if (version != CURRENT_FORMAT_VERSION) {
                throw GeneralSecurityException("Unsupported backup envelope format version: $version")
            }

            val declaredLength = buf.int
            if (declaredLength != rawHeaderBytes.size) {
                throw GeneralSecurityException(
                    "Declared header length ($declaredLength) does not match actual bytes (${rawHeaderBytes.size})",
                )
            }

            val backupId = UUID(readLongRequired(buf), readLongRequired(buf))
            val createdAtEpochMillis = readLongRequired(buf)

            val slot1Alg = Slot1KdfAlgorithm.fromId(readByteRequired(buf))
            val slot1MemoryKiB = readIntRequired(buf)
            val slot1Iterations = readIntRequired(buf)
            val slot1Parallelism = readIntRequired(buf)
            val slot1KdfSpec =
                Slot1KdfSpec(
                    algorithm = slot1Alg,
                    memoryKiB = slot1MemoryKiB,
                    iterations = slot1Iterations,
                    parallelism = slot1Parallelism,
                ).also { it.validateOrThrow() }

            val slot1Salt = readBytesRequired(buf, BackupKeyDerivation.SALT_LENGTH_BYTES)
            val slot1WrappedLen = readUShortRequired(buf)
            if (slot1WrappedLen !in MIN_WRAPPED_KEYSET_BYTES..MAX_WRAPPED_KEYSET_BYTES) {
                throw GeneralSecurityException("Slot 1 wrapped keyset length out of bounds: $slot1WrappedLen")
            }
            val slot1WrappedKeyset = readBytesRequired(buf, slot1WrappedLen)

            val slot2Alg = Slot2KdfAlgorithm.fromId(readByteRequired(buf))
            val slot2Salt = readBytesRequired(buf, BackupKeyDerivation.SALT_LENGTH_BYTES)
            val slot2WrappedLen = readUShortRequired(buf)
            if (slot2WrappedLen !in MIN_WRAPPED_KEYSET_BYTES..MAX_WRAPPED_KEYSET_BYTES) {
                throw GeneralSecurityException("Slot 2 wrapped keyset length out of bounds: $slot2WrappedLen")
            }
            val slot2WrappedKeyset = readBytesRequired(buf, slot2WrappedLen)

            val macFieldOffset = buf.position()
            val macLen = readUShortRequired(buf)
            if (macLen !in MIN_MAC_TAG_BYTES..MAX_MAC_TAG_BYTES) {
                throw GeneralSecurityException("Header MAC tag length out of bounds: $macLen")
            }
            val macTag = readBytesRequired(buf, macLen)

            if (buf.hasRemaining()) {
                throw GeneralSecurityException("Unexpected trailing bytes (${buf.remaining()}) in backup envelope header")
            }

            val headerPrefixForMac = rawHeaderBytes.copyOfRange(0, macFieldOffset)
            return BackupEnvelopeHeader(
                formatVersion = version,
                backupId = backupId,
                createdAtEpochMillis = createdAtEpochMillis,
                slot1KdfSpec = slot1KdfSpec,
                slot1SaltInternal = slot1Salt,
                slot1WrappedKeysetInternal = slot1WrappedKeyset,
                slot2KdfAlgorithm = slot2Alg,
                slot2SaltInternal = slot2Salt,
                slot2WrappedKeysetInternal = slot2WrappedKeyset,
                headerPrefixForMacInternal = headerPrefixForMac,
                headerMacTagInternal = macTag,
                rawHeaderBytesInternal = rawHeaderBytes.copyOf(),
            )
        }

        private fun readExact(
            inputStream: InputStream,
            length: Int,
            section: String,
        ): ByteArray {
            val out = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = inputStream.read(out, offset, length - offset)
                if (read < 0) {
                    throw EOFException("Truncated $section: expected $length bytes, got $offset")
                }
                offset += read
            }
            return out
        }

        private fun readByteRequired(buf: ByteBuffer): Byte {
            if (buf.remaining() < 1) throw GeneralSecurityException("Truncated backup header")
            return buf.get()
        }

        private fun readUShortRequired(buf: ByteBuffer): Int {
            if (buf.remaining() < 2) throw GeneralSecurityException("Truncated backup header")
            return buf.short.toInt() and 0xFFFF
        }

        private fun readIntRequired(buf: ByteBuffer): Int {
            if (buf.remaining() < 4) throw GeneralSecurityException("Truncated backup header")
            return buf.int
        }

        private fun readLongRequired(buf: ByteBuffer): Long {
            if (buf.remaining() < 8) throw GeneralSecurityException("Truncated backup header")
            return buf.long
        }

        private fun readBytesRequired(
            buf: ByteBuffer,
            count: Int,
        ): ByteArray {
            if (count < 0 || buf.remaining() < count) {
                throw GeneralSecurityException("Truncated backup header: needed $count bytes, remaining ${buf.remaining()}")
            }
            val bytes = ByteArray(count)
            buf.get(bytes)
            return bytes
        }
    }
}

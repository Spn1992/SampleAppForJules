package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DirectBootTriggerIndexStoreTest {
    private lateinit var appContext: Context
    private lateinit var fixedWrappingKeyProvider: DirectBootWrappingKeyProvider

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        val fixedKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        fixedWrappingKeyProvider =
            object : DirectBootWrappingKeyProvider {
                override fun getOrCreateWrappingKey(): SecretKey = fixedKey
            }
        val dpDir = appContext.createDeviceProtectedStorageContext().noBackupFilesDir
        dpDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    @Test
    fun `persists Tink AES256_GCM encrypted trigger index inside device-protected noBackupFilesDir and survives reload`() {
        val store1 = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val travelUuid = "11111111-2222-4333-8444-555555555555"
        val smsUuid = "66666666-7777-4888-9999-aaaaaaaaaaaa"

        store1.upsertEntry(
            DirectBootTriggerEntry(
                scheduleUuid = travelUuid.uppercase(),
                triggerEpochMillis = 1_765_000_200_000L,
                itemType = DirectBootItemType.TRAVEL_REMINDER,
            ),
            nowEpochMillis = 1_765_000_000_000L,
        )
        store1.upsertEntry(
            DirectBootTriggerEntry(
                scheduleUuid = smsUuid,
                triggerEpochMillis = 1_765_000_100_000L,
                itemType = DirectBootItemType.SCHEDULED_SMS,
            ),
            nowEpochMillis = 1_765_000_000_100L,
        )

        val deviceProtectedNoBackup = appContext.createDeviceProtectedStorageContext().noBackupFilesDir
        assertEquals(deviceProtectedNoBackup.canonicalPath, store1.storageDirectory().canonicalPath)
        assertTrue(store1.indexFile().exists())

        // Reload using a fresh store instance sharing the same Keystore wrapping key
        val store2 = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val entries = store2.readEntries()
        assertEquals(2, entries.size)
        // Sorted chronologically by triggerEpochMillis
        assertEquals(smsUuid, entries[0].scheduleUuid)
        assertEquals(DirectBootItemType.SCHEDULED_SMS, entries[0].itemType)
        assertEquals(travelUuid, entries[1].scheduleUuid)
        assertEquals(DirectBootItemType.TRAVEL_REMINDER, entries[1].itemType)
        assertFalse(entries[1].firedWhileLocked)

        val marked =
            store2.markFiredWhileLocked(
                itemType = DirectBootItemType.TRAVEL_REMINDER,
                scheduleUuid = travelUuid,
                nowEpochMillis = 1_765_000_200_000L,
            )
        assertNotNull(marked)
        assertTrue(store2.readEntries().first { it.scheduleUuid == travelUuid }.firedWhileLocked)
    }

    @Test
    fun `rejects tampered ciphertext in device-protected trigger index with GeneralSecurityException`() {
        val store = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        store.upsertEntry(
            DirectBootTriggerEntry(
                scheduleUuid = "123e4567-e89b-12d3-a456-426614174000",
                triggerEpochMillis = 1_765_100_000_000L,
                itemType = DirectBootItemType.BILL_REMINDER,
            ),
        )

        val file = store.indexFile()
        val tampered = file.readBytes()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0x5A).toByte()
        file.writeBytes(tampered)

        try {
            store.readEntries()
            fail("Expected GeneralSecurityException when Direct Boot ciphertext is tampered")
        } catch (_: GeneralSecurityException) {
            // Expected authenticated decryption failure
        }
    }

    @Test
    fun `strictly forbids storing PII phone numbers PNRs amounts or SMS bodies in DirectBootTriggerEntry`() {
        val forbiddenInputs =
            listOf(
                "+919820144120",
                "PNR-8421904412",
                "INR 18,450.00",
                "नमस्ते माँ, मैं ट्रेन में बैठ गया हूँ",
                "sqlcipher_master_key",
            )
        for (forbidden in forbiddenInputs) {
            try {
                DirectBootTriggerEntry(
                    scheduleUuid = forbidden,
                    triggerEpochMillis = 1_765_000_000_000L,
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                )
                fail("DirectBootTriggerEntry must reject non-UUID / PII input: $forbidden")
            } catch (_: IllegalArgumentException) {
                // Expected strict RFC 4122 UUID invariant
            }
        }

        val store = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val validUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        store.upsertEntry(
            DirectBootTriggerEntry(
                scheduleUuid = validUuid,
                triggerEpochMillis = 1_765_200_000_000L,
                itemType = DirectBootItemType.TRAVEL_REMINDER,
            ),
        )

        // Raw on-disk ciphertext must not even leak the plaintext UUID or JSON field names
        val rawDiskAscii = String(store.indexFile().readBytes(), StandardCharsets.ISO_8859_1)
        assertFalse(rawDiskAscii.contains(validUuid))
        assertFalse(rawDiskAscii.contains("TRAVEL_REMINDER"))
        assertFalse(rawDiskAscii.contains("privatesms_encrypted.db"))
    }
}

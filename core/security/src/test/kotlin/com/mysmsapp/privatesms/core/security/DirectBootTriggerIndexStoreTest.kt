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

    @Test
    fun `caches Tink Aead across operations and returns atomic entry counts from mutators`() {
        var wrappingKeyCalls = 0
        val countingProvider =
            object : DirectBootWrappingKeyProvider {
                override fun getOrCreateWrappingKey(): SecretKey {
                    wrappingKeyCalls++
                    return fixedWrappingKeyProvider.getOrCreateWrappingKey()
                }
            }

        val store = DirectBootTriggerIndexStore(appContext, countingProvider)
        val firstUuid = "11111111-1111-4111-8111-111111111111"
        val secondUuid = "22222222-2222-4222-8222-222222222222"

        val countAfterFirst =
            store.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = firstUuid,
                    triggerEpochMillis = 1_765_000_100_000L,
                    itemType = DirectBootItemType.TRAVEL_REMINDER,
                ),
            )
        val countAfterSecond =
            store.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = secondUuid,
                    triggerEpochMillis = 1_765_000_200_000L,
                    itemType = DirectBootItemType.SCHEDULED_SMS,
                ),
            )
        val entries = store.readEntries()
        val countAfterRemoveMissing =
            store.removeEntry(
                itemType = DirectBootItemType.BILL_REMINDER,
                scheduleUuid = "33333333-3333-4333-8333-333333333333",
            )
        val countAfterRemoveFirst =
            store.removeEntry(
                itemType = DirectBootItemType.TRAVEL_REMINDER,
                scheduleUuid = firstUuid,
            )
        val countAfterReplace =
            store.replaceEntries(
                listOf(
                    DirectBootTriggerEntry(
                        scheduleUuid = secondUuid,
                        triggerEpochMillis = 1_765_000_300_000L,
                        itemType = DirectBootItemType.SCHEDULED_SMS,
                    ),
                ),
            )

        assertEquals(1, countAfterFirst)
        assertEquals(2, countAfterSecond)
        assertEquals(2, entries.size)
        assertEquals(2, countAfterRemoveMissing)
        assertEquals(1, countAfterRemoveFirst)
        assertEquals(1, countAfterReplace)
        assertEquals(
            "Wrapping key provider must be called strictly once after Tink Aead warm-up",
            1,
            wrappingKeyCalls,
        )
    }

    @Test
    fun `invalidates cached Aead and regenerates wrapped DEK cleanly when wrapped key file is deleted`() {
        var wrappingKeyCalls = 0
        val countingProvider =
            object : DirectBootWrappingKeyProvider {
                override fun getOrCreateWrappingKey(): SecretKey {
                    wrappingKeyCalls++
                    return fixedWrappingKeyProvider.getOrCreateWrappingKey()
                }
            }

        val store = DirectBootTriggerIndexStore(appContext, countingProvider)
        val firstUuid = "44444444-4444-4444-8444-444444444444"
        store.upsertEntry(
            DirectBootTriggerEntry(
                scheduleUuid = firstUuid,
                triggerEpochMillis = 1_765_300_000_000L,
                itemType = DirectBootItemType.CUSTOM_REMINDER,
            ),
        )
        assertEquals(1, wrappingKeyCalls)

        // Simulate storage reset / test cleanup deleting the wrapped DEK file
        val wrappedKeyFile = java.io.File(store.storageDirectory(), DirectBootTriggerIndexStore.WRAPPED_KEY_FILE_NAME)
        assertTrue(wrappedKeyFile.exists())
        assertTrue(wrappedKeyFile.delete())
        store.indexFile().delete()

        val secondUuid = "55555555-5555-4555-8555-555555555555"
        val count =
            store.upsertEntry(
                DirectBootTriggerEntry(
                    scheduleUuid = secondUuid,
                    triggerEpochMillis = 1_765_400_000_000L,
                    itemType = DirectBootItemType.BILL_REMINDER,
                ),
            )
        assertEquals(1, count)
        assertTrue(wrappedKeyFile.exists())
        assertEquals(2, wrappingKeyCalls)
        assertEquals(listOf(secondUuid), store.readEntries().map { it.scheduleUuid })
    }

    @Test
    fun `KeystoreDirectBootWrappingKeyProvider caches SecretKey reference across calls`() {
        val provider = KeystoreDirectBootWrappingKeyProvider(appContext)
        val firstKey = provider.getOrCreateWrappingKey()
        val secondKey = provider.getOrCreateWrappingKey()
        assertTrue("Expected identical cached SecretKey reference", firstKey === secondKey)
    }

    @Test
    fun `removeEntries deletes multiple keys in one encrypted file write and respects itemType`() {
        val store = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val billUuid1 = "11111111-aaaa-4111-8111-111111111111"
        val billUuid2 = "22222222-bbbb-4222-8222-222222222222"
        val billUuid3 = "33333333-cccc-4333-8333-333333333333"
        val smsUuidSameAsBill1 = billUuid1
        val keptTravelUuid = "44444444-dddd-4444-8444-444444444444"

        store.replaceEntries(
            entries =
                listOf(
                    DirectBootTriggerEntry(billUuid1, 1_765_000_100_000L, DirectBootItemType.BILL_REMINDER),
                    DirectBootTriggerEntry(billUuid2, 1_765_000_200_000L, DirectBootItemType.BILL_REMINDER),
                    DirectBootTriggerEntry(billUuid3, 1_765_000_300_000L, DirectBootItemType.BILL_REMINDER),
                    DirectBootTriggerEntry(smsUuidSameAsBill1, 1_765_000_400_000L, DirectBootItemType.SCHEDULED_SMS),
                    DirectBootTriggerEntry(keptTravelUuid, 1_765_000_500_000L, DirectBootItemType.TRAVEL_REMINDER),
                ),
            nowEpochMillis = 1_765_000_000_000L,
        )
        store.resetIndexWriteCountForTesting()

        val remainingCount =
            store.removeEntries(
                keys =
                    listOf(
                        DirectBootItemType.BILL_REMINDER to billUuid1.uppercase(),
                        DirectBootItemType.BILL_REMINDER to billUuid2,
                        DirectBootItemType.BILL_REMINDER to billUuid3,
                        DirectBootItemType.BILL_REMINDER to "99999999-9999-4999-8999-999999999999",
                    ),
                nowEpochMillis = 1_765_000_050_000L,
            )

        assertEquals(2, remainingCount)
        assertEquals(
            "Batch removal of multiple schedules must rewrite the encrypted index file strictly once",
            1L,
            store.indexWriteCountForTesting(),
        )
        val remaining = store.readEntries()
        assertEquals(2, remaining.size)
        assertEquals(
            setOf(
                DirectBootItemType.SCHEDULED_SMS to smsUuidSameAsBill1,
                DirectBootItemType.TRAVEL_REMINDER to keptTravelUuid,
            ),
            remaining.map { it.itemType to it.scheduleUuid }.toSet(),
        )
    }

    @Test
    fun `removeEntries skips rewriting encrypted index file when keys are empty or absent`() {
        val store = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val billUuid = "55555555-aaaa-4555-8555-555555555555"

        // Empty store: zero writes
        assertEquals(0, store.removeEntries(listOf(DirectBootItemType.BILL_REMINDER to billUuid)))
        assertEquals(0L, store.indexWriteCountForTesting())

        store.replaceEntries(
            entries = listOf(DirectBootTriggerEntry(billUuid, 1_765_000_100_000L, DirectBootItemType.BILL_REMINDER)),
            nowEpochMillis = 1_765_000_000_000L,
        )
        val ciphertextBefore = store.indexFile().readBytes()
        store.resetIndexWriteCountForTesting()

        assertEquals(1, store.removeEntries(emptyList()))
        assertEquals(
            1,
            store.removeEntries(
                listOf(
                    DirectBootItemType.TRAVEL_REMINDER to billUuid,
                    DirectBootItemType.BILL_REMINDER to "66666666-bbbb-4666-8666-666666666666",
                ),
            ),
        )
        assertEquals(
            "No-op batch removal must not rewrite the encrypted index file",
            0L,
            store.indexWriteCountForTesting(),
        )
        assertTrue(ciphertextBefore.contentEquals(store.indexFile().readBytes()))
    }
}

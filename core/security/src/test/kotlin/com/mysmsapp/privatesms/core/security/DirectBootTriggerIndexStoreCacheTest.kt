package com.mysmsapp.privatesms.core.security

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DirectBootTriggerIndexStoreCacheTest {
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
    fun `readEntries and findEntry reuse cached snapshot with single decryption and O(1) lookup`() {
        val writerStore = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val travelUuid = "11111111-1111-4111-8111-111111111111"
        val billUuid = "22222222-2222-4222-8222-222222222222"
        val smsUuid = "33333333-3333-4333-8333-333333333333"
        writerStore.replaceEntries(
            entries =
                listOf(
                    DirectBootTriggerEntry(billUuid, 1_765_000_200_000L, DirectBootItemType.BILL_REMINDER),
                    DirectBootTriggerEntry(travelUuid, 1_765_000_100_000L, DirectBootItemType.TRAVEL_REMINDER),
                    DirectBootTriggerEntry(smsUuid, 1_765_000_300_000L, DirectBootItemType.SCHEDULED_SMS),
                ),
            nowEpochMillis = 1_765_000_000_000L,
        )

        val coldStore = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val firstRead = coldStore.readEntries()
        val secondRead = coldStore.readEntries()
        val foundTravel = coldStore.findEntry(DirectBootItemType.TRAVEL_REMINDER, travelUuid.uppercase())
        val foundBill = coldStore.findEntry(DirectBootItemType.BILL_REMINDER, billUuid)
        val wrongType = coldStore.findEntry(DirectBootItemType.SCHEDULED_SMS, travelUuid)
        val missing = coldStore.findEntry(DirectBootItemType.CUSTOM_REMINDER, "44444444-4444-4444-8444-444444444444")

        assertEquals(listOf(travelUuid, billUuid, smsUuid), firstRead.map { it.scheduleUuid })
        assertEquals(firstRead, secondRead)
        assertEquals(travelUuid, foundTravel?.scheduleUuid)
        assertEquals(billUuid, foundBill?.scheduleUuid)
        assertNull(wrongType)
        assertNull(missing)
        assertEquals(
            "Cold store should decrypt once across repeated readEntries() and findEntry() calls",
            1L,
            coldStore.indexDecryptionCountForTesting(),
        )
    }

    @Test
    fun `external overwrite deletion and clear invalidate cached snapshot and reload from disk`() {
        val storeA = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val storeB = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val firstUuid = "aaaaaaaa-1111-4111-8111-111111111111"
        val secondUuid = "bbbbbbbb-2222-4222-8222-222222222222"

        storeA.upsertEntry(
            DirectBootTriggerEntry(firstUuid, 1_765_000_100_000L, DirectBootItemType.TRAVEL_REMINDER),
            nowEpochMillis = 1_765_000_000_000L,
        )
        assertNotNull(storeA.findEntry(DirectBootItemType.TRAVEL_REMINDER, firstUuid))
        assertEquals(0L, storeA.indexDecryptionCountForTesting())

        // External overwrite by another store instance invalidates storeA's cache
        storeB.replaceEntries(
            entries = listOf(DirectBootTriggerEntry(secondUuid, 1_765_000_200_000L, DirectBootItemType.BILL_REMINDER)),
            nowEpochMillis = 1_765_000_050_000L,
        )
        assertNull(storeA.findEntry(DirectBootItemType.TRAVEL_REMINDER, firstUuid))
        assertNotNull(storeA.findEntry(DirectBootItemType.BILL_REMINDER, secondUuid))
        assertEquals(1L, storeA.indexDecryptionCountForTesting())

        // External file deletion invalidates cache immediately
        assertTrue(storeA.indexFile().delete())
        assertTrue(storeA.readEntries().isEmpty())
        assertNull(storeA.findEntry(DirectBootItemType.BILL_REMINDER, secondUuid))

        // Repopulate and verify clear() invalidates cache
        storeA.upsertEntry(
            DirectBootTriggerEntry(firstUuid, 1_765_000_300_000L, DirectBootItemType.CUSTOM_REMINDER),
        )
        assertNotNull(storeA.findEntry(DirectBootItemType.CUSTOM_REMINDER, firstUuid))
        storeA.clear()
        assertTrue(storeA.readEntries().isEmpty())
        assertNull(storeA.findEntry(DirectBootItemType.CUSTOM_REMINDER, firstUuid))
    }

    @Test
    fun `markFiredWhileLockedBatch marks multiple entries in one write and skips no-op writes`() {
        val store = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val uuid1 = "11111111-aaaa-4111-8111-111111111111"
        val uuid2 = "22222222-bbbb-4222-8222-222222222222"
        val uuid3 = "33333333-cccc-4333-8333-333333333333"

        store.replaceEntries(
            entries =
                listOf(
                    DirectBootTriggerEntry(uuid1, 1_765_000_100_000L, DirectBootItemType.TRAVEL_REMINDER),
                    DirectBootTriggerEntry(uuid2, 1_765_000_200_000L, DirectBootItemType.BILL_REMINDER),
                    DirectBootTriggerEntry(uuid3, 1_765_000_300_000L, DirectBootItemType.SCHEDULED_SMS),
                ),
            nowEpochMillis = 1_765_000_000_000L,
        )
        store.resetIndexWriteCountForTesting()
        store.resetIndexDecryptionCountForTesting()

        val updatedCount =
            store.markFiredWhileLockedBatch(
                keys =
                    listOf(
                        DirectBootItemType.TRAVEL_REMINDER to uuid1.uppercase(),
                        DirectBootItemType.BILL_REMINDER to uuid2,
                        DirectBootItemType.TRAVEL_REMINDER to "99999999-9999-4999-8999-999999999999",
                        DirectBootItemType.CUSTOM_REMINDER to uuid3,
                    ),
                nowEpochMillis = 1_765_000_400_000L,
            )

        assertEquals(2, updatedCount)
        assertEquals(1L, store.indexWriteCountForTesting())
        assertEquals(0L, store.indexDecryptionCountForTesting())
        assertTrue(store.findEntry(DirectBootItemType.TRAVEL_REMINDER, uuid1)!!.firedWhileLocked)
        assertTrue(store.findEntry(DirectBootItemType.BILL_REMINDER, uuid2)!!.firedWhileLocked)
        assertFalse(store.findEntry(DirectBootItemType.SCHEDULED_SMS, uuid3)!!.firedWhileLocked)

        // No-op calls: empty keys, missing keys, and already-fired keys must skip disk writes
        val ciphertextBefore = store.indexFile().readBytes()
        store.resetIndexWriteCountForTesting()
        assertEquals(0, store.markFiredWhileLockedBatch(emptyList()))
        assertEquals(
            0,
            store.markFiredWhileLockedBatch(
                listOf(
                    DirectBootItemType.TRAVEL_REMINDER to uuid1,
                    DirectBootItemType.BILL_REMINDER to uuid2,
                    DirectBootItemType.CUSTOM_REMINDER to uuid3,
                ),
            ),
        )
        assertEquals(0L, store.indexWriteCountForTesting())
        assertTrue(ciphertextBefore.contentEquals(store.indexFile().readBytes()))
    }

    @Test
    fun `mutating methods keep cached snapshot coherent without extra decryptions`() {
        val store = DirectBootTriggerIndexStore(appContext, fixedWrappingKeyProvider)
        val uuid1 = "55555555-aaaa-4555-8555-555555555555"
        val uuid2 = "66666666-bbbb-4666-8666-666666666666"
        val uuid3 = "77777777-cccc-4777-8777-777777777777"

        store.upsertEntry(DirectBootTriggerEntry(uuid1, 1_765_000_200_000L, DirectBootItemType.BILL_REMINDER))
        store.upsertEntry(DirectBootTriggerEntry(uuid2, 1_765_000_100_000L, DirectBootItemType.TRAVEL_REMINDER))
        assertEquals(listOf(uuid2, uuid1), store.readEntries().map { it.scheduleUuid })

        store.markFiredWhileLocked(DirectBootItemType.BILL_REMINDER, uuid1)
        assertTrue(store.findEntry(DirectBootItemType.BILL_REMINDER, uuid1)!!.firedWhileLocked)

        store.mergeEntries(
            desiredEntries =
                listOf(
                    DirectBootTriggerEntry(uuid3, 1_765_000_300_000L, DirectBootItemType.SCHEDULED_SMS),
                ),
            preserveLatestKeys = { setOf("${DirectBootItemType.BILL_REMINDER.name}:$uuid1") },
        )
        assertNotNull(store.findEntry(DirectBootItemType.BILL_REMINDER, uuid1))
        assertNull(store.findEntry(DirectBootItemType.TRAVEL_REMINDER, uuid2))
        assertNotNull(store.findEntry(DirectBootItemType.SCHEDULED_SMS, uuid3))

        store.removeEntries(listOf(DirectBootItemType.SCHEDULED_SMS to uuid3))
        assertNull(store.findEntry(DirectBootItemType.SCHEDULED_SMS, uuid3))
        assertEquals(1, store.readEntries().size)
        assertEquals(
            "In-process mutations should update cached snapshot atomically with zero decryptions",
            0L,
            store.indexDecryptionCountForTesting(),
        )
    }
}

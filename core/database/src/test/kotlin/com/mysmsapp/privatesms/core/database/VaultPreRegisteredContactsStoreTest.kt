package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultPreRegisteredContactsStoreTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var store: VaultPreRegisteredContactsStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        store = VaultPreRegisteredContactsStore(database.appMetadataDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `validateAndCanonicalizeVaultContactAddress canonicalizes phone formats and rejects invalid or group inputs`() {
        val (e164, e164Err) = validateAndCanonicalizeVaultContactAddress("+91 98765-43210")
        assertNull(e164Err)
        assertEquals("+919876543210", e164)

        val (trunkZero, trunkErr) = validateAndCanonicalizeVaultContactAddress("09876543210")
        assertNull(trunkErr)
        assertEquals("+919876543210", trunkZero)

        val (intlUs, intlErr) = validateAndCanonicalizeVaultContactAddress("+1 (415) 555-0199")
        assertNull(intlErr)
        assertEquals("+14155550199", intlUs)

        assertEquals(
            VaultContactValidationError.EMPTY,
            validateAndCanonicalizeVaultContactAddress("   ").second,
        )
        assertEquals(
            VaultContactValidationError.GROUP_NOT_SUPPORTED,
            validateAndCanonicalizeVaultContactAddress("+919876543210, +919811122233").second,
        )
        assertEquals(
            VaultContactValidationError.GROUP_NOT_SUPPORTED,
            validateAndCanonicalizeVaultContactAddress("+919876543210;+919811122233").second,
        )
        assertEquals(
            VaultContactValidationError.GROUP_NOT_SUPPORTED,
            validateAndCanonicalizeVaultContactAddress("Group MMS").second,
        )
        assertEquals(
            VaultContactValidationError.INVALID_ADDRESS,
            validateAndCanonicalizeVaultContactAddress("insert-address-token").second,
        )
        assertEquals(
            VaultContactValidationError.INVALID_ADDRESS,
            validateAndCanonicalizeVaultContactAddress("+0").second,
        )
    }

    @Test
    fun `registerContact persists to encrypted app_metadata deduplicates and updates display name`() =
        runTest {
            val first =
                store.registerContact(
                    rawAddress = "09876543210",
                    displayName = null,
                    nowMillis = 1_000L,
                )
            assertTrue(first.isSuccess)
            assertEquals("+919876543210", first.contact?.normalizedAddress)

            val rawMetadata =
                database.appMetadataDao().getByKey(
                    VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                )
            assertNotNull(rawMetadata)

            val updated =
                store.registerContact(
                    rawAddress = "+91 98765-43210",
                    displayName = "Alex Confidential",
                    nowMillis = 2_000L,
                )
            assertTrue(updated.isSuccess)
            assertEquals("+919876543210", updated.contact?.normalizedAddress)
            assertEquals("Alex Confidential", updated.contact?.displayName)
            assertEquals(1_000L, updated.contact?.createdAtMillis)

            val observed = store.observeContacts().first()
            assertEquals(1, observed.size)
            assertEquals("Alex Confidential", observed.single().displayTitle)
            assertEquals(setOf("+919876543210"), store.getNormalizedAddressesStrict())
        }

    @Test
    fun `removeContact removes matching canonical rule and cleans metadata when empty`() =
        runTest {
            store.registerContact(rawAddress = "+91 98765-43210", displayName = "Alex", nowMillis = 1_000L)
            store.registerContact(rawAddress = "+1 415 555 0199", displayName = "Jordan", nowMillis = 2_000L)

            assertTrue(store.removeContact("09876543210", nowMillis = 3_000L))
            assertFalse(store.removeContact("+919999999999", nowMillis = 3_500L))
            assertEquals(setOf("+14155550199"), store.getNormalizedAddressesStrict())

            assertTrue(store.removeContact("+14155550199", nowMillis = 4_000L))
            assertTrue(store.getContacts().isEmpty())
            assertNull(
                database.appMetadataDao().getByKey(
                    VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                ),
            )
        }

    @Test
    fun `registerContact with explicit createdAtMillis preserves original timestamp and ordering on undo restore`() =
        runTest {
            store.registerContact(rawAddress = "+91 98765-43210", displayName = "Earlier", nowMillis = 1_000L)
            store.registerContact(rawAddress = "+1 415 555 0199", displayName = "Later", nowMillis = 2_000L)

            val captured = store.getContacts().first { it.normalizedAddress == "+919876543210" }
            assertEquals(1_000L, captured.createdAtMillis)
            assertTrue(store.removeContact(captured.normalizedAddress, nowMillis = 3_000L))

            val restored =
                store.registerContact(
                    rawAddress = captured.displayAddress,
                    displayName = captured.displayName,
                    nowMillis = 4_000L,
                    createdAtMillis = captured.createdAtMillis,
                )
            assertTrue(restored.isSuccess)
            assertEquals("+91 98765-43210", restored.contact?.displayAddress)
            assertEquals("Earlier", restored.contact?.displayName)
            assertEquals(1_000L, restored.contact?.createdAtMillis)

            val ordered = store.getContacts()
            assertEquals(listOf("+14155550199", "+919876543210"), ordered.map { it.normalizedAddress })
        }
}

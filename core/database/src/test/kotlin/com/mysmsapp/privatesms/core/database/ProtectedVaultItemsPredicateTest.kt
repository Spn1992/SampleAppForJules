package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProtectedVaultItemsPredicateTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        dao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun nullableHiddenMessagesList_failsClosedWhenNullAndDetectsVaultAndVaultOriginatedTrash() {
        val unloaded: List<MessageMetaEntity>? = null
        assertTrue(unloaded.hasExistingProtectedVaultItems())
        assertFalse(emptyList<MessageMetaEntity>().hasExistingProtectedVaultItems())

        val providerBacked =
            sampleEntity(
                storageState = MessageStorageState.PROVIDER_BACKED,
                originBeforeTrash = null,
            )
        val standardTrash =
            sampleEntity(
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            )
        val nullOriginTrash =
            sampleEntity(
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = null,
            )
        assertFalse(listOf(providerBacked, standardTrash, nullOriginTrash).hasExistingProtectedVaultItems())

        val vaulted =
            sampleEntity(
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
            )
        assertTrue(listOf(vaulted).hasExistingProtectedVaultItems())

        val vaultOriginatedTrash =
            sampleEntity(
                storageState = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
            )
        assertTrue(listOf(standardTrash, vaultOriginatedTrash).hasExistingProtectedVaultItems())
    }

    @Test
    fun daoHasExistingProtectedVaultItems_includesVaultOriginatedRecycleBinItems() =
        runTest {
            assertFalse(dao.hasExistingProtectedVaultItems())

            dao.insertMessageMeta(
                sampleEntity(
                    threadId = 1L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    originBeforeTrash = null,
                ),
            )
            dao.insertMessageMeta(
                sampleEntity(
                    threadId = 2L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                ),
            )
            assertFalse(dao.hasExistingProtectedVaultItems())

            dao.insertMessageMeta(
                sampleEntity(
                    threadId = 3L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.VAULT_OWNED,
                ),
            )
            assertTrue(dao.hasExistingProtectedVaultItems())
        }

    @Test
    fun observeHasProtectedVaultItems_reactsToVaultAndVaultOriginatedTrash() =
        runTest {
            assertFalse(dao.observeHasProtectedVaultItems().first())

            dao.insertMessageMeta(
                sampleEntity(
                    threadId = 20L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                ),
            )
            assertFalse(dao.observeHasProtectedVaultItems().first())

            val vaultId =
                dao.insertMessageMeta(
                    sampleEntity(
                        threadId = 21L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        originBeforeTrash = null,
                    ),
                )
            assertTrue(dao.observeHasProtectedVaultItems().first())

            dao.deleteMessageMetasAndFtsByIds(listOf(vaultId))
            assertFalse(dao.observeHasProtectedVaultItems().first())

            dao.insertMessageMeta(
                sampleEntity(
                    threadId = 22L,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.VAULT_OWNED,
                ),
            )
            assertTrue(dao.observeHasProtectedVaultItems().first())
        }

    private fun sampleEntity(
        threadId: Long = 10L,
        storageState: MessageStorageState,
        originBeforeTrash: MessageStorageState?,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = "+919800011122",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = storageState,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = 1_730_000_000_000L,
            isRead = true,
            displayTitle = "Test Sender",
            previewSummary = "Preview",
            createdAtMillis = 1_730_000_000_000L,
            updatedAtMillis = 1_730_000_000_000L,
        )
}

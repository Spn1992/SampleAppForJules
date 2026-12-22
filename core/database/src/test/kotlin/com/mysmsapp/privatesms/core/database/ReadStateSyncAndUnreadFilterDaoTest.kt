package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ReadStateSyncAndUnreadFilterDaoTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var vaultTrashDao: VaultTrashDao
    private lateinit var boundedDao: BoundedMessageQueryDao

    private val baseTs = 1_765_500_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultTrashDao = db.vaultTrashDao()
        boundedDao = db.boundedMessageQueryDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `write-through read and unread DAO updates immediately reflect in BoundedMessageQueryDao unreadOnly queries`() =
        runTest {
            val sms1 =
                seedRow(
                    threadId = 10L,
                    address = "+919800000001",
                    protocol = MessageProtocol.SMS,
                    providerId = 101L,
                    isRead = false,
                    body = "Invoice alpha",
                )
            val sms2 =
                seedRow(
                    threadId = 10L,
                    address = "+919800000001",
                    protocol = MessageProtocol.SMS,
                    providerId = 102L,
                    isRead = false,
                    body = "Invoice beta",
                )
            val mms1 =
                seedRow(
                    threadId = 20L,
                    address = "+919800000002",
                    protocol = MessageProtocol.MMS,
                    providerId = 201L,
                    isRead = true,
                    body = "Invoice gamma",
                )
            val fallbackSms =
                seedRow(
                    threadId = 0L,
                    address = "VK-BANK-S",
                    protocol = MessageProtocol.SMS,
                    providerId = 103L,
                    isRead = false,
                    body = "Invoice delta",
                )

            assertEquals(setOf(sms1, sms2, fallbackSms), queryUnreadIds())
            assertEquals(setOf(sms1, sms2, fallbackSms), searchUnreadFtsIds("Invoice"))
            assertEquals(setOf(101L, 102L, 103L), vaultTrashDao.getProviderBackedUnreadProviderIds(MessageProtocol.SMS).toSet())
            assertTrue(vaultTrashDao.getProviderBackedUnreadProviderIds(MessageProtocol.MMS).isEmpty())

            // Mark thread 10 and fallback address VK-BANK-S as read -> unreadOnly immediately excludes them
            assertEquals(2, vaultTrashDao.markProviderBackedThreadsAsRead(listOf(10L), baseTs + 100L))
            assertEquals(1, vaultTrashDao.markProviderBackedAddressesAsRead(listOf("vk-bank-s"), baseTs + 100L))
            assertTrue(queryUnreadIds().isEmpty())
            assertTrue(searchUnreadFtsIds("Invoice").isEmpty())
            assertTrue(vaultTrashDao.getProviderBackedUnreadProviderIds(MessageProtocol.SMS).isEmpty())

            // Mark exact SMS 102 and MMS 201 unread -> unreadOnly immediately includes only those exact rows
            assertEquals(
                1,
                vaultTrashDao.updateProviderBackedReadStateByProviderIds(
                    protocol = MessageProtocol.SMS,
                    providerMessageIds = listOf(102L),
                    isRead = false,
                    updatedAtMillis = baseTs + 200L,
                ),
            )
            assertEquals(
                1,
                vaultTrashDao.updateProviderBackedReadStateByProviderIds(
                    protocol = MessageProtocol.MMS,
                    providerMessageIds = listOf(201L),
                    isRead = false,
                    updatedAtMillis = baseTs + 200L,
                ),
            )
            assertEquals(setOf(sms2, mms1), queryUnreadIds())
            assertEquals(setOf(sms2, mms1), searchUnreadFtsIds("Invoice"))
            assertEquals(
                setOf(sms2, mms1),
                boundedDao.queryProviderBackedFilteredWithBodyPage(unreadOnly = true, limit = 50).map { it.meta.messageMetaId }.toSet(),
            )
            assertEquals(
                setOf(sms2, mms1),
                boundedDao
                    .searchProviderBackedFtsWithBodyPage(ftsQuery = "Invoice", unreadOnly = true, limit = 50)
                    .map { it.meta.messageMetaId }
                    .toSet(),
            )
        }

    @Test
    fun `read-state DAO queries and updates never modify or expose VAULT_OWNED or TRASH_OWNED rows`() =
        runTest {
            val providerId =
                seedRow(
                    threadId = 30L,
                    address = "+919800000030",
                    protocol = MessageProtocol.SMS,
                    providerId = 301L,
                    isRead = false,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                )
            val vaultedId =
                seedRow(
                    threadId = 30L,
                    address = "+919800000030",
                    protocol = MessageProtocol.SMS,
                    providerId = 302L,
                    isRead = false,
                    storageState = MessageStorageState.VAULT_OWNED,
                )
            val trashedId =
                seedRow(
                    threadId = 30L,
                    address = "+919800000030",
                    protocol = MessageProtocol.SMS,
                    providerId = 303L,
                    isRead = true,
                    storageState = MessageStorageState.TRASH_OWNED,
                )

            assertEquals(listOf(301L), vaultTrashDao.getProviderBackedUnreadProviderIds(MessageProtocol.SMS))

            vaultTrashDao.markProviderBackedThreadsAsRead(listOf(30L), baseTs + 10L)
            vaultTrashDao.markProviderBackedAddressesAsRead(listOf("+919800000030"), baseTs + 20L)
            vaultTrashDao.updateProviderBackedReadStateByProviderIds(
                protocol = MessageProtocol.SMS,
                providerMessageIds = listOf(302L, 303L),
                isRead = false,
                updatedAtMillis = baseTs + 30L,
            )

            assertTrue(vaultTrashDao.getMessageMetaById(providerId)!!.isRead)
            assertFalse(vaultTrashDao.getMessageMetaById(vaultedId)!!.isRead)
            assertTrue(vaultTrashDao.getMessageMetaById(trashedId)!!.isRead)
        }

    private suspend fun queryUnreadIds(): Set<Long> =
        boundedDao
            .queryProviderBackedFilteredPage(unreadOnly = true, limit = 50)
            .map { it.messageMetaId }
            .toSet()

    private suspend fun searchUnreadFtsIds(ftsQuery: String): Set<Long> =
        boundedDao
            .searchProviderBackedFtsPage(ftsQuery = ftsQuery, unreadOnly = true, limit = 50)
            .map { it.messageMetaId }
            .toSet()

    @Suppress("LongParameterList")
    private suspend fun seedRow(
        threadId: Long,
        address: String,
        protocol: MessageProtocol,
        providerId: Long,
        isRead: Boolean,
        body: String = "Test body",
        storageState: MessageStorageState = MessageStorageState.PROVIDER_BACKED,
    ): Long {
        val metaId =
            vaultTrashDao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = protocol,
                    providerMessageId = providerId,
                    storageState = storageState,
                    timestampMillis = baseTs + providerId,
                    isRead = isRead,
                    displayTitle = address,
                    previewSummary = body,
                    createdAtMillis = baseTs,
                    updatedAtMillis = baseTs,
                ),
            )
        if (storageState == MessageStorageState.PROVIDER_BACKED) {
            vaultTrashDao.upsertFtsEntry(
                MessageSearchFtsEntity(
                    rowId = metaId,
                    senderAddress = address,
                    displayTitle = address,
                    searchableBody = body,
                ),
            )
        }
        return metaId
    }
}

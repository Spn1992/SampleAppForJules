package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrashedThreadAddressProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VaultTrashDraftFilterInboxSorterTest {
    private lateinit var app: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `collectDraftSmsMessages filters vaulted and trashed thread IDs and normalized addresses in one DAO pass`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(VaultTrashDraftSmsProvider::class.java, "sms")
            val now = 1_765_100_000_000L
            val realDao = db.vaultTrashDao()
            seedVaultAndTrashFixtures(realDao, now)
            seedDraftProviderFixtures(smsProvider, now)

            val countingDao = DraftFilterCountingVaultTrashDao(realDao)
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = EmptyContactsResolver,
                    vaultTrashDao = countingDao,
                )

            val threads = loader.loadThreadsReadOnly()
            val drafts = loader.draftsByThreadKey.value

            assertEquals(setOf("thread:50", "thread:60"), threads.map { it.threadKey }.toSet())
            assertEquals(setOf("thread:60"), drafts.keys)
            assertEquals("Public draft", drafts["thread:60"]?.draftBody)
            assertFalse(threads.any { it.threadId in setOf(10L, 11L, 20L, 30L) })

            // DAO must be queried once per pass, NOT once per cursor row (6 draft rows present).
            assertEquals(1, countingDao.vaultThreadIdsCalls.get())
            assertEquals(1, countingDao.vaultAddressesCalls.get())
            assertEquals(1, countingDao.vaultedRulesCalls.get())
            assertEquals(1, countingDao.trashedThreadsCalls.get())
        }

    @Test
    fun `collectDraftSmsMessages remains compatible when vaultTrashDao is omitted`() =
        runTest {
            val smsProvider = Robolectric.setupContentProvider(VaultTrashDraftSmsProvider::class.java, "sms")
            val now = 1_765_200_000_000L
            smsProvider.addRow(
                VaultTrashDraftSmsProvider.Row(
                    id = 1L,
                    threadId = 70L,
                    address = "+919800007070",
                    body = "Normal message",
                    date = now - 2_000L,
                    read = 1,
                    type = Telephony.Sms.MESSAGE_TYPE_INBOX,
                ),
            )
            smsProvider.addRow(
                VaultTrashDraftSmsProvider.Row(
                    id = 2L,
                    threadId = 71L,
                    address = "+919800007071",
                    body = "Draft without DAO",
                    date = now - 1_000L,
                    read = 1,
                    type = Telephony.Sms.MESSAGE_TYPE_DRAFT,
                ),
            )

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = authorizedGuard(),
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = EmptyContactsResolver,
                )

            val threads = loader.loadThreadsReadOnly()
            assertTrue(threads.any { it.threadKey == "thread:71" })
            assertEquals("Draft without DAO", loader.draftsByThreadKey.value["thread:71"]?.draftBody)
        }

    private suspend fun seedVaultAndTrashFixtures(
        dao: VaultTrashDao,
        now: Long,
    ) {
        dao.insertMessageMeta(
            MessageMetaEntity(
                protocol = MessageProtocol.SMS,
                providerMessageId = 1001L,
                threadId = 10L,
                address = "+919800001010",
                timestampMillis = now - 60_000L,
                isRead = true,
                displayTitle = "+919800001010",
                previewSummary = "Vaulted message",
                storageState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = now - 60_000L,
                updatedAtMillis = now - 60_000L,
            ),
        )
        dao.insertMessageMeta(
            MessageMetaEntity(
                protocol = MessageProtocol.SMS,
                providerMessageId = 1002L,
                threadId = 20L,
                address = "+919800002020",
                timestampMillis = now - 50_000L,
                isRead = true,
                displayTitle = "+919800002020",
                previewSummary = "Trashed message",
                storageState = MessageStorageState.TRASH_OWNED,
                createdAtMillis = now - 50_000L,
                updatedAtMillis = now - 50_000L,
            ),
        )
        dao.upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 30L,
                normalizedAddressKey = "+919800003030",
                lockedAtMillis = now - 40_000L,
            ),
        )
    }

    private fun seedDraftProviderFixtures(
        smsProvider: VaultTrashDraftSmsProvider,
        now: Long,
    ) {
        listOf(
            VaultTrashDraftSmsProvider.Row(
                1L,
                50L,
                "+919800005050",
                "Active inbox message",
                now - 10_000L,
                1,
                Telephony.Sms.MESSAGE_TYPE_INBOX,
            ),
            VaultTrashDraftSmsProvider.Row(
                2L,
                10L,
                "+919800009999",
                "Vaulted thread draft",
                now - 5_000L,
                1,
                Telephony.Sms.MESSAGE_TYPE_DRAFT,
            ),
            VaultTrashDraftSmsProvider.Row(
                3L,
                11L,
                "+91 98000-01010",
                "Vaulted address draft",
                now - 4_000L,
                1,
                Telephony.Sms.MESSAGE_TYPE_DRAFT,
            ),
            VaultTrashDraftSmsProvider.Row(
                4L,
                20L,
                "+919800008888",
                "Trashed thread draft",
                now - 3_000L,
                1,
                Telephony.Sms.MESSAGE_TYPE_DRAFT,
            ),
            VaultTrashDraftSmsProvider.Row(
                5L,
                0L,
                "+91 98000 02020",
                "Trashed address draft",
                now - 2_000L,
                1,
                Telephony.Sms.MESSAGE_TYPE_DRAFT,
            ),
            VaultTrashDraftSmsProvider.Row(
                6L,
                30L,
                "+919800003030",
                "Vaulted rule draft",
                now - 1_500L,
                1,
                Telephony.Sms.MESSAGE_TYPE_DRAFT,
            ),
            VaultTrashDraftSmsProvider.Row(7L, 60L, "+919800006060", "Public draft", now - 1_000L, 1, Telephony.Sms.MESSAGE_TYPE_DRAFT),
        ).forEach(smsProvider::addRow)
    }

    private fun authorizedGuard(): TelephonyAccessGuard {
        val onboarding =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = app.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboarding, roleController)
    }
}

private class DraftFilterCountingVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    val vaultThreadIdsCalls = AtomicInteger(0)
    val vaultAddressesCalls = AtomicInteger(0)
    val vaultedRulesCalls = AtomicInteger(0)
    val trashedThreadsCalls = AtomicInteger(0)

    override suspend fun getDistinctVaultOwnedThreadIds(): List<Long> {
        vaultThreadIdsCalls.incrementAndGet()
        return delegate.getDistinctVaultOwnedThreadIds()
    }

    override suspend fun getDistinctVaultedAddresses(): List<String> {
        vaultAddressesCalls.incrementAndGet()
        return delegate.getDistinctVaultedAddresses()
    }

    override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
        vaultedRulesCalls.incrementAndGet()
        return delegate.getAllVaultedThreads()
    }

    override suspend fun getDistinctTrashedThreadAddresses(): List<TrashedThreadAddressProjection> {
        trashedThreadsCalls.incrementAndGet()
        return delegate.getDistinctTrashedThreadAddresses()
    }
}

class VaultTrashDraftSmsProvider : ContentProvider() {
    data class Row(
        val id: Long,
        val threadId: Long,
        val address: String,
        val body: String,
        val date: Long,
        val read: Int,
        val type: Int,
    )

    private val rows = mutableListOf<Row>()

    fun addRow(row: Row) {
        rows += row
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols = projection ?: DEFAULT_COLUMNS
        val hasUnread = selection?.contains("${Telephony.Sms.READ} = 0") == true
        val hasDraft = selection?.contains("${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_DRAFT}") == true
        val filtered = rows.filter { matchesSelection(it, hasUnread, hasDraft) }
        val cursor = MatrixCursor(cols)
        for (row in filtered) {
            cursor.addRow(cols.map { columnValue(row, it) })
        }
        return cursor
    }

    private fun matchesSelection(
        row: Row,
        hasUnread: Boolean,
        hasDraft: Boolean,
    ): Boolean =
        when {
            hasUnread && hasDraft -> row.read == 0 || row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT
            hasDraft -> row.type == Telephony.Sms.MESSAGE_TYPE_DRAFT
            else -> row.type != Telephony.Sms.MESSAGE_TYPE_DRAFT
        }

    private fun columnValue(
        row: Row,
        column: String,
    ): Any? =
        when (column) {
            Telephony.Sms._ID -> row.id
            Telephony.Sms.THREAD_ID -> row.threadId
            Telephony.Sms.ADDRESS -> row.address
            Telephony.Sms.BODY -> row.body
            Telephony.Sms.DATE, Telephony.Sms.DATE_SENT -> row.date
            Telephony.Sms.READ -> row.read
            Telephony.Sms.TYPE -> row.type
            Telephony.Sms.SUBSCRIPTION_ID -> -1
            else -> null
        }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        val DEFAULT_COLUMNS =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
                Telephony.Sms.READ,
                Telephony.Sms.TYPE,
                Telephony.Sms.SUBSCRIPTION_ID,
            )
    }
}

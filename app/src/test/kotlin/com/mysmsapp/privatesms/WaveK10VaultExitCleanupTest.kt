package com.mysmsapp.privatesms

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.feature.inbox.InboxMessagesRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveK10VaultExitCleanupTest {
    @Test
    fun `cleanupOrphanedVaultedThreadRules avoids getMessagesByState while keeping active rules and removing stale ones`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val baseDao = db.vaultTrashDao()
                val getByStateCalls = AtomicInteger(0)
                val spyDao =
                    object : VaultTrashDao by baseDao {
                        override suspend fun getMessagesByState(state: MessageStorageState): List<MessageMetaEntity> {
                            getByStateCalls.incrementAndGet()
                            return baseDao.getMessagesByState(state)
                        }
                    }
                val repo = InboxMessagesRepository(spyDao)

                baseDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 100L,
                        normalizedAddressKey = "+15551112222",
                        lockedAtMillis = 1_000L,
                    ),
                )
                baseDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 100L,
                        address = "+1 555-111-2222",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_000L,
                        isRead = true,
                        displayTitle = "Vault Sender",
                        previewSummary = "Still vaulted",
                        createdAtMillis = 1_000L,
                        updatedAtMillis = 1_000L,
                    ),
                )
                baseDao.upsertVaultedThread(
                    VaultedThreadEntity(
                        threadId = 200L,
                        normalizedAddressKey = "+15559998888",
                        lockedAtMillis = 1_000L,
                    ),
                )

                val cleaned = cleanupOrphanedVaultedThreadRules(vaultTrashDao = spyDao, inboxMessagesRepository = repo)
                assertEquals(1, cleaned)
                assertEquals(0, getByStateCalls.get())
                assertEquals(listOf(100L), baseDao.getAllVaultedThreads().map { it.threadId })
            } finally {
                db.close()
            }
        }
}

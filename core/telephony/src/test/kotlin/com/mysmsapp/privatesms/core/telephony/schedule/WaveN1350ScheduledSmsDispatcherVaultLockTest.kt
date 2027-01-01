package com.mysmsapp.privatesms.core.telephony.schedule

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1350ScheduledSmsDispatcherVaultLockTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var vaultAuth: VaultAuthSessionManager
    private lateinit var dispatcher: ScheduledSmsRadioDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Application>()
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        dbFile = File(context.cacheDir, "wave_n1350_dispatcher_${UUID.randomUUID()}.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        dispatcher = buildDispatcher()
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Test
    fun updateScheduledMessage_rejectsVaultedMessageWhileLockedWithoutModifyingLedger() =
        runTest {
            val now = 1_750_000_000_000L
            val originalTime = now + 3_600_000L
            val vaultedUuid = "11111111-1111-4111-8111-111111111111"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            dispatcher.scheduleMessage(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipientAddress = "+15550100123",
                recipientDisplayName = "Secret",
                bodyText = "Original vaulted body",
                scheduledForEpochMillis = originalTime,
                nowEpochMillis = now,
            )

            val result =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = vaultedUuid,
                    scheduledForEpochMillis = now + 7_200_000L,
                    bodyText = "Tampered while locked",
                    nowEpochMillis = now + 1_000L,
                )

            assertNull(result)
            val stored = database.scheduledMessageLedgerDao().getWithParts(vaultedUuid)
            assertEquals("Original vaulted body", stored?.message?.bodyText)
            assertEquals(originalTime, stored?.message?.scheduledForEpochMillis)
        }

    @Test
    fun updateScheduledMessage_allowsNonVaultedMessageWhileVaultLocked() =
        runTest {
            val now = 1_750_000_000_000L
            val updatedTime = now + 7_200_000L
            val publicUuid = "22222222-2222-4222-8222-222222222222"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            dispatcher.scheduleMessage(
                scheduleUuid = publicUuid,
                conversationId = 99L,
                recipientAddress = "+15550199999",
                recipientDisplayName = "Public",
                bodyText = "Original public body",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )

            val result =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = publicUuid,
                    scheduledForEpochMillis = updatedTime,
                    bodyText = "Updated public body",
                    nowEpochMillis = now + 1_000L,
                )

            assertNotNull(result)
            val stored = database.scheduledMessageLedgerDao().getWithParts(publicUuid)
            assertEquals("Updated public body", stored?.message?.bodyText)
            assertEquals(updatedTime, stored?.message?.scheduledForEpochMillis)
        }

    @Test
    fun updateScheduledMessage_allowsVaultedMessageWhileVaultUnlockedAndSuppressesDirectBoot() =
        runTest {
            val now = 1_750_000_000_000L
            val updatedTime = now + 7_200_000L
            val vaultedUuid = "33333333-3333-4333-8333-333333333333"
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 42L, normalizedAddressKey = "+15550100123", lockedAtMillis = now),
            )
            dispatcher.scheduleMessage(
                scheduleUuid = vaultedUuid,
                conversationId = 42L,
                recipientAddress = "+15550100123",
                recipientDisplayName = "Secret",
                bodyText = "Original vaulted body",
                scheduledForEpochMillis = now + 3_600_000L,
                nowEpochMillis = now,
            )
            vaultAuth.unlockVaultWithBiometricSuccess()

            val result =
                dispatcher.updateScheduledMessage(
                    scheduleUuid = vaultedUuid,
                    scheduledForEpochMillis = updatedTime,
                    bodyText = "Updated while unlocked",
                    nowEpochMillis = now + 1_000L,
                )

            assertNotNull(result)
            val stored = database.scheduledMessageLedgerDao().getWithParts(vaultedUuid)
            assertEquals("Updated while unlocked", stored?.message?.bodyText)
            assertEquals(updatedTime, stored?.message?.scheduledForEpochMillis)
            assertTrue(directBootIndexStore.readEntries().isEmpty())
        }

    private fun buildDispatcher(): ScheduledSmsRadioDispatcher {
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val notificationHelper = ScheduleNotificationHelper(context)
        lateinit var coordinator: DirectBootScheduleCoordinator
        val created =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport = createNoOpTransport(),
                providerStore = TelephonySmsProviderStore(context, createNoOpInboxSorter()),
                smsRoleController = createGrantedRoleController(),
                coordinatorProvider = Provider { coordinator },
                ioDispatcher = Dispatchers.Unconfined,
                vaultTrashDaoProvider = Provider { database.vaultTrashDao() },
                vaultAuthSessionManager = vaultAuth,
            )
        coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { created },
                ioDispatcher = Dispatchers.Unconfined,
            )
        return created
    }

    private fun createGrantedRoleController(): SmsRoleController =
        object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

            override fun isSmsRoleAvailable(): Boolean = true

            override fun isSmsRoleHeld(): Boolean = true

            override fun isNotificationsPermissionGranted(): Boolean = true

            override fun createRequestSmsRoleIntent(): Intent = Intent()

            override fun createAppInfoSettingsIntent(): Intent = Intent()
        }

    private fun createNoOpInboxSorter(): BackgroundInboxSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }

    private fun createNoOpTransport(): SmsRadioTransport =
        object : SmsRadioTransport {
            override fun sendSinglePart(
                subId: Int?,
                recipientAddress: String,
                text: String,
                sentIntent: PendingIntent,
            ) = Unit

            override fun sendMultipart(
                subId: Int?,
                recipientAddress: String,
                parts: List<String>,
                sentIntents: List<PendingIntent>,
            ) = Unit
        }
}

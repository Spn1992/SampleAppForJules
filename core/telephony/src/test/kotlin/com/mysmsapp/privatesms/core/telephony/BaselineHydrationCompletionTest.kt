package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BaselineHydrationCompletionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `watermark stores require explicit baseline hydration completion and clear on reset`() {
        val inMemory = InMemoryTelephonySyncWatermarkStore()
        assertFalse(inMemory.hasCompletedBaselineHydration())
        inMemory.setLastSmsId(42L)
        assertFalse(inMemory.hasCompletedBaselineHydration())
        inMemory.setLastMmsId(17L)
        assertFalse(inMemory.hasCompletedBaselineHydration())
        inMemory.markBaselineHydrationCompleted()
        assertTrue(inMemory.hasCompletedBaselineHydration())
        inMemory.reset()
        assertFalse(inMemory.hasCompletedBaselineHydration())

        val prefsStore = SharedPreferencesTelephonySyncWatermarkStore(context).also { it.reset() }
        assertFalse(prefsStore.hasCompletedBaselineHydration())
        prefsStore.setLastSmsId(100L)
        assertFalse(prefsStore.hasCompletedBaselineHydration())
        prefsStore.markBaselineHydrationCompleted()
        assertTrue(SharedPreferencesTelephonySyncWatermarkStore(context).hasCompletedBaselineHydration())
        prefsStore.reset()
        assertFalse(SharedPreferencesTelephonySyncWatermarkStore(context).hasCompletedBaselineHydration())

        val reconcilerStore = SharedPreferencesReconcilerWatermarkStore(context).also { it.reset() }
        assertFalse(reconcilerStore.hasCompletedBaselineHydration())
        reconcilerStore.setLastSmsId(200L)
        assertFalse(reconcilerStore.hasCompletedBaselineHydration())
        reconcilerStore.setLastMmsId(10L)
        assertFalse(reconcilerStore.hasCompletedBaselineHydration())
        reconcilerStore.markBaselineHydrationCompleted()
        assertTrue(SharedPreferencesReconcilerWatermarkStore(context).hasCompletedBaselineHydration())
        reconcilerStore.reset()
        assertFalse(SharedPreferencesReconcilerWatermarkStore(context).hasCompletedBaselineHydration())
    }

    @Test
    fun `TelephonySyncReconciler marks baseline completed after SMS and empty MMS pass but not on MMS error`() =
        runTest {
            val baseProvider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms"))
            baseProvider.seedSms(address = "+15550001111", body = "Hello SMS-only device")
            val gateway = FailingMmsDeltaGateway(baseProvider)
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
            val stateMachine =
                VaultTrashStateMachine(
                    dao = database.vaultTrashDao(),
                    providerGateway = gateway,
                    attachmentCrypto = crypto,
                    clockMillis = { 1_765_000_000_000L },
                )

            // 1. Failing MMS pass must NOT mark baseline hydration complete
            val failingWatermark = InMemoryTelephonySyncWatermarkStore()
            gateway.failMmsDelta = true
            val failingReconciler =
                TelephonySyncReconciler(
                    dao = database.vaultTrashDao(),
                    providerGateway = gateway,
                    stateMachine = stateMachine,
                    clockMillis = { 1_765_000_000_000L },
                    collectionWatermarkStore = failingWatermark,
                )
            runCatching { failingReconciler.reconcileWithProvider(triggeredUri = null) }
            assertFalse(failingWatermark.hasCompletedBaselineHydration())

            // 2. Full SMS + empty MMS pass marks baseline hydration complete
            val okWatermark = InMemoryTelephonySyncWatermarkStore()
            gateway.failMmsDelta = false
            val okReconciler =
                TelephonySyncReconciler(
                    dao = database.vaultTrashDao(),
                    providerGateway = gateway,
                    stateMachine = stateMachine,
                    clockMillis = { 1_765_000_000_000L },
                    collectionWatermarkStore = okWatermark,
                )
            okReconciler.reconcileWithProvider(triggeredUri = null)
            assertTrue(okWatermark.hasCompletedBaselineHydration())
            assertTrue(okWatermark.getLastSmsId() > 0L)
        }

    @Test
    fun `ContentResolverTelephonyInboxThreadLoader marks baseline completed after SMS and MMS passes and stays false on MMS error`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val smsProvider = Robolectric.setupContentProvider(SingleRowSmsProvider::class.java, "sms")
            val mmsProvider = Robolectric.setupContentProvider(ControllableMmsProvider::class.java, "mms")
            smsProvider.hasRow = true

            val accessGuard = createAuthorizedGuard()

            // 1. MMS query throws SecurityException after SMS watermark advances -> baseline remains incomplete
            mmsProvider.throwSecurityException = true
            val partialWatermarks = InMemoryTelephonySyncWatermarkStore()
            val failingLoader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = accessGuard,
                    watermarkStore = partialWatermarks,
                    ioDispatcher = dispatcher,
                )
            failingLoader.loadThreadsReadOnly()
            assertTrue(partialWatermarks.getLastSmsId() > 0L)
            assertFalse(partialWatermarks.hasCompletedBaselineHydration())

            // 2. SMS pass + empty MMS pass finish without error -> baseline marked complete
            mmsProvider.throwSecurityException = false
            val completedWatermarks = InMemoryTelephonySyncWatermarkStore()
            val okLoader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = context,
                    accessGuard = accessGuard,
                    watermarkStore = completedWatermarks,
                    ioDispatcher = dispatcher,
                )
            okLoader.loadThreadsReadOnly()
            assertTrue(completedWatermarks.getLastSmsId() > 0L)
            assertTrue(completedWatermarks.hasCompletedBaselineHydration())
        }

    private fun createAuthorizedGuard(): TelephonyAccessGuard {
        val onboardingStore =
            object : OnboardingStateStore {
                override val completionState: StateFlow<OnboardingCompletionState> =
                    MutableStateFlow(OnboardingCompletionState.Completed)

                override suspend fun markOnboardingCompleted() = Unit

                override suspend fun resetOnboarding() = Unit
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return TelephonyAccessGuard(onboardingStore, roleController)
    }

    private class FailingMmsDeltaGateway(
        private val delegate: TelephonyProviderGateway,
    ) : TelephonyProviderGateway by delegate {
        var failMmsDelta: Boolean = false

        override fun queryMmsSyncDelta(
            afterProviderId: Long,
            limit: Int,
        ): ProviderSyncDelta {
            if (failMmsDelta) {
                throw SecurityException("Simulated MMS read failure")
            }
            return delegate.queryMmsSyncDelta(afterProviderId, limit)
        }
    }

    class SingleRowSmsProvider : ContentProvider() {
        var hasRow: Boolean = true

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection?.map { it }?.toTypedArray() ?: arrayOf(Telephony.Sms._ID)
            val cursor = MatrixCursor(cols)
            val afterId = selectionArgs?.firstOrNull()?.toLongOrNull() ?: 0L
            if (hasRow && 10L > afterId) {
                cursor.addRow(cols.map(::readSmsColumn))
            }
            return cursor
        }

        private fun readSmsColumn(col: String): Any? =
            when (col) {
                Telephony.Sms._ID -> 10L
                Telephony.Sms.THREAD_ID -> 42L
                Telephony.Sms.ADDRESS -> "+15550001111"
                Telephony.Sms.BODY -> "Hello SMS-only"
                Telephony.Sms.DATE -> 1_765_000_010_000L
                Telephony.Sms.DATE_SENT -> 1_765_000_010_000L
                Telephony.Sms.READ -> 1
                Telephony.Sms.TYPE -> Telephony.Sms.MESSAGE_TYPE_INBOX
                Telephony.Sms.SUBSCRIPTION_ID -> 1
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
    }

    class ControllableMmsProvider : ContentProvider() {
        var throwSecurityException: Boolean = false

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            if (throwSecurityException) {
                throw SecurityException("Simulated MMS permission failure")
            }
            val cols = projection?.map { it }?.toTypedArray() ?: arrayOf("_id")
            return MatrixCursor(cols)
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
    }
}

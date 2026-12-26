package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class VibrationPatternBackupRoundTripTest {
    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var restoreDb: PrivateSmsDatabase

    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb = PrivateSmsDatabase.buildInMemoryForTest(application)
        restoreDb = PrivateSmsDatabase.buildInMemoryForTest(application)
    }

    @After
    fun tearDown() {
        sourceDb.close()
        restoreDb.close()
    }

    @Test
    fun `legacy backup payload without vibrationPattern deserializes as null and restores to DEFAULT`() =
        runBlocking {
            val legacyJson =
                """
                {
                  "threadKey": "sender:+919820100401",
                  "alertLevel": "DEFAULT",
                  "isMuted": false,
                  "updatedAtEpochMillis": 1796400000000
                }
                """.trimIndent()
            val decoded = json.decodeFromString<ConversationNotificationPreferenceBackupRecord>(legacyJson)
            assertNull(decoded.vibrationPattern)

            val store = createRestoreStore(restoreDb)
            val restoredCount =
                store.restoreConversationNotificationPreferencesBatch(
                    preferences = listOf(decoded),
                    resolveThreadIdByNormalizedAddress = { null },
                )
            assertEquals(1, restoredCount)
            val entity = restoreDb.conversationNotificationPreferenceDao().getByThreadKey("sender:+919820100401")
            assertNotNull(entity)
            assertNull(entity?.vibrationPattern)
            assertEquals(ConversationVibrationPattern.DEFAULT, entity?.resolvedVibrationPattern())
        }

    @Test
    @Suppress("LongMethod")
    fun `backup export and restore round-trips vibrationPattern values cleanly`() =
        runBlocking {
            val dao = sourceDb.conversationNotificationPreferenceDao()
            dao.upsertAll(
                listOf(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "sender:+919820100710",
                        alertLevel = ConversationAlertLevel.DEFAULT.name,
                        vibrationPattern = ConversationVibrationPattern.SHORT.name,
                        updatedAtEpochMillis = 1_796_400_001_000L,
                    ),
                    ConversationNotificationPreferenceEntity(
                        threadKey = "sender:+919820100711",
                        alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                        vibrationPattern = ConversationVibrationPattern.LONG.name,
                        updatedAtEpochMillis = 1_796_400_002_000L,
                    ),
                    ConversationNotificationPreferenceEntity(
                        threadKey = "sender:+919820100712",
                        alertLevel = ConversationAlertLevel.DEFAULT.name,
                        vibrationPattern = ConversationVibrationPattern.OFF.name,
                        updatedAtEpochMillis = 1_796_400_003_000L,
                    ),
                ),
            )

            val exportedRecords =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 1_796_400_010_000L,
                ).use { dataSource ->
                    dataSource.conversationNotificationPreferences().toList()
                }
            assertEquals(3, exportedRecords.size)
            val exportedByKey = exportedRecords.associateBy { it.threadKey }
            assertEquals("SHORT", exportedByKey.getValue("sender:+919820100710").vibrationPattern)
            assertEquals("LONG", exportedByKey.getValue("sender:+919820100711").vibrationPattern)
            assertEquals("OFF", exportedByKey.getValue("sender:+919820100712").vibrationPattern)

            val store = createRestoreStore(restoreDb)
            val restoredCount =
                store.restoreConversationNotificationPreferencesBatch(
                    preferences = exportedRecords,
                    resolveThreadIdByNormalizedAddress = { null },
                )
            assertEquals(3, restoredCount)

            val restoredDao = restoreDb.conversationNotificationPreferenceDao()
            assertEquals(
                ConversationVibrationPattern.SHORT,
                restoredDao.getByThreadKey("sender:+919820100710")?.resolvedVibrationPattern(),
            )
            assertEquals(
                ConversationVibrationPattern.LONG,
                restoredDao.getByThreadKey("sender:+919820100711")?.resolvedVibrationPattern(),
            )
            assertEquals(
                ConversationVibrationPattern.OFF,
                restoredDao.getByThreadKey("sender:+919820100712")?.resolvedVibrationPattern(),
            )
        }

    @Test
    fun `restoreConversationNotificationPreferencesBatch clears stale customChannelId while preserving overrides`() =
        runBlocking {
            val recordWithStaleChannel =
                ConversationNotificationPreferenceBackupRecord(
                    threadKey = "sender:+919820100715",
                    alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                    isMuted = false,
                    bypassDnd = true,
                    customChannelId = "thread_custom_deadbeef01234567_silent",
                    updatedAtEpochMillis = 1_796_400_020_000L,
                    vibrationPattern = ConversationVibrationPattern.SHORT.name,
                )
            val store = createRestoreStore(restoreDb)
            val restoredCount =
                store.restoreConversationNotificationPreferencesBatch(
                    preferences = listOf(recordWithStaleChannel),
                    resolveThreadIdByNormalizedAddress = { null },
                )
            assertEquals(1, restoredCount)

            val restored = restoreDb.conversationNotificationPreferenceDao().getByThreadKey("sender:+919820100715")
            assertNotNull(restored)
            assertNull(restored?.customChannelId)
            assertEquals(ConversationAlertLevel.HIGH_PRIORITY.name, restored?.alertLevel)
            assertEquals(ConversationVibrationPattern.SHORT, restored?.resolvedVibrationPattern())
        }

    private fun createRestoreStore(db: PrivateSmsDatabase): PersistentSmsRestoreStore {
        val dispatcherProvider =
            object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Unconfined
                override val io: CoroutineDispatcher = Dispatchers.Unconfined
                override val default: CoroutineDispatcher = Dispatchers.Unconfined
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        return PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { db },
            smsRoleController = roleController,
            logger = PrivacySafeLogger(),
            dispatcherProvider = dispatcherProvider,
        )
    }
}

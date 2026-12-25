package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN635CustomFolderBackupRoundTripTest {
    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var restoreDb: PrivateSmsDatabase

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }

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
    fun `streaming backup export and persistent restore preserve folder icons, colors, and sort order`() =
        runTest {
            sourceDb.customFolderDao().upsertFoldersInTransaction(
                listOf(
                    CustomFolderEntity(
                        folderId = "f-vip",
                        displayName = "VIP",
                        normalizedName = "vip",
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 2_000L,
                        iconKey = "star",
                        accentColorKey = "amber",
                        sortOrder = 0,
                    ),
                    CustomFolderEntity(
                        folderId = "f-bills",
                        displayName = "Bills",
                        normalizedName = "bills",
                        createdAtEpochMillis = 1_000L,
                        updatedAtEpochMillis = 2_000L,
                        iconKey = "receipt",
                        accentColorKey = "teal",
                        sortOrder = 1,
                    ),
                ),
            )

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = 3_000L,
                )
            val exported = dataSource.customFolders().toList()
            assertEquals(2, exported.size)
            assertEquals("VIP", exported[0].displayName)
            assertEquals("star", exported[0].iconKey)
            assertEquals("amber", exported[0].accentColorKey)
            assertEquals(0, exported[0].sortOrder)
            assertEquals("Bills", exported[1].displayName)
            assertEquals("receipt", exported[1].iconKey)
            assertEquals("teal", exported[1].accentColorKey)
            assertEquals(1, exported[1].sortOrder)

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { restoreDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = immediateDispatchers,
                )
            val restoredCount = restoreStore.restoreCustomFoldersBatch(exported)
            assertEquals(2, restoredCount)

            val restoredFolders = restoreDb.customFolderDao().getAllFolders()
            assertEquals(listOf("VIP", "Bills"), restoredFolders.map { it.displayName })
            assertEquals(listOf("star", "receipt"), restoredFolders.map { it.iconKey })
            assertEquals(listOf("amber", "teal"), restoredFolders.map { it.accentColorKey })
            assertEquals(listOf(0, 1), restoredFolders.map { it.sortOrder })
        }

    @Test
    fun `legacy backup without icon, color, or sortOrder defaults cleanly and unknown keys fall back safely`() =
        runTest {
            val json = Json { ignoreUnknownKeys = true }
            val legacyJson =
                """
                {
                  "folderId": "f-legacy",
                  "displayName": "Legacy",
                  "normalizedName": "legacy",
                  "createdAtEpochMillis": 1000,
                  "updatedAtEpochMillis": 1500
                }
                """.trimIndent()
            val legacyRecord = json.decodeFromString(CustomFolderBackupRecord.serializer(), legacyJson)
            assertNull(legacyRecord.iconKey)
            assertNull(legacyRecord.accentColorKey)
            assertEquals(0, legacyRecord.sortOrder)

            val futureRecord =
                CustomFolderBackupRecord(
                    folderId = "f-future",
                    displayName = "Future",
                    normalizedName = "future",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 2_000L,
                    iconKey = "unknown_future_icon_v99",
                    accentColorKey = "unknown_future_color_v99",
                    sortOrder = 1,
                )

            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { restoreDb },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = PrivacySafeLogger(),
                    dispatcherProvider = immediateDispatchers,
                )
            restoreStore.restoreCustomFoldersBatch(listOf(legacyRecord, futureRecord))

            val restored = restoreDb.customFolderDao().getAllFolders()
            assertEquals(listOf("Legacy", "Future"), restored.map { it.displayName })
            assertNull(CustomFolderPalette.resolveIcon(restored[1].iconKey))
            assertNull(CustomFolderPalette.resolveAccentColor(restored[1].accentColorKey))
        }
}

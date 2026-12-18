package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveC3SettingsAndErasureTest {
    @Test
    fun `group MMS default preference defaults to GROUP_MMS and toggles cleanly to MASS_SMS`() =
        runTest {
            val dao = InMemoryWaveC3MetadataDao()
            val store = MmsAutoDownloadPreferencesStore(dao)

            val initial = store.observePreferences().first()
            assertTrue(initial.groupMmsDefaultEnabled)
            assertEquals(MmsAutoDownloadPreferencesStore.MODE_GROUP_MMS, initial.defaultMultiRecipientSendMode)

            store.setGroupMmsDefaultEnabled(false)
            val afterMassSms = store.observePreferences().first()
            assertFalse(afterMassSms.groupMmsDefaultEnabled)
            assertEquals(MmsAutoDownloadPreferencesStore.MODE_MASS_SMS, afterMassSms.defaultMultiRecipientSendMode)
            assertEquals(
                MmsAutoDownloadPreferencesStore.MODE_MASS_SMS,
                dao.getByKey(MmsAutoDownloadPreferencesStore.KEY_MULTI_RECIPIENT_SEND_MODE)?.metadataValue,
            )

            store.setGroupMmsDefaultEnabled(true)
            val afterGroupMms = store.observePreferences().first()
            assertTrue(afterGroupMms.groupMmsDefaultEnabled)
            assertEquals(MmsAutoDownloadPreferencesStore.MODE_GROUP_MMS, afterGroupMms.defaultMultiRecipientSendMode)
        }

    @Test
    fun `unknown stored multi recipient mode falls back to GROUP_MMS`() =
        runTest {
            val dao = InMemoryWaveC3MetadataDao()
            dao.upsert(
                AppMetadataEntity(
                    metadataKey = MmsAutoDownloadPreferencesStore.KEY_MULTI_RECIPIENT_SEND_MODE,
                    metadataValue = "UNSUPPORTED_VALUE",
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                ),
            )
            val store = MmsAutoDownloadPreferencesStore(dao)

            val prefs = store.observePreferences().first()
            assertTrue(prefs.groupMmsDefaultEnabled)
            assertEquals(MmsAutoDownloadPreferencesStore.MODE_GROUP_MMS, prefs.defaultMultiRecipientSendMode)
        }

    @Test
    fun `eraseAllAppManagedData clears backup prefs, redirect prefs, codeCacheDir, and notifies erasure listeners`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val database =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            val metadataDao = database.appMetadataDao()
            val mmsStore = MmsAutoDownloadPreferencesStore(metadataDao)
            mmsStore.setGroupMmsDefaultEnabled(false)

            val backupPrefs = context.getSharedPreferences("privatesms_backup_prefs", Context.MODE_PRIVATE)
            backupPrefs.edit().putString("saf_config", "test").commit()
            val redirectPrefs = context.getSharedPreferences("privatesms_drive_oauth_redirect", Context.MODE_PRIVATE)
            redirectPrefs.edit().putString("pending_redirect_uri", "test://redirect").commit()

            val codeCacheMarker =
                File(context.codeCacheDir, "wave_c3_test_marker.tmp").apply {
                    parentFile?.mkdirs()
                    writeText("cached")
                }
            assertTrue(codeCacheMarker.exists())

            var notifierCalled = false
            val listener: () -> Unit = { notifierCalled = true }
            DatabaseDataErasureNotifier.registerListener(listener)
            try {
                val controller =
                    SettingsDataMaintenanceController(
                        context = context,
                        database = database,
                        contactsResolver = NoOpWaveC3ContactsResolver(),
                        scopedMoveRuleDao = database.scopedMoveRuleDao(),
                        customFolderDao = database.customFolderDao(),
                    )

                val message = controller.eraseAllAppManagedData()
                assertTrue(message.contains("Erased", ignoreCase = true))
                assertTrue(notifierCalled)
                assertFalse(codeCacheMarker.exists())
                assertNull(
                    context
                        .getSharedPreferences("privatesms_backup_prefs", Context.MODE_PRIVATE)
                        .getString("saf_config", null),
                )
                assertNull(
                    context
                        .getSharedPreferences("privatesms_drive_oauth_redirect", Context.MODE_PRIVATE)
                        .getString("pending_redirect_uri", null),
                )
                assertTrue(mmsStore.observePreferences().first().groupMmsDefaultEnabled)
            } finally {
                DatabaseDataErasureNotifier.unregisterListener(listener)
                database.close()
            }
        }
}

private class NoOpWaveC3ContactsResolver : ContactsResolver {
    override fun hasReadContactsPermission(): Boolean = false

    override fun lookupByPhoneNumber(address: String): ContactSummary? = null

    override fun searchContacts(
        query: String,
        limit: Int,
    ): List<ContactSummary> = emptyList()

    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
}

private class InMemoryWaveC3MetadataDao : AppMetadataDao {
    private val state = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

    override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

    override suspend fun upsert(entity: AppMetadataEntity) {
        state.value = state.value + (entity.metadataKey to entity)
    }

    override suspend fun deleteByKey(key: String) {
        state.value = state.value - key
    }
}

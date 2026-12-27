package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.transport.InboundWapPushOutcome
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferState
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.OutboundMmsRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveV21ComposeSmsSendDelayTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private data class DispatchedSms(
        val subId: Int,
        val recipient: String,
        val body: String,
    )

    @Test
    fun parseSmsSendDelaySeconds_matchesSettingsPreferenceEncoding() {
        assertEquals(0, parseSmsSendDelaySeconds(null))
        assertEquals(0, parseSmsSendDelaySeconds(""))
        assertEquals(0, parseSmsSendDelaySeconds("0"))
        assertEquals(0, parseSmsSendDelaySeconds("OFF"))
        assertEquals(0, parseSmsSendDelaySeconds("unknown"))
        assertEquals(3, parseSmsSendDelaySeconds("3"))
        assertEquals(3, parseSmsSendDelaySeconds("THREE_SECONDS"))
        assertEquals(5, parseSmsSendDelaySeconds("5"))
        assertEquals(5, parseSmsSendDelaySeconds("FIVE_SECONDS"))
        assertEquals(5, parseSmsSendDelaySeconds("8"))
        assertEquals(30, parseSmsSendDelaySeconds("30"))
        assertEquals(30, parseSmsSendDelaySeconds("THIRTY_SECONDS"))
        assertEquals(30, parseSmsSendDelaySeconds("45"))
    }

    @Test
    fun sendDelayOff_dispatchesPlainSmsImmediatelyWithoutCountdown() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("0")
        val viewModel =
            buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Immediate hello")
        viewModel.onSendClicked()
        ShadowLooper.idleMainLooper()

        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertNull(viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertTrue(viewModel.uiState.value.sentSuccessfully)
        assertEquals(listOf(DispatchedSms(1, "+919876543210", "Immediate hello")), sent)
    }

    @Test
    fun sendDelayThreeSeconds_ticksCountdownAndDispatchesUponCompletion() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("3")
        val viewModel =
            buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()
        assertEquals(3, viewModel.uiState.value.smsSendDelaySeconds)

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Delayed hello")
        viewModel.onSendClicked()

        assertTrue(viewModel.uiState.value.isSendCountdownActive)
        assertEquals(3, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertFalse(viewModel.uiState.value.canSend)
        assertTrue(sent.isEmpty())

        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(2, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertTrue(sent.isEmpty())

        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals(1, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertTrue(sent.isEmpty())

        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        ShadowLooper.idleMainLooper()
        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertNull(viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertTrue(viewModel.uiState.value.sentSuccessfully)
        assertEquals(listOf(DispatchedSms(1, "+919876543210", "Delayed hello")), sent)
    }

    @Test
    fun cancelBeforeCountdownFinishes_preventsDispatchAndPreservesDraftRecipientsAndSim() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("5")
        val viewModel =
            buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onSelectSim(2)
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Draft with typo")
        viewModel.onSendClicked()

        assertEquals(5, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertEquals(3, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        viewModel.onCancelPendingSmsSend()
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)

        val state = viewModel.uiState.value
        assertTrue(sent.isEmpty())
        assertFalse(state.isSendCountdownActive)
        assertFalse(state.sentSuccessfully)
        assertTrue(state.canSend)
        assertEquals("+919876543210", state.recipients)
        assertEquals("Draft with typo", state.body)
        assertEquals(2, state.selectedSubscriptionId)
        assertNotNull(state.statusText)
    }

    @Test
    fun sendNow_dispatchesImmediatelyAndCancelsTimerWithoutDoubleSend() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("5")
        val viewModel =
            buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Send right now")
        viewModel.onSendClicked()
        assertEquals(5, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        viewModel.onSendPendingSmsNow()
        viewModel.onSendPendingSmsNow()
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)

        assertTrue(viewModel.uiState.value.sentSuccessfully)
        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertEquals(1, sent.size)
        assertEquals(DispatchedSms(1, "+919876543210", "Send right now"), sent.single())
    }

    @Test
    fun activeCountdown_blocksDuplicateSendAndConflictingEditsOrSimSwitch() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("3")
        val viewModel =
            buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onSelectSim(1)
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Reviewed message")
        viewModel.onSendClicked()

        // Duplicate send tap and conflicting mutations must be ignored while countdown is active
        viewModel.onSendClicked()
        viewModel.onBodyChanged("Mutated body")
        viewModel.onRecipientsChanged("+910000000000")
        viewModel.onSelectSim(2)

        assertEquals("Reviewed message", viewModel.uiState.value.body)
        assertEquals("+919876543210", viewModel.uiState.value.recipients)
        assertEquals(1, viewModel.uiState.value.selectedSubscriptionId)

        ShadowLooper.idleMainLooper(3, TimeUnit.SECONDS)
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(DispatchedSms(1, "+919876543210", "Reviewed message")), sent)
    }

    @Test
    fun onCleared_flushesActiveCountdownWithoutDroppingOrDoubleSending() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("3")
        val store = ViewModelStore()
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                        sent += DispatchedSms(subId, addr, body)
                    }) as T
            }
        val viewModel = ViewModelProvider(store, factory)[ComposeViewModel::class.java]
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Deliver when leaving")
        viewModel.onSendClicked()
        assertEquals(3, viewModel.uiState.value.pendingSmsSendCountdownSeconds)
        assertTrue(sent.isEmpty())

        store.clear()
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)

        assertEquals(
            "Navigating away / clearing ViewModel must flush pending SMS once without dropping it",
            listOf(DispatchedSms(1, "+919876543210", "Deliver when leaving")),
            sent,
        )
    }

    @Test
    fun flushPendingSmsSendOnExit_dispatchesOnceAndSubsequentOnClearedDoesNotDoubleSend() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("5")
        val store = ViewModelStore()
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                        sent += DispatchedSms(subId, addr, body)
                    }) as T
            }
        val viewModel = ViewModelProvider(store, factory)[ComposeViewModel::class.java]
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Back navigation flush")
        viewModel.onSendClicked()
        assertEquals(5, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        // Back button flushes immediately, then ViewModel disposal calls onCleared().
        viewModel.flushPendingSmsSendOnExit()
        viewModel.flushPendingSmsSendOnExit()
        store.clear()
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)

        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertEquals(1, sent.size)
        assertEquals(DispatchedSms(1, "+919876543210", "Back navigation flush"), sent.single())
    }

    @Test
    fun sendNowDuringInFlightPreferenceRead_dispatchesOnlyOnceWhenPreferenceResolvesToZero() {
        val sent = mutableListOf<DispatchedSms>()
        val deferredPreference = CompletableDeferred<AppMetadataEntity?>()
        val slowDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> = emptyFlow()

                override suspend fun getByKey(key: String): AppMetadataEntity? =
                    if (key == KEY_SMS_SEND_DELAY_SECONDS) deferredPreference.await() else null

                override suspend fun upsert(entity: AppMetadataEntity) = Unit

                override suspend fun deleteByKey(key: String) = Unit
            }
        val viewModel =
            buildViewModel(appMetadataDao = slowDao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Race check zero")
        viewModel.onSendClicked()
        assertTrue(sent.isEmpty())

        // Tap Send Now while getByKey(KEY_SMS_SEND_DELAY_SECONDS) is still suspended in flight.
        viewModel.onSendPendingSmsNow()
        deferredPreference.complete(
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = "0",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            ),
        )
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)

        assertTrue(viewModel.uiState.value.sentSuccessfully)
        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertEquals(
            "Send Now during in-flight preference read must never dispatch a duplicate SMS",
            listOf(DispatchedSms(1, "+919876543210", "Race check zero")),
            sent,
        )
    }

    @Test
    fun sendNowDuringInFlightPreferenceRead_dispatchesOnlyOnceWhenPreferenceResolvesToDelay() {
        val sent = mutableListOf<DispatchedSms>()
        val deferredPreference = CompletableDeferred<AppMetadataEntity?>()
        val slowDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> = emptyFlow()

                override suspend fun getByKey(key: String): AppMetadataEntity? =
                    if (key == KEY_SMS_SEND_DELAY_SECONDS) deferredPreference.await() else null

                override suspend fun upsert(entity: AppMetadataEntity) = Unit

                override suspend fun deleteByKey(key: String) = Unit
            }
        val viewModel =
            buildViewModel(appMetadataDao = slowDao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Race check delay")
        viewModel.onSendClicked()
        assertTrue(sent.isEmpty())

        // Tap Send Now while the preference read is in flight, then complete with 3s delay.
        viewModel.onSendPendingSmsNow()
        deferredPreference.complete(
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = "3",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            ),
        )
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)

        assertTrue(viewModel.uiState.value.sentSuccessfully)
        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertEquals(
            "Completing delayed preference read after Send Now must not start countdown or double-send",
            listOf(DispatchedSms(1, "+919876543210", "Race check delay")),
            sent,
        )
    }

    @Test
    fun activeCountdown_persistsDraftForProcessDeathAndClearsOnlyAfterDispatch() {
        val sent = mutableListOf<DispatchedSms>()
        val storedMetadata = linkedMapOf<String, AppMetadataEntity>()
        val delayEntity =
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = "3",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        storedMetadata[KEY_SMS_SEND_DELAY_SECONDS] = delayEntity
        val delayFlow = MutableStateFlow<AppMetadataEntity?>(delayEntity)
        val recordingDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
                    if (key == KEY_SMS_SEND_DELAY_SECONDS) delayFlow else flowOf(storedMetadata[key])

                override suspend fun getByKey(key: String): AppMetadataEntity? = storedMetadata[key]

                override suspend fun upsert(entity: AppMetadataEntity) {
                    storedMetadata[entity.metadataKey] = entity
                }

                override suspend fun deleteByKey(key: String) {
                    storedMetadata.remove(key)
                }
            }
        val viewModel =
            buildViewModel(appMetadataDao = recordingDao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        // Tap Send immediately (before the 400ms draft debounce expires).
        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Persist before process death")
        viewModel.onSendClicked()

        assertTrue(viewModel.uiState.value.isSendCountdownActive)
        assertTrue(sent.isEmpty())
        assertTrue(
            "Draft must be persisted during countdown so sudden process death cannot lose it",
            storedMetadata.entries.any { (k, v) ->
                k != KEY_SMS_SEND_DELAY_SECONDS && v.metadataValue.contains("Persist before process death")
            },
        )

        ShadowLooper.idleMainLooper(3, TimeUnit.SECONDS)
        ShadowLooper.idleMainLooper()

        assertEquals(1, sent.size)
        assertFalse(
            "Persisted draft must be cleared once SMS dispatch succeeds",
            storedMetadata.entries.any { (k, v) ->
                k != KEY_SMS_SEND_DELAY_SECONDS && v.metadataValue.contains("Persist before process death")
            },
        )
    }

    @Test
    fun pausedCountdown_flushPendingSmsSendOnExit_skipsTransmitAndPreservesDraft() {
        val sent = mutableListOf<DispatchedSms>()
        val storedMetadata = linkedMapOf<String, AppMetadataEntity>()
        val delayEntity =
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = "5",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        storedMetadata[KEY_SMS_SEND_DELAY_SECONDS] = delayEntity
        val delayFlow = MutableStateFlow<AppMetadataEntity?>(delayEntity)
        val recordingDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
                    if (key == KEY_SMS_SEND_DELAY_SECONDS) delayFlow else flowOf(storedMetadata[key])

                override suspend fun getByKey(key: String): AppMetadataEntity? = storedMetadata[key]

                override suspend fun upsert(entity: AppMetadataEntity) {
                    storedMetadata[entity.metadataKey] = entity
                }

                override suspend fun deleteByKey(key: String) {
                    storedMetadata.remove(key)
                }
            }
        val viewModel =
            buildViewModel(appMetadataDao = recordingDao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Paused compose draft on back")
        viewModel.onSendClicked()
        assertEquals(5, viewModel.uiState.value.pendingSmsSendCountdownSeconds)

        viewModel.onTogglePausePendingSmsSend()
        assertTrue(viewModel.uiState.value.isPendingSmsSendPaused)

        viewModel.flushPendingSmsSendOnExit()
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)

        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertTrue(
            "Paused compose Send Delay must not transmit SMS on exit flush",
            sent.isEmpty(),
        )
        assertTrue(
            "Paused compose Send Delay must keep persisted draft intact after exit flush",
            storedMetadata.entries.any { (k, v) ->
                k != KEY_SMS_SEND_DELAY_SECONDS && v.metadataValue.contains("Paused compose draft on back")
            },
        )
    }

    @Test
    fun pausedCountdown_onCleared_skipsTransmitAndPreservesDraft() {
        val sent = mutableListOf<DispatchedSms>()
        val storedMetadata = linkedMapOf<String, AppMetadataEntity>()
        val delayEntity =
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = "5",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        storedMetadata[KEY_SMS_SEND_DELAY_SECONDS] = delayEntity
        val delayFlow = MutableStateFlow<AppMetadataEntity?>(delayEntity)
        val recordingDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
                    if (key == KEY_SMS_SEND_DELAY_SECONDS) delayFlow else flowOf(storedMetadata[key])

                override suspend fun getByKey(key: String): AppMetadataEntity? = storedMetadata[key]

                override suspend fun upsert(entity: AppMetadataEntity) {
                    storedMetadata[entity.metadataKey] = entity
                }

                override suspend fun deleteByKey(key: String) {
                    storedMetadata.remove(key)
                }
            }
        val store = ViewModelStore()
        val factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    buildViewModel(appMetadataDao = recordingDao, onSendSms = { subId, addr, body ->
                        sent += DispatchedSms(subId, addr, body)
                    }) as T
            }
        val viewModel = ViewModelProvider(store, factory)[ComposeViewModel::class.java]
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Paused compose draft on clear")
        viewModel.onSendClicked()
        viewModel.onTogglePausePendingSmsSend()
        assertTrue(viewModel.uiState.value.isPendingSmsSendPaused)

        store.clear()
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)

        assertTrue(
            "Paused compose Send Delay must not transmit SMS on ViewModel clear",
            sent.isEmpty(),
        )
        assertTrue(
            "Paused compose Send Delay must keep persisted draft intact after ViewModel clear",
            storedMetadata.entries.any { (k, v) ->
                k != KEY_SMS_SEND_DELAY_SECONDS && v.metadataValue.contains("Paused compose draft on clear")
            },
        )
    }

    @Test
    fun pausedThenResumedCountdown_flushPendingSmsSendOnExit_dispatchesOnceAndClearsDraft() {
        val sent = mutableListOf<DispatchedSms>()
        val storedMetadata = linkedMapOf<String, AppMetadataEntity>()
        val delayEntity =
            AppMetadataEntity(
                metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                metadataValue = "5",
                createdAtEpochMillis = 1L,
                updatedAtEpochMillis = 1L,
            )
        storedMetadata[KEY_SMS_SEND_DELAY_SECONDS] = delayEntity
        val delayFlow = MutableStateFlow<AppMetadataEntity?>(delayEntity)
        val recordingDao =
            object : AppMetadataDao {
                override fun observeByKey(key: String): Flow<AppMetadataEntity?> =
                    if (key == KEY_SMS_SEND_DELAY_SECONDS) delayFlow else flowOf(storedMetadata[key])

                override suspend fun getByKey(key: String): AppMetadataEntity? = storedMetadata[key]

                override suspend fun upsert(entity: AppMetadataEntity) {
                    storedMetadata[entity.metadataKey] = entity
                }

                override suspend fun deleteByKey(key: String) {
                    storedMetadata.remove(key)
                }
            }
        val viewModel =
            buildViewModel(appMetadataDao = recordingDao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Resumed compose draft on exit")
        viewModel.onSendClicked()
        viewModel.onTogglePausePendingSmsSend()
        assertTrue(viewModel.uiState.value.isPendingSmsSendPaused)
        viewModel.onTogglePausePendingSmsSend()
        assertFalse(viewModel.uiState.value.isPendingSmsSendPaused)

        viewModel.flushPendingSmsSendOnExit()
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)

        assertEquals(listOf(DispatchedSms(1, "+919876543210", "Resumed compose draft on exit")), sent)
        assertFalse(
            "Persisted draft must be cleared once resumed exit flush succeeds",
            storedMetadata.entries.any { (k, v) ->
                k != KEY_SMS_SEND_DELAY_SECONDS && v.metadataValue.contains("Resumed compose draft on exit")
            },
        )
    }

    @Test
    fun mmsDispatchRemainsImmediateWhenSmsSendDelayIsEnabled() {
        val sentSms = mutableListOf<DispatchedSms>()
        val sentMms = mutableListOf<OutboundMmsRequest>()
        val dao = createSendDelayDao("5")
        val viewModel =
            buildViewModel(
                appMetadataDao = dao,
                onSendSms = { subId, addr, body -> sentSms += DispatchedSms(subId, addr, body) },
                onSendMms = { sentMms += it },
            )
        ShadowLooper.idleMainLooper()
        assertEquals(5, viewModel.uiState.value.smsSendDelaySeconds)

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onSubjectChanged("Photo update")
        viewModel.onBodyChanged("Here is the update")
        viewModel.onSendClicked()
        ShadowLooper.idleMainLooper()

        assertFalse(viewModel.uiState.value.isSendCountdownActive)
        assertTrue(viewModel.uiState.value.sentSuccessfully)
        assertTrue(sentSms.isEmpty())
        assertEquals(1, sentMms.size)
        assertEquals("Photo update", sentMms.single().subject)
    }

    @Test
    fun composeScreen_countdownBannerHasAccessibleTargetsAndUndoCancelsSend() {
        val sent = mutableListOf<DispatchedSms>()
        val dao = createSendDelayDao("3")
        val viewModel =
            buildViewModel(appMetadataDao = dao, onSendSms = { subId, addr, body ->
                sent += DispatchedSms(subId, addr, body)
            })
        ShadowLooper.idleMainLooper()

        viewModel.onRecipientsChanged("+919876543210")
        viewModel.onBodyChanged("Check banner")

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = viewModel::onRecipientsChanged,
                    onBodyChanged = viewModel::onBodyChanged,
                    onSendClick = viewModel::onSendClicked,
                    onBackClick = {},
                    onCancelPendingSmsSend = viewModel::onCancelPendingSmsSend,
                    onSendPendingSmsNow = viewModel::onSendPendingSmsNow,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_DELAY_COUNTDOWN_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag("send_delay_countdown_status")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).assertIsNotEnabled()
        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_DELAY_SEND_NOW_BUTTON)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_DELAY_CANCEL_BUTTON)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        ShadowLooper.idleMainLooper(4, TimeUnit.SECONDS)
        assertTrue(sent.isEmpty())
        assertEquals("Check banner", viewModel.uiState.value.body)
        composeRule.onNodeWithTag(ComposeTestTags.SEND_DELAY_COUNTDOWN_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).assertIsEnabled()
    }

    private fun createSendDelayDao(rawValue: String?): AppMetadataDao {
        val entity =
            rawValue?.let {
                AppMetadataEntity(
                    metadataKey = KEY_SMS_SEND_DELAY_SECONDS,
                    metadataValue = it,
                    createdAtEpochMillis = 1L,
                    updatedAtEpochMillis = 1L,
                )
            }
        val flow = MutableStateFlow(entity)
        return object : AppMetadataDao {
            override fun observeByKey(key: String): Flow<AppMetadataEntity?> = if (key == KEY_SMS_SEND_DELAY_SECONDS) flow else flowOf(null)

            override suspend fun getByKey(key: String): AppMetadataEntity? = if (key == KEY_SMS_SEND_DELAY_SECONDS) flow.value else null

            override suspend fun upsert(entity: AppMetadataEntity) = Unit

            override suspend fun deleteByKey(key: String) = Unit
        }
    }

    private fun buildViewModel(
        appMetadataDao: AppMetadataDao? = null,
        onSendSms: (Int, String, String) -> Unit = { _, _, _ -> },
        onSendMms: (OutboundMmsRequest) -> Unit = {},
    ): ComposeViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway =
            object : SmsTransportGateway {
                override fun sendTextSms(
                    subId: Int,
                    destinationAddress: String,
                    body: String,
                    sentIntent: PendingIntent?,
                ) {
                    onSendSms(subId, destinationAddress, body)
                }

                override fun downloadMultimediaMessage(
                    subId: Int,
                    contentLocation: String,
                    destinationContentUri: Uri,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val notifications =
            object : SmsNotificationDispatcher {
                override fun ensureChannelsRegistered() = Unit

                override fun notifyIncomingSms(
                    messageUri: Uri?,
                    sender: String,
                    body: String,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyIncomingMms(
                    mmsUri: Uri?,
                    sender: String?,
                    subject: String?,
                    retryableDownloadPending: Boolean,
                    subId: Int,
                    threadId: Long?,
                ) = Unit

                override fun notifyFailedMessage(
                    messageUri: Uri?,
                    recipient: String,
                ) = Unit
            }
        val sorter =
            object : BackgroundInboxSorter {
                override val sortingState: StateFlow<InboxSortingState> =
                    MutableStateFlow(InboxSortingState.UpToDate(0))

                override fun syncAuthorizationState() = Unit

                override fun startInitialSortIfAuthorized() = Unit
            }
        val simProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 1,
                            simSlotIndex = 0,
                            carrierName = "Airtel",
                            displayName = "Personal",
                            isDefaultSms = true,
                        ),
                        ActiveSimSlot(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            carrierName = "Jio",
                            displayName = "Work",
                            isDefaultSms = false,
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 1
            }
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment =
                    DraftMmsAttachment(
                        uri = uri.toString(),
                        contentType = "image/jpeg",
                        displayName = "default.jpg",
                        sizeBytes = 32_000L,
                    )

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
                        filename = "default.jpg",
                    )
            }
        val carrierConfigResolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(
                        subscriptionId = subscriptionId,
                        maxMessageSizeBytes = 307_200,
                    )
            }
        val mmsGateway =
            object : MmsSmsManagerGateway {
                override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = null

                override fun sendMultimediaMessage(
                    subscriptionId: Int,
                    contentUri: Uri,
                    locationUrl: String?,
                    configOverrides: Bundle?,
                    sentIntent: PendingIntent?,
                ) = Unit

                override fun downloadMultimediaMessage(
                    subscriptionId: Int,
                    locationUrl: String,
                    contentUri: Uri,
                    configOverrides: Bundle?,
                    downloadedIntent: PendingIntent?,
                ) = Unit
            }
        val coordinator =
            object : MmsTransportCoordinator {
                override val transferStates = MutableStateFlow<Map<String, MmsTransferState>>(emptyMap())

                override fun sendMultimediaMessage(request: OutboundMmsRequest): MmsSubmissionResult {
                    onSendMms(request)
                    return MmsSubmissionResult.InFlight(
                        transferId = "tx-1",
                        mmsId = 101L,
                        stagedContentUri = Uri.parse("content://mms/staged/1"),
                        slotId = "slot-1",
                    )
                }

                override fun handleInboundWapPush(
                    rawPduBytes: ByteArray,
                    subscriptionId: Int,
                    autoDownload: Boolean,
                ): InboundWapPushOutcome = error("Not used")

                override fun retryDownloadNotification(
                    notificationMmsId: Long,
                    contentLocation: String,
                    transactionId: String,
                    subscriptionId: Int,
                ): MmsSubmissionResult = error("Not used")

                override fun retryFailedOutboundMms(
                    mmsId: Long,
                    subscriptionIdOverride: Int?,
                ): MmsSubmissionResult = error("Not used")

                override fun onPendingIntentResult(
                    transferId: String,
                    resultCode: Int,
                    responseData: ByteArray?,
                    httpStatusCode: Int,
                ) = Unit
            }

        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = OutboundSmsCustodyHandler(context, gateway, notifications, sorter),
            activeSimProvider = simProvider,
            mmsTransportCoordinator = coordinator,
            mmsAttachmentUriLoader = loader,
            mmsCarrierConfigResolver = carrierConfigResolver,
            mmsAttachmentPreparer = MmsAttachmentPreparer(),
            appMetadataDao = appMetadataDao,
            mmsSmsManagerGateway = mmsGateway,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }
}

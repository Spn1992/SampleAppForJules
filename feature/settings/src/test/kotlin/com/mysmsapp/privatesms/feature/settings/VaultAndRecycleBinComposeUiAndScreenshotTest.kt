package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.model.HiddenThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsPartDescriptor
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class VaultAndRecycleBinComposeUiAndScreenshotTest {

    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule = object : ExternalResource() {
        override fun before() {
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        }

        override fun after() {
            db.close()
        }
    }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain = RuleChain
        .outerRule(tempFolder)
        .around(databaseRule)
        .around(composeRule)

    private val recordScreenshotOptions = RoborazziOptions(
        taskType = RoborazziTaskType.Record,
    )

    @Test
    fun vaultAndRecycleBinScreen_matchesApprovedStitchDesignAndCapturesScreenshot() {
        val sampleInventory = VaultTrashInventory(
            vaultConversationCount = 4,
            vaultMessageCount = 9,
            vaultMmsPhotoCount = 3,
            isVaultBiometricLocked = true,
            recycleBinMessageCount = 12,
            recycleBinMmsCount = 2,
            recycleBinLeadItemTitle = "Clinic Lab Report (MMS)",
            hiddenThreads = listOf(
                HiddenThreadSummary(
                    threadId = 1L,
                    displayTitle = "Dr. Sharma Cardiology",
                    addressSummary = "+919811122233",
                    storageState = MessageStorageState.VAULT_OWNED,
                    messageIds = listOf(1L, 2L),
                    messageCount = 2,
                    mmsAttachmentCount = 2,
                    latestTimestampMillis = 1_730_000_000_000L,
                ),
                HiddenThreadSummary(
                    threadId = 2L,
                    displayTitle = "Clinic Lab Report (MMS)",
                    addressSummary = "+919844455566",
                    storageState = MessageStorageState.TRASH_OWNED,
                    messageIds = listOf(3L),
                    messageCount = 1,
                    mmsAttachmentCount = 1,
                    latestTimestampMillis = 1_729_900_000_000L,
                ),
            ),
        )

        composeRule.setContent {
            PrivateSmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinScreen(
                        inventory = sampleInventory,
                        onNavigateBack = {},
                        onManageVaultClick = {},
                        onReviewRecycleBinClick = {},
                        onEmptyRecycleBinClick = {},
                        onRestoreOrBackupBeforeSwitchingClick = {},
                        onCheckDefaultSmsStatusClick = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("Vault & Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("Zero cleartext in system SMS storage").assertIsDisplayed()
        composeRule.onNodeWithText("Private Vault").assertIsDisplayed()
        composeRule.onNodeWithText("4 conversations · 3 MMS photos").assertIsDisplayed()
        composeRule.onNodeWithText("Biometric locked").assertIsDisplayed()
        composeRule.onNodeWithText("Recycle Bin").assertIsDisplayed()
        composeRule.onNodeWithText("12 messages · Auto-purges in 30 days").assertIsDisplayed()
        composeRule.onNodeWithText("Encrypted locally").assertIsDisplayed()
        composeRule.onNodeWithText("Clinic Lab Report (MMS) and 11 others can be restored anytime").assertIsDisplayed()
        composeRule.onNodeWithText("Switching default SMS app?").assertIsDisplayed()
        composeRule.onNodeWithText("Restore or backup before switching").assertIsDisplayed()

        composeRule.onNodeWithTag("vault_recycle_bin_screen").captureRoboImage(
            file = File("/tmp/vault_recycle_bin_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )
    }

    @Test
    fun guidedDefaultSmsOffboardingFlow_displaysCountsAndRematerializesChosenChatsBeforePickerLaunch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val vaultSmsId = provider.seedSms("+919811100001", "Locked family trust details")
        val vaultMmsBytes = ByteArray(4096) { (it and 0xFF).toByte() }
        val vaultMmsId = provider.seedMms("Family Deed Scan", "+919811100002", vaultMmsBytes)
        val trashSmsId = provider.seedSms("+919811100003", "Deleted coupon code")

        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("ui_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager()
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val v1 = dao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!.messageMetaId
            val v2 = dao.findByProviderMessage(MessageProtocol.MMS, vaultMmsId)!!.messageMetaId
            val t1 = dao.findByProviderMessage(MessageProtocol.SMS, trashSmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(v1, v2))
            stateMachine.moveToTrash(listOf(t1))
        }

        assertEquals(0, provider.smsRows.size)
        assertEquals(0, provider.mmsRows.size)

        var pickerLaunched = false
        var providerCountAtPickerLaunch = -1

        composeRule.setContent {
            PrivateSmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = dao,
                        authSessionManager = authSession,
                        roleController = roleController,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = {
                            providerCountAtPickerLaunch = provider.smsRows.size + provider.mmsRows.size
                            pickerLaunched = true
                        },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()

        // Navigate into Guided Default-SMS Offboarding Flow
        composeRule.onNodeWithTag("restore_or_backup_before_switching_button")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Restore hidden messages before switching default SMS app")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Hidden inventory: 2 Private Vault threads (1 MMS photo) · 1 Recycle Bin message")
            .assertIsDisplayed()

        composeRule.onNodeWithTag("default_sms_offboarding_screen").captureRoboImage(
            file = File("/tmp/default_sms_offboarding_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Uncheck the Recycle Bin item so only the 2 Private Vault threads are chosen for restoration
        val trashMeta = kotlinx.coroutines.runBlocking {
            dao.getMessagesByState(MessageStorageState.TRASH_OWNED).single()
        }
        composeRule.onNodeWithTag("offboarding_thread_row_TRASH_OWNED_${trashMeta.threadId}")
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Restore 2 selected & switch SMS app").assertIsDisplayed()
        composeRule.onNodeWithTag("offboarding_confirm_restore_and_switch_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { pickerLaunched }
        composeRule.waitForIdle()

        // Acceptance Criterion 5: Chosen chats are re-materialized into TelephonyProvider BEFORE launching system picker!
        assertTrue("System default SMS picker must launch after restore", pickerLaunched)
        assertEquals(
            "Both chosen Vault chats (1 SMS + 1 MMS) must exist in TelephonyProvider before picker launch",
            2,
            providerCountAtPickerLaunch,
        )
        assertEquals(1, provider.smsRows.size)
        assertEquals(1, provider.mmsRows.size)
        val remainingTrash = kotlinx.coroutines.runBlocking {
            dao.getMessagesByState(MessageStorageState.TRASH_OWNED)
        }
        assertEquals(1, remainingTrash.size)
    }

    @Test
    fun privateVaultAndRecycleBinScreens_enforceFlagSecureAndSupportReview() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val smsId = provider.seedSms("+919877766655", "Biometric guarded private note")
        val mmsId = provider.seedMms("Clinic Lab Report (MMS)", "+919844455566", byteArrayOf(1, 2, 3, 4))
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_flag_files"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager()
        val roleController = DefaultSmsRoleController(context)

        kotlinx.coroutines.runBlocking {
            reconciler.reconcileWithProvider()
            val vId = dao.findByProviderMessage(MessageProtocol.SMS, smsId)!!.messageMetaId
            val tId = dao.findByProviderMessage(MessageProtocol.MMS, mmsId)!!.messageMetaId
            stateMachine.lockToVault(listOf(vId))
            stateMachine.moveToTrash(listOf(tId))
        }

        composeRule.setContent {
            PrivateSmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = dao,
                        authSessionManager = authSession,
                        roleController = roleController,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = {},
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Enter Private Vault -> FLAG_SECURE must immediately engage!
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()

        assertTrue(
            "FLAG_SECURE must be active on window while viewing Private Vault",
            (composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0,
        )
        composeRule.onNodeWithText("Authenticate to open Private Vault").assertIsDisplayed()

        // Unlock with biometrics and capture Private Vault unlocked screenshot
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("+919877766655").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_management_screen").captureRoboImage(
            file = File("/tmp/private_vault_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )

        // Navigating back to hub releases temporary FLAG_SECURE
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        // Enter Recycle Bin Review and capture screenshot
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Clinic Lab Report (MMS)").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_review_screen").captureRoboImage(
            file = File("/tmp/recycle_bin_screen.png"),
            roborazziOptions = recordScreenshotOptions,
        )
    }
}

private class UiTestTelephonyProvider : TelephonyProviderGateway {
    private var idGen = 500L
    val smsRows = linkedMapOf<Long, SmsEnvelope>()
    val mmsRows = linkedMapOf<Long, ProviderMmsRecord>()
    val partData = linkedMapOf<Long, ByteArray>()

    fun seedSms(address: String, body: String): Long {
        val id = ++idGen
        smsRows[id] = SmsEnvelope(
            originalProviderId = id,
            originalThreadId = id,
            address = address,
            body = body,
            dateMillis = 1_730_000_000_000L + id,
            dateSentMillis = 1_730_000_000_000L + id,
            smsType = 1,
            read = true,
            seen = true,
        )
        return id
    }

    fun seedMms(subject: String, sender: String, imageBytes: ByteArray): Long {
        val pduId = ++idGen
        val partId = ++idGen
        partData[partId] = imageBytes
        mmsRows[pduId] = ProviderMmsRecord(
            pdu = MmsPduHeader(
                originalPduId = pduId,
                originalThreadId = pduId,
                msgBox = 1,
                dateSeconds = 1_730_000_000L + pduId,
                dateSentSeconds = 1_730_000_000L + pduId,
                read = true,
                seen = true,
                subject = subject,
            ),
            addresses = listOf(MmsAddressEntry(0, sender, MmsAddressEntry.PDU_HEADER_FROM)),
            parts = listOf(
                ProviderMmsPartDescriptor(
                    partId = partId,
                    seqOrder = 0,
                    seq = 0,
                    contentType = "image/jpeg",
                    fileName = "photo.jpg",
                    dataPath = "/virtual/$partId",
                )
            ),
        )
        return pduId
    }

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = smsRows[providerSmsId]
    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = mmsRows[providerPduId]
    override fun openMmsPartInputStream(partId: Long): InputStream =
        ByteArrayInputStream(partData[partId] ?: throw IOException("No part $partId"))
    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = smsRows.values.toList()
    override fun listAllMmsRecords(): List<ProviderMmsRecord> = mmsRows.values.toList()
    override fun deleteSms(providerSmsId: Long): Boolean = smsRows.remove(providerSmsId) != null
    override fun deleteMms(providerPduId: Long): Boolean {
        val rec = mmsRows.remove(providerPduId) ?: return false
        rec.parts.forEach { partData.remove(it.partId) }
        return true
    }

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        val id = ++idGen
        smsRows[id] = envelope.copy(originalProviderId = id)
        return InsertedProviderMessage(id, envelope.originalThreadId, "content://sms/$id")
    }

    override fun insertMms(
        envelope: MmsEnvelope,
        writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage {
        val pduId = ++idGen
        val parts = envelope.parts.map { p ->
            val pid = ++idGen
            if (p.isBinaryMediaPart) {
                val out = ByteArrayOutputStream()
                writeBinaryPart(p, out)
                partData[pid] = out.toByteArray()
            }
            ProviderMmsPartDescriptor(
                partId = pid,
                seqOrder = p.seqOrder,
                seq = p.seq,
                contentType = p.contentType,
                fileName = p.fileName,
                textContent = p.textContent,
                dataPath = if (p.isBinaryMediaPart) "/virtual/$pid" else null,
            )
        }
        mmsRows[pduId] = ProviderMmsRecord(
            pdu = envelope.pdu.copy(originalPduId = pduId),
            addresses = envelope.addresses,
            parts = parts,
        )
        return InsertedProviderMessage(pduId, envelope.pdu.originalThreadId, "content://mms/$pduId")
    }

    override fun canonicalUri(protocol: MessageProtocol, providerId: Long): String =
        if (protocol == MessageProtocol.SMS) "content://sms/$providerId" else "content://mms/$providerId"
}

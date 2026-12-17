package com.mysmsapp.privatesms

import android.content.Context
import android.net.Uri
import android.os.Build
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationInput
import com.mysmsapp.privatesms.intelligence.scam.ScamEvaluationResult
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalBoundary
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalHit
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalSeverity
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveU1BatchIngestionAndSimTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var passbookRepository: OfflinePassbookRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        passbookRepository = OfflinePassbookRepository(db.passbookDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun batchIngestionAndReSort_resolveSavedContacts_skipDltShortcodes_andDegradeWhenDenied() =
        runTest {
            val lookedUpNumbers = CopyOnWriteArrayList<String>()
            val savedMap = mapOf("+919876543210" to ContactSummary(displayName = "Asha", phoneNumber = "+919876543210"))
            val ingestor =
                buildIngestor(
                    contactsResolver = FakeContactsResolver(true, savedMap) { lookedUpNumbers += it },
                )

            val batch =
                listOf(
                    sampleMessage("sms:saved", "+919876543210", "Dinner at 8?"),
                    sampleMessage("sms:unknown", "+919999888877", "Hello there"),
                    sampleMessage("sms:dlt", "AX-HDFCBK-S", "Account alert"),
                    sampleMessage("sms:short", "1909", "Shortcode promo"),
                )

            val mapped = ingestor.mapToIncomingSmsBatch(batch)
            assertEquals(true, mapped.first { it.messageId == "sms:saved" }.isSavedContact)
            assertEquals(false, mapped.first { it.messageId == "sms:unknown" }.isSavedContact)
            assertEquals(false, mapped.first { it.messageId == "sms:dlt" }.isSavedContact)
            assertEquals(false, mapped.first { it.messageId == "sms:short" }.isSavedContact)
            assertFalse("DLT headers must be skipped", "AX-HDFCBK-S" in lookedUpNumbers)
            assertFalse("Shortcodes must be skipped", "1909" in lookedUpNumbers)

            lookedUpNumbers.clear()
            ingestor.ingestBatch(batch)
            assertTrue("+919876543210" in lookedUpNumbers)
            assertFalse("AX-HDFCBK-S" in lookedUpNumbers)
            assertFalse("1909" in lookedUpNumbers)

            lookedUpNumbers.clear()
            ingestor.evaluateBatchWithPersistedRules(batch)
            assertTrue("+919876543210" in lookedUpNumbers)
            assertFalse("AX-HDFCBK-S" in lookedUpNumbers)

            val deniedLookups = CopyOnWriteArrayList<String>()
            val deniedIngestor =
                buildIngestor(
                    contactsResolver = FakeContactsResolver(false, savedMap) { deniedLookups += it },
                )
            val deniedMapped = deniedIngestor.mapToIncomingSmsBatch(listOf(sampleMessage("sms:denied", "+919876543210", "Hey")))
            assertEquals(false, deniedMapped.single().isSavedContact)
            assertTrue(deniedLookups.isEmpty())
        }

    @Test
    fun appSimSlotResolverAndBatchIngestor_useActiveSimSlots_andOmitWhenDeniedOrInactive() =
        runTest {
            val activeSims =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 6,
                        simSlotIndex = 0,
                        carrierName = "Jio",
                        displayName = "Jio 5G",
                    ),
                    ActiveSimSlot(
                        subscriptionId = 11,
                        simSlotIndex = 1,
                        carrierName = "Airtel",
                        displayName = "Airtel",
                    ),
                )
            val grantedProvider = FakeActiveSimProvider(permissionGranted = true, activeSims = activeSims)
            val deniedProvider = FakeActiveSimProvider(permissionGranted = false, activeSims = activeSims)

            // subId=6 is even (would be "SIM 2" under subId % 2), but simSlotIndex=0 -> slot 1 / "SIM 1"
            assertEquals(1, AppSimSlotResolver.resolveSimSlotNumber(6, grantedProvider))
            assertEquals("SIM 1", AppSimSlotResolver.resolveSimBadgeLabel(6, grantedProvider))
            assertEquals("SIM 1 · Jio", AppSimSlotResolver.resolveSimBadgeLabel(6, grantedProvider, includeCarrier = true))
            assertEquals(2, AppSimSlotResolver.resolveSimSlotNumber(11, grantedProvider))
            assertEquals("SIM 2", AppSimSlotResolver.resolveSimBadgeLabel(11, grantedProvider))

            // Removed/inactive SIM or denied permission gracefully returns null
            assertNull(AppSimSlotResolver.resolveSimSlotNumber(99, grantedProvider))
            assertNull(AppSimSlotResolver.resolveSimBadgeLabel(99, grantedProvider))
            assertNull(AppSimSlotResolver.resolveSimSlotNumber(6, deniedProvider))
            assertNull(AppSimSlotResolver.resolveSimBadgeLabel(6, deniedProvider))
            assertTrue(AppSimSlotResolver.buildActiveSimSlotMap(deniedProvider).isEmpty())

            val ingestor =
                SqlCipherTelephonySmsBatchIngestor(
                    scopedInboxRepository = ScopedInboxRepository(database = db, passbookRepository = passbookRepository),
                    offlinePassbookRepository = passbookRepository,
                    activeSimProvider = grantedProvider,
                    classificationAuditDao = db.classificationAuditDao(),
                    extractedOfferDao = db.extractedOfferDao(),
                )
            ingestor.ingestBatch(
                listOf(
                    sampleMessage("sms:sim1", "+919876543210", "Msg on sub 6", simSlot = 6),
                    sampleMessage("sms:sim2", "+919876543210", "Msg on sub 11", simSlot = 11),
                    sampleMessage("sms:removed", "+919876543210", "Msg on removed sub", simSlot = 99),
                ),
            )

            assertEquals(1, passbookRepository.getSmsById("sms:sim1")?.simSlot)
            assertEquals(2, passbookRepository.getSmsById("sms:sim2")?.simSlot)
            assertEquals(0, passbookRepository.getSmsById("sms:removed")?.simSlot)
        }

    @Test
    fun batchIngestion_persistsScamAndOtpEnrichment_cleansOffersAndPassbook_andKeepsAllMessagesVisible() =
        runTest {
            val nowMs = 1_763_100_000_000L
            val scamSmsId = "sms:scam-fin-1"
            val scamOfferSmsId = "sms:scam-offer-1"
            val otpSmsId = "sms:otp-1"
            val ingestor =
                buildIngestor(
                    scamDetector = keywordScamDetector("SCAM-FIN-TRIGGER", "SCAM-OFFER-TRIGGER"),
                    nowMs = nowMs,
                )

            ingestor.ingestBatch(
                listOf(
                    sampleMessage(
                        smsId = scamSmsId,
                        sender = "AX-HDFCBK-S",
                        body =
                            "INR 2,500.00 debited from HDFC Bank A/c XX4821 to FakePay via UPI. " +
                                "UPI Ref 634011223399. SCAM-FIN-TRIGGER",
                        timestampEpochMs = nowMs - 10_000L,
                    ),
                    sampleMessage(
                        smsId = scamOfferSmsId,
                        sender = "AD-DEALZZ-P",
                        body = "Flat 50% off! Use coupon code SAVE50 now at Dealzz. SCAM-OFFER-TRIGGER",
                        timestampEpochMs = nowMs - 8_000L,
                    ),
                    sampleMessage(
                        smsId = otpSmsId,
                        sender = "+919876543210",
                        body = "Use 482910 as your one-time verification code to sign in.",
                        timestampEpochMs = nowMs - 5_000L,
                    ),
                ),
            )
            ingestor.finalizePassbookSnapshot()

            val scamFinAudit = db.classificationAuditDao().getByMessageId(scamSmsId)!!
            assertTrue(scamFinAudit.phishingFlagged)
            assertFalse(scamFinAudit.passbookEligible)
            assertTrue(scamFinAudit.visibleInAllMessages)
            assertNotNull("Scam message must remain in All Messages", passbookRepository.getSmsById(scamSmsId))
            assertTrue(db.passbookDao().getTransactionsSnapshot().none { it.sourceSmsId == scamSmsId })

            val scamOfferAudit = db.classificationAuditDao().getByMessageId(scamOfferSmsId)!!
            assertTrue(scamOfferAudit.phishingFlagged)
            assertFalse(scamOfferAudit.passbookEligible)
            assertTrue(scamOfferAudit.visibleInAllMessages)
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().none { it.sourceSmsId == scamOfferSmsId })

            val otpAudit = db.classificationAuditDao().getByMessageId(otpSmsId)!!
            assertTrue(otpAudit.labelsCsv.split(',').contains(MessageLabel.OTP.name))
        }

    @Test
    fun evaluateBatchWithPersistedRules_appliesAndPersistsEnrichment_forRetentionCleanupAndDownstream() =
        runTest {
            val nowMs = 1_763_200_000_000L
            val otpSmsId = "sms:501"
            val scamOfferSmsId = "sms:502"
            val ingestor = buildIngestor(scamDetector = keywordScamDetector("SCAM-RESORT"), nowMs = nowMs)

            seedPreExistingOffer(scamOfferSmsId, nowMs - 10_000L)

            val decisions =
                ingestor.evaluateBatchWithPersistedRules(
                    listOf(
                        sampleMessage(
                            smsId = otpSmsId,
                            sender = "+919876543210",
                            body = "Use 773399 as your one-time verification code.",
                            timestampEpochMs = nowMs - 48L * 60L * 60L * 1000L,
                        ),
                        sampleMessage(
                            smsId = scamOfferSmsId,
                            sender = "AD-PROMO-P",
                            body = "Use code WIN99 SCAM-RESORT",
                            timestampEpochMs = nowMs - 10_000L,
                        ),
                    ),
                )

            assertTrue(MessageLabel.OTP in decisions[otpSmsId]!!.labels)
            assertNotNull(decisions[scamOfferSmsId]!!.phishingBanner)
            assertFalse(decisions[scamOfferSmsId]!!.passbookEligible)

            val otpAudit = db.classificationAuditDao().getByMessageId(otpSmsId)!!
            assertTrue(otpAudit.labelsCsv.split(',').contains(MessageLabel.OTP.name))
            val scamAudit = db.classificationAuditDao().getByMessageId(scamOfferSmsId)!!
            assertTrue(scamAudit.phishingFlagged)
            assertFalse(scamAudit.passbookEligible)
            assertTrue(db.extractedOfferDao().getAllOffersSnapshot().none { it.sourceSmsId == scamOfferSmsId })

            val report = runOtpRetentionCleanupForSms501(nowMs)
            assertEquals(1, report.movedToTrashCount)
        }

    private fun buildIngestor(
        scorer: JointSmsScorer = JointSmsScorer(),
        contactsResolver: ContactsResolver = com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver,
        scamDetector: ScamSignalBoundary =
            com.mysmsapp.privatesms.intelligence.scam
                .DeterministicScamDetector(),
        nowMs: Long = 1_763_100_000_000L,
    ): SqlCipherTelephonySmsBatchIngestor =
        SqlCipherTelephonySmsBatchIngestor(
            scopedInboxRepository = ScopedInboxRepository(database = db, scorer = scorer, passbookRepository = passbookRepository),
            offlinePassbookRepository = passbookRepository,
            scamDetector = scamDetector,
            otpExtractor = DeterministicOtpExtractor(),
            clockMillis = { nowMs },
            contactsResolver = contactsResolver,
            classificationAuditDao = db.classificationAuditDao(),
            extractedOfferDao = db.extractedOfferDao(),
        )

    private fun keywordScamDetector(vararg markers: String): ScamSignalBoundary =
        object : ScamSignalBoundary {
            override fun evaluate(input: ScamEvaluationInput): ScamEvaluationResult =
                if (markers.any { input.body.contains(it) }) {
                    ScamEvaluationResult(
                        severity = ScamSignalSeverity.HIGH,
                        score = 80,
                        signals = listOf(ScamSignalHit(ScamSignalType.RISKY_URL_SHORTENER, 80, "Synthetic scam signal")),
                        summaryReason = "Suspicious scam pattern detected.",
                    )
                } else {
                    ScamEvaluationResult(
                        severity = ScamSignalSeverity.NONE,
                        score = 0,
                        signals = emptyList(),
                        summaryReason = null,
                    )
                }
        }

    private suspend fun seedPreExistingOffer(
        smsId: String,
        timestampMs: Long,
    ) {
        passbookRepository.upsertSmsMessages(
            listOf(
                com.mysmsapp.privatesms.core.model.PassbookSmsRecord(
                    smsId = smsId,
                    senderAddress = "AD-PROMO-P",
                    body = "Use code WIN99 SCAM-RESORT",
                    timestampEpochMillis = timestampMs,
                    simSlot = 0,
                    category = SmsCategory.PROMOTIONS.name,
                ),
            ),
            nowMillis = timestampMs,
        )
        db.extractedOfferDao().upsertAll(
            listOf(
                ExtractedOfferEntity(
                    offerId = "offer-502",
                    sourceSmsId = smsId,
                    senderAddress = "AD-PROMO-P",
                    merchantNormalized = "promo",
                    merchantDisplayName = "Promo",
                    couponCode = "WIN99",
                    discountSummary = "99% off",
                    expiryEpochMillis = null,
                    confidence = 0.9f,
                    status = "ACTIVE",
                    sourceBodyPreview = "Use code WIN99 SCAM-RESORT",
                    receivedAtEpochMillis = timestampMs,
                    createdAtEpochMillis = timestampMs,
                    updatedAtEpochMillis = timestampMs,
                ),
            ),
        )
    }

    private suspend fun runOtpRetentionCleanupForSms501(nowMs: Long): RetentionCleanupReport {
        val retentionStore = RetentionPreferencesStore(db.appMetadataDao())
        retentionStore.setOtpRetention(OtpRetentionWindow.DAYS_1, nowMillis = nowMs)
        val oldTs = nowMs - 48L * 60L * 60L * 1000L
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                protocol = MessageProtocol.SMS,
                providerMessageId = 501L,
                threadId = 10L,
                address = "+919876543210",
                displayTitle = "+919876543210",
                previewSummary = "Use 773399 as your one-time verification code.",
                timestampMillis = oldTs,
                isRead = true,
                storageState = MessageStorageState.PROVIDER_BACKED,
                createdAtMillis = oldTs,
                updatedAtMillis = oldTs,
            ),
        )
        val tempDir =
            java.nio.file.Files
                .createTempDirectory("u1_retention_test")
                .toFile()
        return try {
            val crypto =
                com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto(
                    tempDir,
                    com.mysmsapp.privatesms.core.security
                        .EphemeralAesGcmKeyWrapper(),
                )
            val coordinator =
                RetentionCleanupCoordinator(
                    isSmsRoleHeld = { true },
                    retentionPreferencesStore = retentionStore,
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    classificationAuditDao = db.classificationAuditDao(),
                    starredMessageDao = db.starredMessageDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                    vaultTrashStateMachine = VaultTrashStateMachine(db.vaultTrashDao(), FakeSingleSmsGateway(oldTs), crypto),
                    clockMillis = { nowMs },
                )
            coordinator.runCleanup()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private class FakeSingleSmsGateway(
        private val timestampMs: Long,
    ) : com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway {
        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope =
            SmsEnvelope(
                originalProviderId = providerSmsId,
                originalThreadId = 10L,
                address = "+919876543210",
                body = "Use 773399 as your one-time verification code.",
                dateMillis = timestampMs,
                dateSentMillis = timestampMs,
                smsType = 1,
                read = true,
                seen = true,
                status = -1,
                subId = 0,
            )

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

        override fun openMmsPartInputStream(partId: Long): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = listOf(readSmsEnvelope(501L))

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

        override fun deleteSms(providerSmsId: Long): Boolean = true

        override fun deleteMms(providerPduId: Long): Boolean = true

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage =
            InsertedProviderMessage(providerId = 501L, threadId = 10L, providerUri = "content://sms/501")

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage = InsertedProviderMessage(providerId = 1L, threadId = 10L, providerUri = "content://mms/1")

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String = "content://${protocol.name.lowercase()}/$providerId"
    }

    private fun sampleMessage(
        smsId: String,
        sender: String,
        body: String,
        timestampEpochMs: Long = 1_763_100_000_000L,
        simSlot: Int = 0,
    ): IngestedTelephonyMessage =
        IngestedTelephonyMessage(
            smsId = smsId,
            threadId = 10L,
            senderAddress = sender,
            body = body,
            timestampEpochMs = timestampEpochMs,
            formattedTime = "Now",
            simSlot = simSlot,
            isMms = false,
        )

    private class FakeContactsResolver(
        private val permissionGranted: Boolean,
        private val savedContacts: Map<String, ContactSummary>,
        private val onLookup: (String) -> Unit = {},
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            onLookup(address)
            return savedContacts[address]
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    private class FakeActiveSimProvider(
        private val permissionGranted: Boolean,
        private val activeSims: List<ActiveSimSlot>,
    ) : ActiveSimProvider {
        override fun hasReadPhoneStatePermission(): Boolean = permissionGranted

        override fun getActiveSims(): List<ActiveSimSlot> = if (permissionGranted) activeSims else emptyList()

        override fun getDefaultSmsSubscriptionId(): Int =
            activeSims.firstOrNull()?.subscriptionId ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
    }
}

package com.mysmsapp.privatesms

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.feature.inbox.InboxMessagesRepository
import com.mysmsapp.privatesms.feature.search.MessageSearchRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivacySearchNotificationAndArchitectureTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun inboxSearchAndNotifications_strictlyExcludeVaultOwnedAndTrashOwnedMessages() =
        runTest {
            val provider = SimpleSmsOnlyProvider()
            val s1 = provider.addSms("+919800000010", "Project emerald launch schedule confirmed")
            val s2 = provider.addSms("+919800000020", "Project emerald secret acquisition terms")
            val s3 = provider.addSms("+919800000030", "Project emerald obsolete draft")

            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("files"), EphemeralAesGcmKeyWrapper())
            val dao = db.vaultTrashDao()
            val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
            val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
            val searchRepo = MessageSearchRepository(dao)
            val inboxRepo = InboxMessagesRepository(dao)
            val notificationFilter = MessageNotificationPrivacyFilter(dao)

            reconciler.reconcileWithProvider()
            assertEquals(3, searchRepo.searchFilteredInboxMessagesWithMetadata("emerald").records.size)
            assertEquals(3, inboxRepo.getVisibleInboxMessages().size)

            val meta1 = dao.findByProviderMessage(MessageProtocol.SMS, s1)!!
            val meta2 = dao.findByProviderMessage(MessageProtocol.SMS, s2)!!
            val meta3 = dao.findByProviderMessage(MessageProtocol.SMS, s3)!!

            // Move s2 -> VAULT_OWNED and s3 -> TRASH_OWNED
            stateMachine.lockToVault(listOf(meta2.messageMetaId))
            stateMachine.moveToTrash(listOf(meta3.messageMetaId))

            // Search for shared keyword "emerald" or unique keywords must NEVER return VAULT_OWNED or TRASH_OWNED!
            val emeraldResults = searchRepo.searchFilteredInboxMessagesWithMetadata("emerald").records
            assertEquals(1, emeraldResults.size)
            assertEquals(meta1.messageMetaId, emeraldResults.single().messageMetaId)
            assertTrue(searchRepo.searchFilteredInboxMessagesWithMetadata("acquisition").records.isEmpty())
            assertTrue(searchRepo.searchFilteredInboxMessagesWithMetadata("obsolete").records.isEmpty())

            // Inbox visible list contains only PROVIDER_BACKED
            val visibleInbox = inboxRepo.getVisibleInboxMessages()
            assertEquals(1, visibleInbox.size)
            assertEquals(meta1.messageMetaId, visibleInbox.single().messageMetaId)

            // Notification filter suppresses VAULT_OWNED and TRASH_OWNED
            val updatedMeta1 = dao.getMessageMetaById(meta1.messageMetaId)!!.toDomainModel()
            val updatedMeta2 = dao.getMessageMetaById(meta2.messageMetaId)!!.toDomainModel()
            val updatedMeta3 = dao.getMessageMetaById(meta3.messageMetaId)!!.toDomainModel()
            assertTrue(
                notificationFilter.shouldPostIncomingNotification(
                    threadId = updatedMeta1.threadId,
                    senderAddress = updatedMeta1.address,
                    providerMessageUri = provider.canonicalUri(MessageProtocol.SMS, s1),
                    messageBody = "Project emerald launch schedule confirmed",
                ),
            )
            assertFalse(
                notificationFilter.shouldPostIncomingNotification(
                    threadId = updatedMeta2.threadId,
                    senderAddress = updatedMeta2.address,
                    providerMessageUri = provider.canonicalUri(MessageProtocol.SMS, s2),
                    messageBody = "Project emerald secret acquisition terms",
                ),
            )
            assertFalse(
                notificationFilter.shouldPostIncomingNotification(
                    threadId = updatedMeta3.threadId,
                    senderAddress = updatedMeta3.address,
                    providerMessageUri = provider.canonicalUri(MessageProtocol.SMS, s3),
                    messageBody = "Project emerald obsolete draft",
                ),
            )

            // Restoring s2 and s3 back to PROVIDER_BACKED re-indexes them in FTS search and allows notifications again
            stateMachine.unvaultToInbox(listOf(meta2.messageMetaId))
            stateMachine.restoreFromTrash(listOf(meta3.messageMetaId), MessageStorageState.PROVIDER_BACKED)
            assertEquals(3, searchRepo.searchFilteredInboxMessagesWithMetadata("emerald").records.size)
            assertEquals(1, searchRepo.searchFilteredInboxMessagesWithMetadata("acquisition").records.size)

            val restoredMeta2 = dao.getMessageMetaById(meta2.messageMetaId)!!.toDomainModel()
            val restoredMeta3 = dao.getMessageMetaById(meta3.messageMetaId)!!.toDomainModel()
            assertTrue(
                notificationFilter.shouldPostIncomingNotification(
                    threadId = restoredMeta2.threadId,
                    senderAddress = restoredMeta2.address,
                    providerMessageUri = provider.canonicalUri(MessageProtocol.SMS, restoredMeta2.providerMessageId!!),
                ),
            )
            assertTrue(
                notificationFilter.shouldPostIncomingNotification(
                    threadId = restoredMeta3.threadId,
                    senderAddress = restoredMeta3.address,
                    providerMessageUri = provider.canonicalUri(MessageProtocol.SMS, restoredMeta3.providerMessageId!!),
                ),
            )
        }

    @Test
    fun architectureGuardrails_zeroNetworkCallsOutsideFeatureBackupAndStrictPermissions() {
        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root containing settings.gradle.kts")

        val forbiddenNetworkPatterns =
            listOf(
                Regex("""\bjava\.net\.(URL|HttpURLConnection|Socket|InetAddress)\b"""),
                Regex("""\bjavax\.net\.ssl\.HttpsURLConnection\b"""),
                Regex("""\bokhttp3\."""),
                Regex("""\bretrofit2\."""),
                Regex("""\bio\.ktor\.client\."""),
            )

        val moduleRootsToScan =
            listOf(
                File(repoRoot, "app/src/main"),
                File(repoRoot, "core"),
                File(repoRoot, "feature/onboarding/src/main"),
                File(repoRoot, "feature/inbox/src/main"),
                File(repoRoot, "feature/search/src/main"),
                File(repoRoot, "feature/settings/src/main"),
            )

        val violations = mutableListOf<String>()
        moduleRootsToScan.filter { it.exists() }.forEach { root ->
            root
                .walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.name.endsWith(".gradle.kts")) }
                .filter { "/src/test/" !in it.invariantSeparatorsPath }
                .forEach { file ->
                    val content = file.readText()
                    forbiddenNetworkPatterns.forEach { pattern ->
                        if (pattern.containsMatchIn(content)) {
                            violations += "${file.relativeTo(repoRoot)}: matched ${pattern.pattern}"
                        }
                    }
                }
        }
        assertTrue("Network client code found outside :feature:backup -> $violations", violations.isEmpty())

        // Verify main AndroidManifest.xml hardening & permission allowlist (SPEC.md Sections 5.2, 5.3, 7)
        val mainManifest = File(repoRoot, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(mainManifest.contains("""android:allowBackup="false""""))
        assertTrue(mainManifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
        assertFalse(
            "Main manifest must NOT declare INTERNET so offline flavor stays network-free",
            mainManifest.contains("android.permission.INTERNET"),
        )

        val allowedPermissions =
            setOf(
                "android.permission.READ_SMS",
                "android.permission.SEND_SMS",
                "android.permission.RECEIVE_SMS",
                "android.permission.RECEIVE_MMS",
                "android.permission.RECEIVE_WAP_PUSH",
                "android.permission.READ_CONTACTS",
                "android.permission.READ_PHONE_STATE",
                "android.permission.READ_PHONE_NUMBERS",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.SCHEDULE_EXACT_ALARM",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                "android.permission.VIBRATE",
                "android.permission.USE_BIOMETRIC",
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.FOREGROUND_SERVICE",
            )
        val declaredPermissions =
            Regex("""<uses-permission\b([^>]*)>""")
                .findAll(mainManifest)
                .map { it.groupValues[1] }
                .filterNot { attrs -> attrs.contains("""tools:node="remove"""") }
                .mapNotNull { attrs -> Regex("""android:name="([^"]+)"""").find(attrs)?.groupValues?.get(1) }
                .toList()
        val unapproved = declaredPermissions.filter { it !in allowedPermissions }
        assertTrue("Unapproved Android permissions declared: $unapproved", unapproved.isEmpty())
    }
}

private class SimpleSmsOnlyProvider : TelephonyProviderGateway {
    private var seq = 1L
    private val map = linkedMapOf<Long, SmsEnvelope>()

    fun addSms(
        address: String,
        body: String,
    ): Long {
        val id = seq++
        map[id] =
            SmsEnvelope(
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

    override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = map[providerSmsId]

    override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = null

    override fun openMmsPartInputStream(partId: Long): InputStream = error("Unused")

    override fun listAllSmsEnvelopes(): List<SmsEnvelope> = map.values.toList()

    override fun listAllMmsRecords(): List<ProviderMmsRecord> = emptyList()

    override fun deleteSms(providerSmsId: Long): Boolean = map.remove(providerSmsId) != null

    override fun deleteMms(providerPduId: Long): Boolean = false

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        val id = seq++
        map[id] = envelope.copy(originalProviderId = id)
        return InsertedProviderMessage(id, envelope.originalThreadId, "content://sms/$id")
    }

    override fun insertMms(
        envelope: com.mysmsapp.privatesms.core.model.MmsEnvelope,
        writeBinaryPart: (com.mysmsapp.privatesms.core.model.MmsPartEntry, OutputStream) -> Unit,
    ): InsertedProviderMessage = error("Unused")

    override fun canonicalUri(
        protocol: MessageProtocol,
        providerId: Long,
    ): String = "content://sms/$providerId"
}

package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN889VaultThreadHydrationBatchTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun loadArchivedVaultThreadContent_matchesSingleMessageLoaderExactly() =
        runBlocking {
            val countingDao = CountingVaultTrashDao(db.vaultTrashDao())
            val sms1 = WaveN889Fixture.seedArchivedSms(countingDao, threadId = 10L, index = 1)
            val sms2 = WaveN889Fixture.seedArchivedSms(countingDao, threadId = 10L, index = 2, blankAddress = true)
            val mms1 = WaveN889Fixture.seedArchivedMms(countingDao, threadId = 10L, index = 1, includeEncryptedImage = true)
            val mms2 = WaveN889Fixture.seedArchivedMms(countingDao, threadId = 10L, index = 2, dateSeconds = 0L)
            val items = listOf(sms1, sms2, mms1, mms2)

            val expected = items.associate { item -> item.messageMetaId to loadArchivedVaultMessageContent(countingDao, item) }
            countingDao.resetCounts()

            val actual = loadArchivedVaultThreadContent(countingDao, items)

            assertEquals(expected, actual)
            assertEquals(0, countingDao.singleSmsQueries.get())
            assertEquals(0, countingDao.singleMmsPduQueries.get())
            assertEquals(0, countingDao.singleMmsAddrQueries.get())
            assertEquals(0, countingDao.singleMmsPartQueries.get())
            assertEquals(1, countingDao.batchSmsChunkQueries.get())
            assertEquals(1, countingDao.batchMmsPduChunkQueries.get())
            assertEquals(1, countingDao.batchMmsAddrChunkQueries.get())
            assertEquals(1, countingDao.batchMmsPartChunkQueries.get())
        }

    @Test
    fun loadArchivedVaultThreadContent_chunksAt500MmsWithZeroSmsQueries() =
        runBlocking {
            val countingDao = CountingVaultTrashDao(db.vaultTrashDao())
            val mmsItems = (1..505).map { idx -> WaveN889Fixture.seedArchivedMms(countingDao, threadId = 20L, index = idx) }
            countingDao.resetCounts()

            val loaded = loadArchivedVaultThreadContent(countingDao, mmsItems)

            assertEquals(505, loaded.size)
            assertEquals(0, countingDao.singleSmsQueries.get())
            assertEquals(0, countingDao.batchSmsChunkQueries.get())
            assertEquals(0, countingDao.singleMmsPduQueries.get())
            assertEquals(2, countingDao.batchMmsPduChunkQueries.get())
            assertEquals(2, countingDao.batchMmsAddrChunkQueries.get())
            assertEquals(2, countingDao.batchMmsPartChunkQueries.get())
            assertEquals("MMS body #505 part A\n\nMMS body #505 part B", loaded.getValue(mmsItems.last().messageMetaId).bodyText)
        }

    @Test
    fun routeThreadOpen_skipsSmsQueriesBatchesMmsAndSurvivesParentRecomposition() {
        val countingDao = CountingVaultTrashDao(db.vaultTrashDao())
        val seeded =
            runBlocking {
                val sms = (1..4).map { idx -> WaveN889Fixture.seedArchivedSms(countingDao, threadId = 30L, index = idx) }
                val mms = (1..3).map { idx -> WaveN889Fixture.seedArchivedMms(countingDao, threadId = 30L, index = idx) }
                sms + mms
            }
        val latestMetaId = seeded.maxBy { it.timestampMillis }.messageMetaId
        var parentTick by mutableIntStateOf(0)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

        setRouteContent(countingDao = countingDao, authSession = authSession, appNameProvider = { "MySMSApp $parentTick" })
        unlockAndOpenThread(latestMetaId)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("MMS body #3 part A", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Full SMS body #4").assertIsDisplayed()
        composeRule.onNodeWithText("MMS body #3 part A\n\nMMS body #3 part B").assertIsDisplayed()

        assertEquals(0, countingDao.singleSmsQueries.get())
        assertEquals(0, countingDao.batchSmsChunkQueries.get())
        assertEquals(0, countingDao.singleMmsPduQueries.get())
        assertEquals(0, countingDao.singleMmsAddrQueries.get())
        assertEquals(0, countingDao.singleMmsPartQueries.get())
        assertEquals(1, countingDao.batchMmsPduChunkQueries.get())
        assertEquals(1, countingDao.batchMmsAddrChunkQueries.get())
        assertEquals(1, countingDao.batchMmsPartChunkQueries.get())
        val initialObserveCount = countingDao.observeSmsEnvelopeSubscriptions.get()
        assertEquals(1, initialObserveCount)

        // Trigger multiple unrelated parent recompositions in VaultAndRecycleBinStatefulRoute
        repeat(3) {
            parentTick += 1
            composeRule.waitForIdle()
        }
        assertEquals(initialObserveCount, countingDao.observeSmsEnvelopeSubscriptions.get())
        assertEquals(1, countingDao.batchMmsPduChunkQueries.get())
        assertEquals(1, countingDao.batchMmsAddrChunkQueries.get())
        assertEquals(1, countingDao.batchMmsPartChunkQueries.get())
    }

    @Test
    fun routeSmsOnlyThread_executesZeroReaderQueries() {
        val countingDao = CountingVaultTrashDao(db.vaultTrashDao())
        val seeded =
            runBlocking {
                (1..5).map { idx -> WaveN889Fixture.seedArchivedSms(countingDao, threadId = 40L, index = idx) }
            }
        val latestMetaId = seeded.maxBy { it.timestampMillis }.messageMetaId
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

        setRouteContent(countingDao = countingDao, authSession = authSession)
        unlockAndOpenThread(latestMetaId)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Full SMS body #5").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, countingDao.singleSmsQueries.get())
        assertEquals(0, countingDao.batchSmsChunkQueries.get())
        assertEquals(0, countingDao.batchMmsPduChunkQueries.get())
        assertEquals(0, countingDao.batchMmsAddrChunkQueries.get())
        assertEquals(0, countingDao.batchMmsPartChunkQueries.get())
        assertEquals(1, countingDao.observeSmsEnvelopeSubscriptions.get())
    }

    @Test
    fun managementScreen_withoutEnvelopeObserver_fallsBackToBatchSmsAndStaysStableOnRecomposition() {
        val countingDao = CountingVaultTrashDao(db.vaultTrashDao())
        val seeded =
            runBlocking {
                (1..3).map { idx -> WaveN889Fixture.seedArchivedSms(countingDao, threadId = 50L, index = idx) }
            }
        val latestMetaId = seeded.maxBy { it.timestampMillis }.messageMetaId
        var unlocked by mutableStateOf(true)
        var recompositionTick by mutableIntStateOf(0)
        val batchCalls = AtomicInteger(0)

        composeRule.setContent {
            val currentTick = recompositionTick
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = unlocked,
                    vaultMessages = seeded,
                    appName = "Vault $currentTick",
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    onObserveThreadSmsEnvelopes = null,
                    onLoadThreadReaderContent = { items ->
                        batchCalls.incrementAndGet()
                        loadArchivedVaultThreadContent(countingDao, items)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_$latestMetaId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Full SMS body #3").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, batchCalls.get())
        assertEquals(0, countingDao.singleSmsQueries.get())
        assertEquals(1, countingDao.batchSmsChunkQueries.get())

        // Recreate unremembered lambda via parent recomposition -> must not restart batch loader
        recompositionTick += 1
        composeRule.waitForIdle()
        assertEquals(1, batchCalls.get())

        // Locking clears thread without calling loader
        unlocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertDoesNotExist()
        assertEquals(1, batchCalls.get())
    }

    @Test
    fun routeBatchLoadFailure_reportsVaultReaderLoadErrorFeedback() {
        val countingDao = CountingVaultTrashDao(db.vaultTrashDao(), failBatchMms = true)
        val mms =
            runBlocking {
                WaveN889Fixture.seedArchivedMms(countingDao, threadId = 60L, index = 1)
            }
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expectedError = context.getString(R.string.vault_error_reader_load_failed)

        setRouteContent(countingDao = countingDao, authSession = authSession)
        unlockAndOpenThread(mms.messageMetaId)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(expectedError).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(expectedError).assertIsDisplayed()
    }

    private fun setRouteContent(
        countingDao: CountingVaultTrashDao,
        authSession: VaultAuthSessionManager,
        appNameProvider: () -> String = { "MySMSApp" },
    ) {
        val provider = UiTestTelephonyProvider()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n889_${System.nanoTime()}"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(countingDao, provider, crypto)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = countingDao,
                    authSessionManager = authSession,
                    roleController = DefaultSmsRoleController(context),
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                    appName = appNameProvider(),
                )
            }
        }
    }

    private fun unlockAndOpenThread(latestMetaId: Long) {
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_$latestMetaId").performClick()
        composeRule.waitForIdle()
    }
}

private class CountingVaultTrashDao(
    private val delegate: VaultTrashDao,
    private val failBatchMms: Boolean = false,
) : VaultTrashDao by delegate {
    val singleSmsQueries = AtomicInteger(0)
    val batchSmsChunkQueries = AtomicInteger(0)
    val singleMmsPduQueries = AtomicInteger(0)
    val batchMmsPduChunkQueries = AtomicInteger(0)
    val singleMmsAddrQueries = AtomicInteger(0)
    val batchMmsAddrChunkQueries = AtomicInteger(0)
    val singleMmsPartQueries = AtomicInteger(0)
    val batchMmsPartChunkQueries = AtomicInteger(0)
    val observeSmsEnvelopeSubscriptions = AtomicInteger(0)

    fun resetCounts() {
        singleSmsQueries.set(0)
        batchSmsChunkQueries.set(0)
        singleMmsPduQueries.set(0)
        batchMmsPduChunkQueries.set(0)
        singleMmsAddrQueries.set(0)
        batchMmsAddrChunkQueries.set(0)
        singleMmsPartQueries.set(0)
        batchMmsPartChunkQueries.set(0)
        observeSmsEnvelopeSubscriptions.set(0)
    }

    override suspend fun getArchivedSms(messageMetaId: Long): ArchivedSmsEnvelopeEntity? {
        singleSmsQueries.incrementAndGet()
        return delegate.getArchivedSms(messageMetaId)
    }

    override suspend fun getArchivedSmsByIds(messageMetaIds: List<Long>): List<ArchivedSmsEnvelopeEntity> {
        if (messageMetaIds.isEmpty()) return emptyList()
        return messageMetaIds.distinct().chunked(500).flatMap { chunk ->
            batchSmsChunkQueries.incrementAndGet()
            delegate.getArchivedSmsByIdsChunk(chunk)
        }
    }

    override suspend fun getArchivedMmsPdu(messageMetaId: Long): ArchivedMmsPduEntity? {
        singleMmsPduQueries.incrementAndGet()
        return delegate.getArchivedMmsPdu(messageMetaId)
    }

    override suspend fun getArchivedMmsPdusByIds(messageMetaIds: List<Long>): List<ArchivedMmsPduEntity> {
        if (failBatchMms) throw IOException("Simulated SQLCipher batch read failure")
        if (messageMetaIds.isEmpty()) return emptyList()
        return messageMetaIds.distinct().chunked(500).flatMap { chunk ->
            batchMmsPduChunkQueries.incrementAndGet()
            delegate.getArchivedMmsPdusByIdsChunk(chunk)
        }
    }

    override suspend fun getArchivedMmsAddrs(messageMetaId: Long): List<ArchivedMmsAddrEntity> {
        singleMmsAddrQueries.incrementAndGet()
        return delegate.getArchivedMmsAddrs(messageMetaId)
    }

    override suspend fun getArchivedMmsAddrsByIds(messageMetaIds: List<Long>): List<ArchivedMmsAddrEntity> {
        if (messageMetaIds.isEmpty()) return emptyList()
        return messageMetaIds.distinct().chunked(500).flatMap { chunk ->
            batchMmsAddrChunkQueries.incrementAndGet()
            delegate.getArchivedMmsAddrsByIdsChunk(chunk)
        }
    }

    override suspend fun getArchivedMmsParts(messageMetaId: Long): List<ArchivedMmsPartEntity> {
        singleMmsPartQueries.incrementAndGet()
        return delegate.getArchivedMmsParts(messageMetaId)
    }

    override suspend fun getArchivedMmsPartsByIds(messageMetaIds: List<Long>): List<ArchivedMmsPartEntity> {
        if (messageMetaIds.isEmpty()) return emptyList()
        return messageMetaIds.distinct().chunked(500).flatMap { chunk ->
            batchMmsPartChunkQueries.incrementAndGet()
            delegate.getArchivedMmsPartsByIdsChunk(chunk)
        }
    }

    override fun observeArchivedSmsForVaultThread(
        threadId: Long,
        normalizedAddress: String,
    ): Flow<List<ArchivedSmsEnvelopeEntity>> {
        observeSmsEnvelopeSubscriptions.incrementAndGet()
        return delegate.observeArchivedSmsForVaultThread(threadId, normalizedAddress)
    }
}

private object WaveN889Fixture {
    suspend fun seedArchivedSms(
        dao: VaultTrashDao,
        threadId: Long,
        index: Int,
        blankAddress: Boolean = false,
    ): MessageMetaRecord {
        val ts = 1_750_000_000_000L + index * 1_000L
        val address = "+1555000${threadId.toString().padStart(4, '0')}"
        val entity =
            MessageMetaEntity(
                threadId = threadId,
                address = address,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                timestampMillis = ts,
                isRead = true,
                displayTitle = "Vault Thread $threadId",
                previewSummary = "Truncated SMS #$index",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
                createdAtMillis = ts,
                updatedAtMillis = ts,
            )
        val metaId = dao.insertMessageMeta(entity)
        dao.upsertArchivedSms(
            ArchivedSmsEnvelopeEntity(
                messageMetaId = metaId,
                originalProviderId = metaId,
                originalThreadId = threadId,
                address = if (blankAddress) "" else address,
                body = "Full SMS body #$index",
                dateMillis = ts + 500L,
                dateSentMillis = ts,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                read = true,
                seen = true,
                status = Telephony.Sms.STATUS_NONE,
                subject = if (index % 2 == 0) "SMS Subject #$index" else "   ",
                serviceCenter = null,
                protocolId = null,
                replyPathPresent = false,
                locked = false,
                subId = 1,
                errorCode = 0,
                creator = null,
                person = null,
            ),
        )
        return entity.copy(messageMetaId = metaId).toDomainModel()
    }

    suspend fun seedArchivedMms(
        dao: VaultTrashDao,
        threadId: Long,
        index: Int,
        dateSeconds: Long = 1_750_001_000L + index,
        includeEncryptedImage: Boolean = false,
    ): MessageMetaRecord {
        val ts = 1_750_001_000_000L + index * 1_000L
        val address = "+1555000${threadId.toString().padStart(4, '0')}"
        val entity =
            MessageMetaEntity(
                threadId = threadId,
                address = address,
                protocol = MessageProtocol.MMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                timestampMillis = ts,
                isRead = true,
                displayTitle = "Vault Thread $threadId",
                previewSummary = "Truncated MMS #$index",
                attachmentCount = if (includeEncryptedImage) 1 else 0,
                mmsPhotoCount = if (includeEncryptedImage) 1 else 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
                createdAtMillis = ts,
                updatedAtMillis = ts,
            )
        val metaId = dao.insertMessageMeta(entity)
        dao.upsertArchivedMmsPdu(buildMmsPdu(metaId, threadId, index, dateSeconds))
        dao.insertArchivedMmsAddrs(
            listOf(
                ArchivedMmsAddrEntity(messageMetaId = metaId, seqOrder = 0, address = " ", addrType = 137, charset = 106),
                ArchivedMmsAddrEntity(messageMetaId = metaId, seqOrder = 1, address = address, addrType = 137, charset = 106),
            ),
        )
        dao.insertArchivedMmsParts(buildMmsParts(metaId, index, includeEncryptedImage))
        return entity.copy(messageMetaId = metaId).toDomainModel()
    }

    private fun buildMmsPdu(
        metaId: Long,
        threadId: Long,
        index: Int,
        dateSeconds: Long,
    ): ArchivedMmsPduEntity =
        ArchivedMmsPduEntity(
            messageMetaId = metaId,
            originalPduId = metaId,
            originalThreadId = threadId,
            msgBox = 1,
            dateSeconds = dateSeconds,
            dateSentSeconds = 0L,
            read = true,
            seen = true,
            messageIdHeader = null,
            subject = "MMS Subject #$index",
            subjectCharset = 106,
            contentType = "application/vnd.wap.multipart.related",
            contentLocation = null,
            expiry = null,
            messageClass = null,
            pduMessageType = 132,
            mmsVersion = 18,
            messageSize = 2048L,
            priority = 129,
            readReport = null,
            reportAllowed = null,
            responseStatus = null,
            status = null,
            transactionId = null,
            retrieveStatus = null,
            retrieveText = null,
            retrieveTextCharset = null,
            readStatus = null,
            contentClass = null,
            responseText = null,
            deliveryTime = null,
            deliveryReport = null,
            locked = false,
            subId = 1,
            textOnly = false,
            creator = null,
        )

    private fun buildMmsParts(
        metaId: Long,
        index: Int,
        includeEncryptedImage: Boolean,
    ): List<ArchivedMmsPartEntity> =
        buildList {
            add(buildTextPart(metaId, seqOrder = 0, contentType = "application/smil", name = "smil.xml", text = "<smil/>"))
            add(buildTextPart(metaId, seqOrder = 1, contentType = "text/plain", text = "MMS body #$index part A"))
            add(buildTextPart(metaId, seqOrder = 2, contentType = "text/plain", text = "MMS body #$index part B"))
            if (includeEncryptedImage) {
                add(buildEncryptedImagePart(metaId, index))
            }
        }

    private fun buildTextPart(
        metaId: Long,
        seqOrder: Int,
        contentType: String,
        name: String? = null,
        text: String,
    ): ArchivedMmsPartEntity =
        ArchivedMmsPartEntity(
            messageMetaId = metaId,
            seqOrder = seqOrder,
            seq = seqOrder,
            contentType = contentType,
            name = name,
            charset = 106,
            contentDisposition = null,
            fileName = null,
            contentId = null,
            contentLocation = null,
            contentTransferEncoding = null,
            textContent = text,
            originalPartId = seqOrder + 1L,
            encryptedFileRelativePath = null,
            plaintextSha256 = null,
            ciphertextSha256 = null,
            plaintextByteSize = null,
            associatedData = null,
        )

    private fun buildEncryptedImagePart(
        metaId: Long,
        index: Int,
    ): ArchivedMmsPartEntity =
        ArchivedMmsPartEntity(
            messageMetaId = metaId,
            seqOrder = 3,
            seq = 3,
            contentType = "image/jpeg",
            name = "photo_$index.jpg",
            charset = null,
            contentDisposition = null,
            fileName = "photo_$index.jpg",
            contentId = null,
            contentLocation = null,
            contentTransferEncoding = null,
            textContent = null,
            originalPartId = 4L,
            encryptedFileRelativePath = "vault_attachments/photo_$index.tink",
            plaintextSha256 = "abc123",
            ciphertextSha256 = "def456",
            plaintextByteSize = 4096L,
            associatedData = "aad_$index",
        )
}

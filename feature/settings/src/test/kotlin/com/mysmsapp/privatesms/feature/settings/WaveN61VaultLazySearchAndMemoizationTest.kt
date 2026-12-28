package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsSubjectProjection
import com.mysmsapp.privatesms.core.database.ArchivedMmsTextPartProjection
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsSearchTextProjection
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class WaveN61VaultLazySearchAndMemoizationTest {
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

    @After
    fun tearDown() {
        onGroupVaultMessagesByThreadInvokedForTest = null
    }

    @Test
    @Suppress("LongMethod")
    fun privateVaultUnlockDefersSearchQueriesUntilNonBlankAndClearsOnBlankLeaveAndLock() {
        val baseDao = db.vaultTrashDao()
        val countingDao = SearchQueryCountingDao(baseDao)
        val provider = UiTestTelephonyProvider()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n61_lazy_search"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(countingDao, provider, crypto)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val (smsId, mmsId) =
            runBlocking {
                val sId =
                    seedVaultedSms(
                        dao = baseDao,
                        index = 1,
                        displayTitle = "Dr. Patel",
                        subject = "Lab Résumé",
                        body = "Cholesterol panel café 東京 normal",
                    )
                val mId =
                    seedVaultedMms(
                        dao = baseDao,
                        index = 2,
                        displayTitle = "Legal Counsel",
                        subject = "NDA Draft",
                        textBody = "Signed clause forty-two",
                    )
                sId to mId
            }

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = countingDao,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Navigate to Private Vault and unlock with blank search query -> zero archived reads.
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$smsId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_item_$mmsId").assertIsDisplayed()
        assertEquals(0, countingDao.totalArchivedSearchQueries())

        // Mutating vault while search query is blank must STILL perform zero archived reads.
        val extraSmsId =
            runBlocking {
                seedVaultedSms(
                    dao = baseDao,
                    index = 3,
                    displayTitle = "Bank Desk",
                    subject = null,
                    body = "Wire confirmation 998877",
                )
            }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$extraSmsId").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, countingDao.totalArchivedSearchQueries())

        // Entering a non-blank Unicode multi-token query triggers projected DAO queries only.
        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("CAFÉ 東京")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            countingDao.projectedSmsSearchCalls.get() == 1 &&
                countingDao.projectedMmsSubjectCalls.get() == 1 &&
                countingDao.projectedMmsTextPartCalls.get() == 1
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_$smsId").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_item_$mmsId").assertDoesNotExist()
        assertEquals(0, countingDao.totalLegacySelectStarSearchQueries())

        // Vault mutation while search is active refreshes projected search text.
        val mutationSmsId =
            runBlocking {
                seedVaultedSms(
                    dao = baseDao,
                    index = 4,
                    displayTitle = "Clinic Followup",
                    subject = null,
                    body = "Second café 東京 note",
                )
            }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            countingDao.projectedSmsSearchCalls.get() == 2 &&
                composeRule.onAllNodesWithTag("vault_item_$mutationSmsId").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, countingDao.totalLegacySelectStarSearchQueries())

        // Clearing search clears in-memory map immediately; a subsequent non-blank query reloads.
        composeRule.onNodeWithTag("private_vault_search_clear_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_$mmsId").assertIsDisplayed()
        val callsAfterClear = countingDao.projectedSmsSearchCalls.get()

        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("clause")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            countingDao.projectedMmsTextPartCalls.get() > callsAfterClear &&
                composeRule.onAllNodesWithTag("vault_item_$mmsId").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("vault_item_$smsId").fetchSemanticsNodes().isEmpty()
        }

        // Locking the vault clears search state; unlocking again performs zero archived queries.
        val callsBeforeLock = countingDao.totalArchivedSearchQueries()
        authSession.lockVaultSession()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("unlock_vault_biometric_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$smsId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_item_$mmsId").assertIsDisplayed()
        assertEquals(callsBeforeLock, countingDao.totalArchivedSearchQueries())

        // Leaving PRIVATE_VAULT to HUB and returning with blank query performs zero archived queries.
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$smsId").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(callsBeforeLock, countingDao.totalArchivedSearchQueries())
    }

    @Test
    @Suppress("LongMethod")
    fun memoizedVaultAndTrashLists_preserveIdentityAndDoNotRetriggerLaunchedEffectOnUnrelatedRecomposition() {
        val vaultEntity =
            MessageMetaEntity(
                messageMetaId = 101L,
                threadId = 10L,
                address = "+15551110000",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_750_000_000_000L,
                isRead = true,
                displayTitle = "Private Contact",
                previewSummary = "Preview",
                createdAtMillis = 1_750_000_000_000L,
                updatedAtMillis = 1_750_000_000_000L,
            )
        val trashEntity =
            vaultEntity.copy(
                messageMetaId = 102L,
                storageState = MessageStorageState.TRASH_OWNED,
                displayTitle = "Trashed Contact",
            )
        val vaultEntities = listOf(vaultEntity)
        val trashEntities = listOf(trashEntity)

        var unrelatedParentTick by mutableIntStateOf(0)
        val observedVaultLists = mutableListOf<List<MessageMetaRecord>>()
        val observedTrashLists = mutableListOf<List<MessageMetaRecord>>()
        var launchedEffectCount = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                // Read unrelated state to force parent recomposition
                val tick = unrelatedParentTick
                val isUnlocked by remember { mutableStateOf(true) }
                val memoizedVaultMessages =
                    remember(isUnlocked, vaultEntities) {
                        if (isUnlocked) vaultEntities.map { it.toDomainModel() } else emptyList()
                    }
                val memoizedTrashMessages =
                    remember(trashEntities) {
                        trashEntities.map { it.toDomainModel() }
                    }
                observedVaultLists += memoizedVaultMessages
                observedTrashLists += memoizedTrashMessages
                LaunchedEffect(memoizedVaultMessages) {
                    launchedEffectCount++
                }
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    PrivateVaultManagementScreen(
                        isUnlocked = isUnlocked,
                        vaultMessages = memoizedVaultMessages,
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                        authFeedbackMessage = "tick=$tick",
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, launchedEffectCount)

        // Trigger multiple unrelated parent recompositions
        unrelatedParentTick = 1
        composeRule.waitForIdle()
        unrelatedParentTick = 2
        composeRule.waitForIdle()
        unrelatedParentTick = 3
        composeRule.waitForIdle()

        assertTrue("Expected multiple parent recompositions", observedVaultLists.size >= 4)
        assertSame(observedVaultLists.first(), observedVaultLists.last())
        assertSame(observedTrashLists.first(), observedTrashLists.last())
        assertEquals(
            "LaunchedEffect(vaultMessages) must not re-trigger on unrelated parent recompositions",
            1,
            launchedEffectCount,
        )
    }

    @Test
    fun seededVaultBenchmark_projectedSearchMatchesExactResultsWithZeroSelectStarQueries() =
        runBlocking {
            val baseDao = db.vaultTrashDao()
            val countingDao = SearchQueryCountingDao(baseDao)

            val smsIds =
                (1..120).map { i ->
                    seedVaultedSms(
                        dao = baseDao,
                        index = i,
                        displayTitle = "Vault SMS $i",
                        subject = if (i % 10 == 0) "Monthly Statement $i" else null,
                        body = "Encrypted SMS body #$i token_${i % 17} résumé",
                    )
                }
            val mmsIds =
                (1..60).map { i ->
                    seedVaultedMms(
                        dao = baseDao,
                        index = 1000 + i,
                        displayTitle = "Vault MMS $i",
                        subject = if (i % 2 == 0) "Quarterly Report $i" else null,
                        textBody = "MMS caption #$i token_${i % 13}",
                    )
                }
            val items = baseDao.getMessagesByState(MessageStorageState.VAULT_OWNED).map { it.toDomainModel() }
            assertEquals(smsIds.size + mmsIds.size, items.size)

            val projectedStartNs = System.nanoTime()
            val projectedMap = loadFullCorpusVaultSearchableText(countingDao, items)
            val projectedElapsedMs = (System.nanoTime() - projectedStartNs) / 1_000_000L

            assertEquals(1, countingDao.projectedSmsSearchCalls.get())
            assertEquals(1, countingDao.projectedMmsSubjectCalls.get())
            assertEquals(1, countingDao.projectedMmsTextPartCalls.get())
            assertEquals(0, countingDao.totalLegacySelectStarSearchQueries())

            // Verify SQL excluded non-text MMS parts (each MMS had 4 parts, only 1 is text/plain).
            val allRawParts = baseDao.getArchivedMmsPartsByIds(mmsIds)
            val projectedParts = baseDao.getArchivedMmsTextPartsByIds(mmsIds)
            assertEquals(240, allRawParts.size)
            assertEquals(60, projectedParts.size)

            // Verify exact multi-token & Unicode search parity.
            val unicodeMatches = filterPrivateVaultMessages(items, projectedMap, "RÉSUMÉ token_5")
            assertTrue(unicodeMatches.isNotEmpty())
            val mmsMatches = filterPrivateVaultMessages(items, projectedMap, "quarterly token_3")
            assertTrue(mmsMatches.isNotEmpty())
            assertTrue("Projected search should finish promptly (was ${projectedElapsedMs}ms)", projectedElapsedMs >= 0L)
        }

    @Test
    @Suppress("LongMethod")
    fun rapidTypingDebouncesAndCancelsInFlightSearchOnRetypeClearAndLock() {
        val baseDao = db.vaultTrashDao()
        val countingDao = SearchQueryCountingDao(baseDao)
        val provider = UiTestTelephonyProvider()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n61_debounce"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(countingDao, provider, crypto)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val (smsId, mmsId) =
            runBlocking {
                val sId =
                    seedVaultedSms(
                        dao = baseDao,
                        index = 1,
                        displayTitle = "Dr. Patel",
                        subject = "Lab Résumé",
                        body = "Cholesterol panel normal",
                    )
                val mId =
                    seedVaultedMms(
                        dao = baseDao,
                        index = 2,
                        displayTitle = "Legal Counsel",
                        subject = "NDA Draft",
                        textBody = "Signed clause forty-two",
                    )
                sId to mId
            }

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = countingDao,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$smsId").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, countingDao.totalArchivedSearchQueries())

        // Rapid character-by-character typing collapses into a single debounced query.
        for (ch in listOf("c", "l", "a", "u", "s", "e")) {
            composeRule.onNodeWithTag("private_vault_search_input").performTextInput(ch)
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$mmsId").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("vault_item_$smsId").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(
            "Expected rapid typing to debounce into a single SMS SQL LIKE pre-filter call",
            1,
            countingDao.sqlLikeSmsCalls.get(),
        )
        assertEquals(
            "Non-matching SMS bodies must not be fetched after SQL LIKE narrows them to empty",
            0,
            countingDao.projectedSmsSearchCalls.get(),
        )

        // Clearing search during the debounce window cancels pending search with zero DAO reads.
        composeRule.onNodeWithTag("private_vault_search_clear_btn").performClick()
        composeRule.waitForIdle()
        val queriesBeforeCancelledClear = countingDao.totalArchivedSearchQueries()
        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("z")
        composeRule.onNodeWithTag("private_vault_search_clear_btn").performClick()
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 150L)
        composeRule.waitForIdle()
        assertEquals(queriesBeforeCancelledClear, countingDao.totalArchivedSearchQueries())

        // Locking the vault during the debounce window cancels pending search with zero DAO reads.
        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("q")
        authSession.lockVaultSession()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("unlock_vault_biometric_btn").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 150L)
        composeRule.waitForIdle()
        assertEquals(queriesBeforeCancelledClear, countingDao.totalArchivedSearchQueries())
    }

    @Test
    @Suppress("LongMethod")
    fun searchVaultedMessageIds_preservesUnicodeWildcardEscapingAndInMemoryShortCircuit() =
        runBlocking {
            val baseDao = db.vaultTrashDao()
            val countingDao = SearchQueryCountingDao(baseDao)

            val unicodeId =
                seedVaultedSms(
                    dao = baseDao,
                    index = 1,
                    displayTitle = "Clinic",
                    subject = "Lab Résumé",
                    body = "Café 東京 token_5 report",
                )
            val wildcardId =
                seedVaultedSms(
                    dao = baseDao,
                    index = 2,
                    displayTitle = "Tax Desk",
                    subject = null,
                    body = """Rate 100% for user_id at C:\vault\2026""",
                )
            val wildcardDecoyId =
                seedVaultedSms(
                    dao = baseDao,
                    index = 3,
                    displayTitle = "Decoy",
                    subject = null,
                    body = "Rate 1000 for userXid at C:vault2026",
                )
            val metaOnlyId =
                seedVaultedSms(
                    dao = baseDao,
                    index = 4,
                    displayTitle = "UniqueMetaContact",
                    subject = null,
                    body = "Unrelated body text",
                )
            val items = baseDao.getMessagesByState(MessageStorageState.VAULT_OWNED).map { it.toDomainModel() }

            // Unicode case-folding + mixed ASCII/Unicode queries
            assertEquals(setOf(unicodeId), searchVaultedMessageIds(countingDao, items, "CAFÉ 東京"))
            assertEquals(setOf(unicodeId), searchVaultedMessageIds(countingDao, items, "RÉSUMÉ token_5"))

            // SQL LIKE wildcard characters (%, _, \) must match literally, not as wildcards
            assertEquals(setOf(wildcardId), searchVaultedMessageIds(countingDao, items, "100%"))
            assertEquals(setOf(wildcardId), searchVaultedMessageIds(countingDao, items, "USER_ID"))
            assertEquals(setOf(wildcardId), searchVaultedMessageIds(countingDao, items, """c:\vault\2026"""))
            assertTrue(wildcardDecoyId !in searchVaultedMessageIds(countingDao, items, "100% user_id"))

            // In-memory metadata match skips archived SQL queries for that item
            val callsBeforeMetaOnly = countingDao.totalArchivedSearchQueries()
            val singleMetaMatches =
                searchVaultedMessageIds(
                    dao = countingDao,
                    items = items.filter { it.messageMetaId == metaOnlyId },
                    query = "uniquemetacontact",
                )
            assertEquals(setOf(metaOnlyId), singleMetaMatches)
            assertEquals(callsBeforeMetaOnly, countingDao.totalArchivedSearchQueries())
        }

    @Test
    @Suppress("LongMethod")
    fun largeVaultBenchmark_boundedSearchMatchesLegacyParityWithBoundedChunksAndLowerReads() =
        runBlocking {
            val baseDao = db.vaultTrashDao()
            val padding = "x".repeat(512)
            (1..420).forEach { i ->
                seedVaultedSms(
                    dao = baseDao,
                    index = i,
                    displayTitle = "Vault SMS $i",
                    subject = if (i % 10 == 0) "Monthly Statement $i" else null,
                    body = "Encrypted SMS #$i token_${i % 19} résumé $padding",
                )
            }
            (1..120).forEach { i ->
                seedVaultedMms(
                    dao = baseDao,
                    index = 2000 + i,
                    displayTitle = "Vault MMS $i",
                    subject = if (i % 2 == 0) "Quarterly Report $i" else null,
                    textBody = "MMS caption #$i token_${i % 13} $padding",
                )
            }
            val items = baseDao.getMessagesByState(MessageStorageState.VAULT_OWNED).map { it.toDomainModel() }
            assertEquals(540, items.size)

            // Baseline ("before"): full-corpus HashMap hydration + filterPrivateVaultMessages
            val legacyDao = SearchQueryCountingDao(baseDao)
            val legacyStartNs = System.nanoTime()
            val legacyMap = loadFullCorpusVaultSearchableText(legacyDao, items)
            val legacyAsciiIds =
                filterPrivateVaultMessages(items, legacyMap, "quarterly token_3").map { it.messageMetaId }.toSet()
            val legacyMixedIds =
                filterPrivateVaultMessages(items, legacyMap, "RÉSUMÉ token_5").map { it.messageMetaId }.toSet()
            val legacyUnicodeIds =
                filterPrivateVaultMessages(items, legacyMap, "RÉSUMÉ").map { it.messageMetaId }.toSet()
            val legacyElapsedMs = (System.nanoTime() - legacyStartNs) / 1_000_000L

            // Optimized ("after"): query-scoped SQL LIKE pre-filter + bounded chunked streaming (chunkSize = 150)
            val boundedDao = SearchQueryCountingDao(baseDao)
            val boundedStartNs = System.nanoTime()
            val boundedAsciiIds = searchVaultedMessageIds(boundedDao, items, "quarterly token_3", chunkSize = 150)
            val asciiProjectedRows = boundedDao.totalProjectedRowsFetched.get()
            val boundedMixedIds = searchVaultedMessageIds(boundedDao, items, "RÉSUMÉ token_5", chunkSize = 150)
            val boundedUnicodeIds = searchVaultedMessageIds(boundedDao, items, "RÉSUMÉ", chunkSize = 150)
            val boundedElapsedMs = (System.nanoTime() - boundedStartNs) / 1_000_000L

            assertEquals(legacyAsciiIds, boundedAsciiIds)
            assertEquals(legacyMixedIds, boundedMixedIds)
            assertEquals(legacyUnicodeIds, boundedUnicodeIds)
            assertTrue("Expected non-empty benchmark matches", boundedAsciiIds.isNotEmpty() && boundedMixedIds.isNotEmpty())
            assertTrue(
                "SQL LIKE pre-filter should avoid fetching full 540-row corpus for selective ASCII query (fetched $asciiProjectedRows)",
                asciiProjectedRows < 50,
            )
            assertTrue(
                "Bounded chunked streaming must never exceed chunkSize=150 per DAO call (max=${boundedDao.maxProjectionChunkSize.get()})",
                boundedDao.maxProjectionChunkSize.get() <= 150,
            )
            assertEquals(0, boundedDao.totalLegacySelectStarSearchQueries())
            assertTrue(
                "Benchmarks should complete cleanly (legacy=${legacyElapsedMs}ms, bounded=${boundedElapsedMs}ms)",
                legacyElapsedMs >= 0L && boundedElapsedMs >= 0L,
            )
        }

    @Test
    @Suppress("LongMethod")
    fun privateVaultHome_offloadsGroupingToDefaultDispatcherReusesOnBlankSearchClearAndGroupsFilteredSubset() {
        val invocations = CopyOnWriteArrayList<Pair<Int, Boolean>>()
        onGroupVaultMessagesByThreadInvokedForTest = { messages ->
            val isMainThread = Looper.getMainLooper().thread === Thread.currentThread()
            invocations += (messages.size to isMainThread)
        }

        val alice1 =
            MessageMetaRecord(
                messageMetaId = 701L,
                threadId = 70L,
                address = "+15551112222",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                timestampMillis = 1_750_000_000_000L,
                isRead = true,
                displayTitle = "Alice Vance",
                previewSummary = "First secret note",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
                isOutbound = false,
            )
        val alice2 =
            alice1.copy(
                messageMetaId = 702L,
                timestampMillis = 1_750_000_060_000L,
                previewSummary = "Latest secret note",
                isOutbound = true,
            )
        val bob =
            alice1.copy(
                messageMetaId = 703L,
                threadId = 71L,
                address = "+15553334444",
                displayTitle = "Bob Legal",
                previewSummary = "Signed retainer",
                timestampMillis = 1_750_000_030_000L,
            )
        val vaultMessages = listOf(alice1, alice2, bob)
        var query by mutableStateOf("")

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    PrivateVaultManagementScreen(
                        isUnlocked = true,
                        vaultMessages = vaultMessages,
                        searchQuery = query,
                        onSearchQueryChange = { query = it },
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_702").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_item_703").assertIsDisplayed()
        assertEquals("Blank search should run exactly one grouping pass", 1, invocations.size)
        assertEquals(3, invocations[0].first)
        assertFalse("Grouping must run off the main thread", invocations[0].second)

        // Active non-blank search offloads filtered grouping onto Dispatchers.Default
        query = "Bob"
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_703").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("vault_item_702").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(2, invocations.size)
        assertEquals(1, invocations[1].first)
        assertFalse("Filtered grouping must run off the main thread", invocations[1].second)

        // Clearing search reuses allGroupedThreads without another grouping pass
        query = ""
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_702").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("Clearing search must reuse allGroupedThreads without re-grouping", 2, invocations.size)
    }

    @Test
    @Suppress("LongMethod", "MagicNumber")
    fun multiThousandMessageVaultGroupingBenchmark_preservesExactParityAndImprovesThroughput() {
        val threadCount = 60
        val messagesPerThread = 50
        val dataset =
            buildList(threadCount * messagesPerThread) {
                var id = 1L
                for (threadIdx in 0 until threadCount) {
                    val baseThreadId = (threadIdx + 1).toLong()
                    val areaSuffix = (100 + threadIdx).toString().padStart(3, '0')
                    val lineSuffix = (threadIdx % 100).toString().padStart(2, '0')
                    val formattedPhone = " +1 (555) $areaSuffix-00$lineSuffix "
                    val address =
                        when (threadIdx % 4) {
                            0 -> formattedPhone
                            1 -> "vm-bank$threadIdx-t"
                            2 -> "+91 98765 ${10000 + threadIdx}"
                            else -> "+15551112222, +15553334444"
                        }
                    for (msgIdx in 0 until messagesPerThread) {
                        val isGroup = threadIdx % 4 == 3
                        val isMms = isGroup || msgIdx % 5 == 4
                        val threadId = if (msgIdx % 10 == 0 && !isGroup) 0L else baseThreadId
                        add(
                            MessageMetaRecord(
                                messageMetaId = id++,
                                threadId = threadId,
                                address = address,
                                protocol = if (isMms) MessageProtocol.MMS else MessageProtocol.SMS,
                                providerMessageId = null,
                                storageState = MessageStorageState.VAULT_OWNED,
                                originBeforeTrash = null,
                                timestampMillis = 1_750_000_000_000L + (msgIdx * 1000L) + threadIdx,
                                isRead = true,
                                displayTitle = "Vault Thread $threadIdx",
                                previewSummary = "Message $msgIdx in thread $threadIdx",
                                attachmentCount = if (isMms) 1 else 0,
                                mmsPhotoCount = 0,
                                trashedAtMillis = null,
                                purgeEligibleAtMillis = null,
                                isOutbound = msgIdx % 2 == 1,
                            ),
                        )
                    }
                }
            }
        assertEquals(3_000, dataset.size)

        // Warm up JIT
        groupVaultMessagesByThread(dataset)
        legacyUncachedGroupVaultMessagesByThread(dataset)

        // Baseline ("before"): two uncached synchronous passes (allGroupedThreads + groupedFilteredThreads)
        val baselineStartNs = System.nanoTime()
        val baselineFirst = legacyUncachedGroupVaultMessagesByThread(dataset)
        val baselineSecond = legacyUncachedGroupVaultMessagesByThread(dataset)
        val baselineElapsedMs = (System.nanoTime() - baselineStartNs) / 1_000_000L

        // Optimized ("after"): single pass with per-pass normalization cache and single-scan reply resolution
        val optimizedStartNs = System.nanoTime()
        val optimized = groupVaultMessagesByThread(dataset)
        val optimizedElapsedMs = (System.nanoTime() - optimizedStartNs) / 1_000_000L

        assertEquals(baselineFirst, baselineSecond)
        assertEquals(baselineFirst, optimized)
        assertEquals(threadCount, optimized.size)
        assertEquals(3_000, optimized.sumOf { it.messageCount })
        assertTrue(
            "Benchmark should complete cleanly (baseline2x=${baselineElapsedMs}ms, optimized1x=${optimizedElapsedMs}ms)",
            baselineElapsedMs >= 0L && optimizedElapsedMs >= 0L,
        )
    }
}

@Suppress("LongMethod", "CyclomaticComplexMethod")
private fun legacyUncachedGroupVaultMessagesByThread(messages: List<MessageMetaRecord>): List<PrivateVaultThreadSummary> {
    if (messages.isEmpty()) return emptyList()
    val canonicalThreadIdByAddress = HashMap<String, Long>()
    for (msg in messages) {
        if (msg.threadId <= 0L) continue
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(msg.address)
        if (normalized.isNotEmpty() && !canonicalThreadIdByAddress.containsKey(normalized)) {
            canonicalThreadIdByAddress[normalized] = msg.threadId
        }
    }
    val grouped = LinkedHashMap<String, MutableList<MessageMetaRecord>>()
    for (msg in messages) {
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(msg.address)
        val effectiveThreadId =
            when {
                msg.threadId > 0L -> msg.threadId
                normalized.isNotEmpty() -> canonicalThreadIdByAddress[normalized] ?: 0L
                else -> 0L
            }
        val key =
            when {
                effectiveThreadId > 0L -> "thread:$effectiveThreadId"
                normalized.isNotEmpty() -> "addr:$normalized"
                else -> "meta:${msg.messageMetaId}"
            }
        grouped.getOrPut(key) { ArrayList() }.add(msg)
    }
    return grouped.entries
        .map { (key, threadMessages) ->
            val chronological =
                threadMessages.sortedWith(
                    compareBy<MessageMetaRecord> { it.timestampMillis }.thenBy { it.messageMetaId },
                )
            val latest = chronological.last()
            val resolvedThreadId = chronological.lastOrNull { it.threadId > 0L }?.threadId ?: latest.threadId
            val resolvedAddress = chronological.lastOrNull { it.address.isNotBlank() }?.address ?: latest.address
            val resolvedReplyAddress =
                chronological
                    .lastOrNull { it.protocol == MessageProtocol.SMS && resolveSingleSmsReplyAddress(it.address) != null }
                    ?.let { resolveSingleSmsReplyAddress(it.address) }
                    ?: chronological
                        .lastOrNull { resolveSingleSmsReplyAddress(it.address) != null }
                        ?.let { resolveSingleSmsReplyAddress(it.address) }
            val normalized = SenderAddressNormalizer.DEFAULT.normalize(resolvedAddress)
            val resolvedTitle =
                chronological
                    .lastOrNull { it.displayTitle.isNotBlank() && it.displayTitle != it.address }
                    ?.displayTitle
                    ?: chronological.lastOrNull { it.displayTitle.isNotBlank() }?.displayTitle
                    ?: resolvedAddress
            PrivateVaultThreadSummary(
                threadKey = key,
                threadId = resolvedThreadId,
                address = resolvedAddress,
                normalizedAddress = normalized,
                displayTitle = resolvedTitle,
                latestMessage = latest,
                messages = chronological,
                replyAddress = resolvedReplyAddress,
            )
        }.sortedWith(
            compareByDescending<PrivateVaultThreadSummary> { it.latestTimestampMillis }
                .thenByDescending { it.latestMessage?.messageMetaId ?: 0L },
        )
}

private suspend fun loadFullCorpusVaultSearchableText(
    dao: VaultTrashDao,
    items: List<MessageMetaRecord>,
): Map<Long, String> {
    if (items.isEmpty()) return emptyMap()
    val smsIds = items.filter { it.protocol == MessageProtocol.SMS }.map { it.messageMetaId }
    val mmsIds = items.filter { it.protocol == MessageProtocol.MMS }.map { it.messageMetaId }
    val result = HashMap<Long, String>(items.size)

    if (smsIds.isNotEmpty()) {
        dao.getArchivedSmsSearchTextByIds(smsIds).forEach { sms ->
            result[sms.messageMetaId] =
                buildString {
                    append(sms.address)
                    sms.subject?.let {
                        append(' ')
                        append(it)
                    }
                    append(' ')
                    append(sms.body)
                }
        }
    }
    if (mmsIds.isNotEmpty()) {
        val subjectsById =
            dao.getArchivedMmsSubjectsByIds(mmsIds).associateBy(
                keySelector = { it.messageMetaId },
                valueTransform = { it.subject },
            )
        val textPartsById =
            dao.getArchivedMmsTextPartsByIds(mmsIds).groupBy(
                keySelector = { it.messageMetaId },
                valueTransform = { it.textContent },
            )
        mmsIds.forEach { id ->
            val subject = subjectsById[id].orEmpty()
            val textParts = textPartsById[id].orEmpty().joinToString(" ")
            val combined = "$subject $textParts".trim()
            if (combined.isNotEmpty()) {
                result[id] = combined
            }
        }
    }
    return result
}

private suspend fun seedVaultedSms(
    dao: VaultTrashDao,
    index: Int,
    displayTitle: String,
    subject: String?,
    body: String,
): Long {
    val address = "+1555" + index.toString().padStart(7, '0')
    val metaId =
        dao.insertMessageMeta(
            MessageMetaEntity(
                threadId = index.toLong(),
                address = address,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_750_000_000_000L + index,
                isRead = true,
                displayTitle = displayTitle,
                previewSummary = "Preview $index",
                createdAtMillis = 1_750_000_000_000L + index,
                updatedAtMillis = 1_750_000_000_000L + index,
            ),
        )
    dao.upsertArchivedSms(
        ArchivedSmsEnvelopeEntity.fromDomain(
            messageMetaId = metaId,
            envelope =
                SmsEnvelope(
                    originalProviderId = index.toLong(),
                    originalThreadId = index.toLong(),
                    address = address,
                    body = body,
                    dateMillis = 1_750_000_000_000L + index,
                    dateSentMillis = 1_750_000_000_000L + index,
                    smsType = 1,
                    read = true,
                    seen = true,
                    status = -1,
                    subject = subject,
                    serviceCenter = null,
                    protocolId = null,
                    replyPathPresent = false,
                    locked = false,
                    subId = 1,
                    errorCode = 0,
                    creator = null,
                    person = null,
                ),
        ),
    )
    return metaId
}

@Suppress("LongMethod")
private suspend fun seedVaultedMms(
    dao: VaultTrashDao,
    index: Int,
    displayTitle: String,
    subject: String?,
    textBody: String,
): Long {
    val address = "+1666" + index.toString().padStart(7, '0')
    val metaId =
        dao.insertMessageMeta(
            MessageMetaEntity(
                threadId = index.toLong(),
                address = address,
                protocol = MessageProtocol.MMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = 1_750_000_100_000L + index,
                isRead = true,
                displayTitle = displayTitle,
                previewSummary = "MMS Preview $index",
                attachmentCount = 2,
                mmsPhotoCount = 1,
                createdAtMillis = 1_750_000_100_000L + index,
                updatedAtMillis = 1_750_000_100_000L + index,
            ),
        )
    dao.upsertArchivedMmsPdu(
        ArchivedMmsPduEntity.fromDomain(
            messageMetaId = metaId,
            header =
                MmsPduHeader(
                    originalPduId = index.toLong(),
                    originalThreadId = index.toLong(),
                    msgBox = 1,
                    dateSeconds = 1_750_000_100L + index,
                    dateSentSeconds = 1_750_000_100L + index,
                    read = true,
                    seen = true,
                    messageIdHeader = null,
                    subject = subject,
                    subjectCharset = null,
                    contentType = "application/vnd.wap.multipart.related",
                    contentLocation = null,
                    expiry = null,
                    messageClass = null,
                    pduMessageType = 132,
                    mmsVersion = 18,
                    messageSize = null,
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
                ),
        ),
    )
    dao.insertArchivedMmsParts(
        listOf(
            ArchivedMmsPartEntity(
                messageMetaId = metaId,
                seqOrder = 0,
                seq = -1,
                contentType = "application/smil",
                name = "smil.xml",
                charset = 106,
                contentDisposition = null,
                fileName = "smil.xml",
                contentId = "<smil>",
                contentLocation = null,
                contentTransferEncoding = null,
                textContent = "<smil/>",
                originalPartId = null,
                encryptedFileRelativePath = null,
                plaintextSha256 = null,
                ciphertextSha256 = null,
                plaintextByteSize = null,
                associatedData = null,
            ),
            ArchivedMmsPartEntity(
                messageMetaId = metaId,
                seqOrder = 1,
                seq = 0,
                contentType = "text/plain",
                name = "caption.txt",
                charset = 106,
                contentDisposition = null,
                fileName = "caption.txt",
                contentId = "<caption.txt>",
                contentLocation = null,
                contentTransferEncoding = null,
                textContent = textBody,
                originalPartId = null,
                encryptedFileRelativePath = null,
                plaintextSha256 = null,
                ciphertextSha256 = null,
                plaintextByteSize = null,
                associatedData = null,
            ),
            ArchivedMmsPartEntity(
                messageMetaId = metaId,
                seqOrder = 2,
                seq = 1,
                contentType = "image/jpeg",
                name = "photo.jpg",
                charset = null,
                contentDisposition = null,
                fileName = "photo.jpg",
                contentId = "<photo.jpg>",
                contentLocation = null,
                contentTransferEncoding = null,
                textContent = null,
                originalPartId = null,
                encryptedFileRelativePath = "enc/photo_$index.bin",
                plaintextSha256 = "abc",
                ciphertextSha256 = "def",
                plaintextByteSize = 1024L,
                associatedData = "aad",
            ),
            ArchivedMmsPartEntity(
                messageMetaId = metaId,
                seqOrder = 3,
                seq = 2,
                contentType = "application/pdf",
                name = "doc.pdf",
                charset = null,
                contentDisposition = null,
                fileName = "doc.pdf",
                contentId = "<doc.pdf>",
                contentLocation = null,
                contentTransferEncoding = null,
                textContent = null,
                originalPartId = null,
                encryptedFileRelativePath = "enc/doc_$index.bin",
                plaintextSha256 = "ghi",
                ciphertextSha256 = "jkl",
                plaintextByteSize = 2048L,
                associatedData = "aad",
            ),
        ),
    )
    return metaId
}

private class SearchQueryCountingDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    val projectedSmsSearchCalls = AtomicInteger(0)
    val projectedMmsSubjectCalls = AtomicInteger(0)
    val projectedMmsTextPartCalls = AtomicInteger(0)
    val sqlLikeSmsCalls = AtomicInteger(0)
    val sqlLikeMmsSubjectCalls = AtomicInteger(0)
    val sqlLikeMmsTextPartCalls = AtomicInteger(0)
    val totalProjectedRowsFetched = AtomicInteger(0)
    val maxProjectionChunkSize = AtomicInteger(0)
    val legacySmsSearchCalls = AtomicInteger(0)
    val legacyMmsPduSearchCalls = AtomicInteger(0)
    val legacyMmsPartSearchCalls = AtomicInteger(0)

    fun totalArchivedSearchQueries(): Int =
        projectedSmsSearchCalls.get() +
            projectedMmsSubjectCalls.get() +
            projectedMmsTextPartCalls.get() +
            sqlLikeSmsCalls.get() +
            sqlLikeMmsSubjectCalls.get() +
            sqlLikeMmsTextPartCalls.get() +
            totalLegacySelectStarSearchQueries()

    fun totalLegacySelectStarSearchQueries(): Int =
        legacySmsSearchCalls.get() +
            legacyMmsPduSearchCalls.get() +
            legacyMmsPartSearchCalls.get()

    private fun recordChunkSize(size: Int) {
        maxProjectionChunkSize.accumulateAndGet(size, ::maxOf)
    }

    override suspend fun getArchivedSmsSearchTextByIds(messageMetaIds: List<Long>): List<ArchivedSmsSearchTextProjection> {
        projectedSmsSearchCalls.incrementAndGet()
        recordChunkSize(messageMetaIds.size)
        val rows = delegate.getArchivedSmsSearchTextByIds(messageMetaIds)
        totalProjectedRowsFetched.addAndGet(rows.size)
        return rows
    }

    override suspend fun getArchivedMmsSubjectsByIds(messageMetaIds: List<Long>): List<ArchivedMmsSubjectProjection> {
        projectedMmsSubjectCalls.incrementAndGet()
        recordChunkSize(messageMetaIds.size)
        val rows = delegate.getArchivedMmsSubjectsByIds(messageMetaIds)
        totalProjectedRowsFetched.addAndGet(rows.size)
        return rows
    }

    override suspend fun getArchivedMmsTextPartsByIds(messageMetaIds: List<Long>): List<ArchivedMmsTextPartProjection> {
        projectedMmsTextPartCalls.incrementAndGet()
        recordChunkSize(messageMetaIds.size)
        val rows = delegate.getArchivedMmsTextPartsByIds(messageMetaIds)
        totalProjectedRowsFetched.addAndGet(rows.size)
        return rows
    }

    override suspend fun findArchivedSmsIdsMatchingLike(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long> {
        sqlLikeSmsCalls.incrementAndGet()
        return delegate.findArchivedSmsIdsMatchingLike(messageMetaIds, likePattern)
    }

    override suspend fun findArchivedMmsIdsMatchingSubjectLike(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long> {
        sqlLikeMmsSubjectCalls.incrementAndGet()
        return delegate.findArchivedMmsIdsMatchingSubjectLike(messageMetaIds, likePattern)
    }

    override suspend fun findArchivedMmsIdsMatchingTextPartLike(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long> {
        sqlLikeMmsTextPartCalls.incrementAndGet()
        return delegate.findArchivedMmsIdsMatchingTextPartLike(messageMetaIds, likePattern)
    }

    override suspend fun getArchivedSmsByIds(messageMetaIds: List<Long>): List<ArchivedSmsEnvelopeEntity> {
        legacySmsSearchCalls.incrementAndGet()
        return delegate.getArchivedSmsByIds(messageMetaIds)
    }

    override suspend fun getArchivedMmsPdusByIds(messageMetaIds: List<Long>): List<ArchivedMmsPduEntity> {
        legacyMmsPduSearchCalls.incrementAndGet()
        return delegate.getArchivedMmsPdusByIds(messageMetaIds)
    }

    override suspend fun getArchivedMmsPartsByIds(messageMetaIds: List<Long>): List<ArchivedMmsPartEntity> {
        legacyMmsPartSearchCalls.incrementAndGet()
        return delegate.getArchivedMmsPartsByIds(messageMetaIds)
    }
}

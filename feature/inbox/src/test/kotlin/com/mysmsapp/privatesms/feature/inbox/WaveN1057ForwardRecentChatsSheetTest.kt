package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadLookupDao
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@Suppress("TooManyFunctions")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN1057ForwardRecentChatsSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun resolver_ordersByRecencyExcludesOtpAndLockedVaultAndResolvesGroupMmsExcludingSelf() =
        runTest {
            seedRecentChatFixtures()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            val participantsByThread =
                mapOf(
                    2L to listOf("+15559999999", "+15550000002", "+15550000003"),
                    1L to listOf("+15550000001"),
                    4L to listOf("+15550000004"),
                )
            coEvery { threadRepo.loadThreadParticipantsBatch(any()) } answers {
                val ids = firstArg<Collection<Long>>()
                ids.associateWith { participantsByThread[it].orEmpty() }
            }

            val simProvider = mockk<ActiveSimProvider>()
            every { simProvider.getActiveSims() } returns
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 1,
                        simSlotIndex = 0,
                        carrierName = "Carrier",
                        displayName = "SIM 1",
                        phoneNumber = "+15559999999",
                    ),
                )
            val contacts = mockk<ContactsResolver>()
            every { contacts.lookupBatchByPhoneNumbers(any()) } returns
                mapOf(
                    "+15550000001" to ContactSummary("Alice", "+15550000001"),
                    "+15550000002" to ContactSummary("Bob", "+15550000002"),
                    "+15550000003" to ContactSummary("Carol", "+15550000003"),
                    "+15550000004" to ContactSummary("Secret Vault", "+15550000004"),
                )

            val lockedChats =
                loadChats(
                    isPrivateVaultLocked = true,
                    threadRepo = threadRepo,
                    simProvider = simProvider,
                    contacts = contacts,
                )
            assertEquals(listOf(2L, 1L), lockedChats.map { it.threadId })
            val groupChat = lockedChats.first()
            assertTrue(groupChat.isGroup)
            assertEquals(listOf("+15550000002", "+15550000003"), groupChat.recipientAddresses)
            assertEquals("Bob, Carol", groupChat.displayLabel)

            val unlockedChats =
                loadChats(
                    isPrivateVaultLocked = false,
                    threadRepo = threadRepo,
                    simProvider = simProvider,
                    contacts = contacts,
                )
            assertEquals(listOf(2L, 4L, 1L), unlockedChats.map { it.threadId })
            coVerify(exactly = 2) { threadRepo.loadThreadParticipantsBatch(any()) }
            coVerify(exactly = 0) { threadRepo.loadThreadParticipants(any()) }
        }

    private suspend fun loadChats(
        isPrivateVaultLocked: Boolean,
        threadRepo: TelephonyThreadRepository,
        simProvider: ActiveSimProvider,
        contacts: ContactsResolver,
    ) = RecentForwardChatsResolver.loadRecentChats(
        boundedMessageQueryDao = db.boundedMessageQueryDao(),
        inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
        vaultedThreadLookupDao = db.vaultTrashDao(),
        isPrivateVaultLocked = isPrivateVaultLocked,
        telephonyThreadRepository = threadRepo,
        activeSimProvider = simProvider,
        contactsResolver = contacts,
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun resolver_batchesFortyMmsAndAlphanumericThreadsInSingleCallWithoutSerialLookups() =
        runTest {
            val baseTs = 1_760_000_000_000L
            val summaries =
                (1..40).map { index ->
                    val isMms = index % 2 == 0
                    val sender = if (isMms) "Group MMS" else "VM-BIZ$index"
                    summaryEntity(
                        threadId = index.toLong(),
                        sender = sender,
                        ts = baseTs + index * 100L,
                        isMms = isMms,
                        isOtp = index == 40,
                    )
                }
            db.inboxThreadSummaryDao().upsertAll(summaries)
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 39L,
                    normalizedAddressKey = "VM-BIZ39",
                    lockedAtMillis = baseTs,
                ),
            )

            val capturedBatchIds = mutableListOf<List<Long>>()
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.loadThreadParticipantsBatch(any()) } answers {
                val ids = firstArg<Collection<Long>>().toList()
                capturedBatchIds += ids
                ids.associateWith { tid ->
                    listOf("+1555000${tid.toString().padStart(4, '0')}", "+15559990000")
                }
            }
            val simProvider = mockk<ActiveSimProvider>()
            every { simProvider.getActiveSims() } returns emptyList()
            val contacts = mockk<ContactsResolver>()
            every { contacts.lookupBatchByPhoneNumbers(any()) } returns emptyMap()

            val chats =
                RecentForwardChatsResolver.loadRecentChats(
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    vaultedThreadLookupDao = db.vaultTrashDao(),
                    isPrivateVaultLocked = true,
                    telephonyThreadRepository = threadRepo,
                    activeSimProvider = simProvider,
                    contactsResolver = contacts,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertEquals(RecentForwardChatsResolver.MAX_RECENT_CHATS_TO_DISPLAY, chats.size)
            assertEquals(1, capturedBatchIds.size)
            assertEquals(38, capturedBatchIds.single().size)
            assertTrue(40L !in capturedBatchIds.single())
            assertTrue(39L !in capturedBatchIds.single())
            coVerify(exactly = 1) { threadRepo.loadThreadParticipantsBatch(any()) }
            coVerify(exactly = 0) { threadRepo.loadThreadParticipants(any()) }
        }

    private suspend fun seedRecentChatFixtures() {
        val baseTs = 1_760_000_000_000L
        db.inboxThreadSummaryDao().upsertAll(
            listOf(
                summaryEntity(threadId = 1L, sender = "+15550000001", ts = baseTs + 100L),
                summaryEntity(threadId = 2L, sender = "+15550000002", ts = baseTs + 300L, isMms = true),
                summaryEntity(threadId = 3L, sender = "VM-OTPBK", ts = baseTs + 400L, isOtp = true),
                summaryEntity(threadId = 4L, sender = "+15550000004", ts = baseTs + 200L),
            ),
        )
        db.vaultTrashDao().upsertVaultedThread(
            VaultedThreadEntity(
                threadId = 4L,
                normalizedAddressKey = "+15550000004",
                lockedAtMillis = baseTs,
            ),
        )
    }

    @Test
    fun resolver_handlesMissingContactsPermissionAndSearchesContactsFallback() =
        runTest {
            val baseTs = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(summaryEntity(threadId = 10L, sender = "+15551112222", ts = baseTs)),
            )
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            val simProvider = mockk<ActiveSimProvider>()
            every { simProvider.getActiveSims() } returns emptyList()
            val contacts = mockk<ContactsResolver>()
            every { contacts.lookupBatchByPhoneNumbers(any()) } throws SecurityException("READ_CONTACTS denied")
            every { contacts.searchContacts("Dav", any()) } returns listOf(ContactSummary("David", "+15553334444"))
            coEvery { contacts.searchContactsCancellable(any(), any()) } answers { callOriginal() }

            val chats =
                RecentForwardChatsResolver.loadRecentChats(
                    boundedMessageQueryDao = db.boundedMessageQueryDao(),
                    inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
                    vaultedThreadLookupDao = db.vaultTrashDao(),
                    isPrivateVaultLocked = true,
                    telephonyThreadRepository = threadRepo,
                    activeSimProvider = simProvider,
                    contactsResolver = contacts,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(1, chats.size)
            assertEquals("+15551112222", chats.single().displayLabel)

            val contactFallback =
                RecentForwardChatsResolver.searchAdditionalContacts(
                    query = "Dav",
                    existingChats = chats,
                    contactsResolver = contacts,
                    vaultedThreadLookupDao = db.vaultTrashDao(),
                    isPrivateVaultLocked = true,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(1, contactFallback.size)
            assertEquals("David", contactFallback.single().displayLabel)
            assertEquals(listOf("+15553334444"), contactFallback.single().recipientAddresses)
        }

    @Test
    fun resolver_excludesPreRegisteredVaultContactsWhenLockedAndIncludesWhenUnlocked() =
        runTest {
            val baseTs = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    summaryEntity(threadId = 1L, sender = "+15550000001", ts = baseTs + 100L),
                    summaryEntity(threadId = 77L, sender = "+15550000077", ts = baseTs + 200L),
                ),
            )
            VaultPreRegisteredContactsStore(db.appMetadataDao())
                .registerContact(rawAddress = "+1 (555) 000-0077", displayName = "PreRegistered Secret", nowMillis = baseTs)
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())

            val lockedChats = loadChatsWithResolver(resolver = resolver, isPrivateVaultLocked = true)
            assertEquals(listOf(1L), lockedChats.map { it.threadId })

            val unlockedChats = loadChatsWithResolver(resolver = resolver, isPrivateVaultLocked = false)
            assertEquals(listOf(77L, 1L), unlockedChats.map { it.threadId })
        }

    @Test
    fun resolver_excludesGroupMmsContainingVaultedOrPreRegisteredParticipantWhenLocked() =
        runTest {
            val baseTs = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    summaryEntity(threadId = 10L, sender = "+15550000001", ts = baseTs + 100L),
                    summaryEntity(threadId = 20L, sender = "Group MMS", ts = baseTs + 400L, isMms = true),
                    summaryEntity(threadId = 21L, sender = "+15550000002", ts = baseTs + 300L, isMms = true),
                    summaryEntity(threadId = 22L, sender = "Group MMS", ts = baseTs + 200L, isMms = true),
                ),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 40L, normalizedAddressKey = "+15550000004", lockedAtMillis = baseTs),
            )
            VaultPreRegisteredContactsStore(db.appMetadataDao())
                .registerContact(rawAddress = "+15550000077", displayName = "Secret Member", nowMillis = baseTs)
            val participantsByThread =
                mapOf(
                    20L to listOf("+15550000002", "+15550000004"),
                    21L to listOf("+15550000002", "+15550000077"),
                    22L to listOf("+15550000002", "+15550000003"),
                )
            val threadRepo = mockk<TelephonyThreadRepository>(relaxed = true)
            coEvery { threadRepo.loadThreadParticipantsBatch(any()) } answers {
                firstArg<Collection<Long>>().associateWith { participantsByThread[it].orEmpty() }
            }
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())

            val lockedChats = loadChatsWithResolver(resolver = resolver, isPrivateVaultLocked = true, threadRepo = threadRepo)
            assertEquals(listOf(22L, 10L), lockedChats.map { it.threadId })

            val unlockedChats = loadChatsWithResolver(resolver = resolver, isPrivateVaultLocked = false, threadRepo = threadRepo)
            assertEquals(listOf(20L, 21L, 22L, 10L), unlockedChats.map { it.threadId })
        }

    @Test
    fun resolver_normalizesUnnormalizedVaultedAddressKeyEntriesWhenLocked() =
        runTest {
            val baseTs = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(
                    summaryEntity(threadId = 1L, sender = "+15550000001", ts = baseTs + 100L),
                    summaryEntity(threadId = 88L, sender = "+15550000088", ts = baseTs + 200L),
                ),
            )
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 999L, normalizedAddressKey = "+1 (555) 000-0088", lockedAtMillis = baseTs),
            )
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())

            val lockedChats = loadChatsWithResolver(resolver = resolver, isPrivateVaultLocked = true)
            assertEquals(listOf(1L), lockedChats.map { it.threadId })
        }

    @Test
    fun resolver_failsClosedWhenVaultSourceIsNullOrThrowsWhileLockedAndRethrowsCancellation() =
        runTest {
            val baseTs = 1_760_000_000_000L
            db.inboxThreadSummaryDao().upsertAll(
                listOf(summaryEntity(threadId = 1L, sender = "+15550000001", ts = baseTs + 100L)),
            )

            assertTrue(loadChatsWithResolver(resolver = null, isPrivateVaultLocked = true).isEmpty())
            assertEquals(listOf(1L), loadChatsWithResolver(resolver = null, isPrivateVaultLocked = false).map { it.threadId })

            val throwingDao = mockk<VaultTrashDao>()
            coEvery { throwingDao.getAllVaultedThreads() } throws IllegalStateException("vault db failure")
            val throwingResolver = VaultMembershipResolver(throwingDao, db.appMetadataDao())
            assertTrue(loadChatsWithResolver(resolver = throwingResolver, isPrivateVaultLocked = true).isEmpty())

            val cancellingDao = mockk<VaultedThreadLookupDao>()
            coEvery { cancellingDao.getAllVaultedThreads() } throws CancellationException("cancelled")
            try {
                loadChatsWithResolver(resolver = null, lookupDao = cancellingDao, isPrivateVaultLocked = true)
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected
            }
        }

    @Test
    fun searchAdditionalContacts_filtersVaultedAndPreRegisteredContactsWhenLocked() =
        runTest {
            val baseTs = 1_760_000_000_000L
            db.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(threadId = 40L, normalizedAddressKey = "+15550000004", lockedAtMillis = baseTs),
            )
            VaultPreRegisteredContactsStore(db.appMetadataDao())
                .registerContact("+1 (555) 000-0077", "PreRegistered Secret", baseTs)
            val contacts = mockk<ContactsResolver>()
            every { contacts.searchContacts("a", any()) } returns
                listOf(
                    ContactSummary("Alice Public", "+15550000001"),
                    ContactSummary("Secret Vaulted", "+1 (555) 000-0004"),
                    ContactSummary("PreRegistered Secret", "+15550000077"),
                )
            coEvery { contacts.searchContactsCancellable(any(), any()) } answers { callOriginal() }
            val resolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())

            val lockedResults =
                RecentForwardChatsResolver.searchAdditionalContacts(
                    query = "a",
                    existingChats = emptyList(),
                    contactsResolver = contacts,
                    vaultMembershipResolver = resolver,
                    isPrivateVaultLocked = true,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(listOf("+15550000001"), lockedResults.flatMap { it.recipientAddresses })

            val unlockedResults =
                RecentForwardChatsResolver.searchAdditionalContacts(
                    query = "a",
                    existingChats = emptyList(),
                    contactsResolver = contacts,
                    vaultMembershipResolver = resolver,
                    isPrivateVaultLocked = false,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(
                listOf("+15550000001", "+1 (555) 000-0004", "+15550000077"),
                unlockedResults.flatMap { it.recipientAddresses },
            )
        }

    @Test
    fun searchAdditionalContacts_failsClosedWhenVaultSourceNullOrThrowsAndRethrowsCancellation() =
        runTest {
            val contacts = mockk<ContactsResolver>()
            every { contacts.searchContacts("a", any()) } returns listOf(ContactSummary("Alice", "+15550000001"))
            coEvery { contacts.searchContactsCancellable(any(), any()) } answers { callOriginal() }

            val nullResolverResults =
                RecentForwardChatsResolver.searchAdditionalContacts(
                    query = "a",
                    existingChats = emptyList(),
                    contactsResolver = contacts,
                    isPrivateVaultLocked = true,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertTrue(nullResolverResults.isEmpty())

            val throwingDao = mockk<VaultTrashDao>()
            coEvery { throwingDao.getAllVaultedThreads() } throws IllegalStateException("vault db failure")
            val throwingResults =
                RecentForwardChatsResolver.searchAdditionalContacts(
                    query = "a",
                    existingChats = emptyList(),
                    contactsResolver = contacts,
                    vaultMembershipResolver = VaultMembershipResolver(throwingDao, db.appMetadataDao()),
                    isPrivateVaultLocked = true,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertTrue(throwingResults.isEmpty())

            val cancellingDao = mockk<VaultedThreadLookupDao>()
            coEvery { cancellingDao.getAllVaultedThreads() } throws CancellationException("cancelled")
            try {
                RecentForwardChatsResolver.searchAdditionalContacts(
                    query = "a",
                    existingChats = emptyList(),
                    contactsResolver = contacts,
                    vaultedThreadLookupDao = cancellingDao,
                    isPrivateVaultLocked = true,
                    ioDispatcher = Dispatchers.Unconfined,
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected
            }
        }

    private suspend fun loadChatsWithResolver(
        resolver: VaultMembershipResolver?,
        lookupDao: VaultedThreadLookupDao? = null,
        isPrivateVaultLocked: Boolean,
        threadRepo: TelephonyThreadRepository = mockk(relaxed = true),
    ): List<ForwardRecentChatItem> {
        val simProvider = mockk<ActiveSimProvider>()
        every { simProvider.getActiveSims() } returns emptyList()
        val contacts = mockk<ContactsResolver>()
        every { contacts.lookupBatchByPhoneNumbers(any()) } returns emptyMap()
        return RecentForwardChatsResolver.loadRecentChats(
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
            vaultMembershipResolver = resolver,
            vaultedThreadLookupDao = lookupDao,
            isPrivateVaultLocked = isPrivateVaultLocked,
            telephonyThreadRepository = threadRepo,
            activeSimProvider = simProvider,
            contactsResolver = contacts,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun forwardSheet_displaysGroupMmsAndNewMessageAndDispatchesSelectedRecipients() {
        val recentChats =
            listOf(
                ForwardRecentChatItem(
                    threadKey = "thread:1",
                    threadId = 1L,
                    recipientAddresses = listOf("+15550000001"),
                    displayLabel = "Alice",
                    subtitle = "+15550000001",
                    isGroup = false,
                    timestampEpochMs = 2_000L,
                ),
                ForwardRecentChatItem(
                    threadKey = "thread:2",
                    threadId = 2L,
                    recipientAddresses = listOf("+15550000002", "+15550000003"),
                    displayLabel = "Bob, Carol",
                    subtitle = null,
                    isGroup = true,
                    timestampEpochMs = 3_000L,
                ),
            )
        var selectedChat: ForwardRecentChatItem? = null
        var forwardedBody: String? = null

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = "Forwarded hello", attachmentUris = emptyList()),
                    onLoadRecentChats = { recentChats },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { chat, payload ->
                        selectedChat = chat
                        forwardedBody = payload.body
                    },
                    onNewMessage = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.NEW_MESSAGE_BUTTON).assertIsDisplayed()
        composeRule.onNodeWithText("Bob, Carol").assertIsDisplayed()

        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.SEARCH_FIELD).performTextInput("Bob")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Bob, Carol").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("+15550000002", "+15550000003"), selectedChat?.recipientAddresses)
        assertEquals("Forwarded hello", forwardedBody)
    }

    @Test
    fun forwardSheet_newMessageButtonDispatchesPayloadForComposeFallback() {
        var newMessagePayload: PendingForwardPayload? = null

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = "Share me", attachmentUris = listOf("content://mms/part/1")),
                    onLoadRecentChats = { emptyList() },
                    onSearchContacts = { _, _ -> emptyList() },
                    onSelectChat = { _, _ -> },
                    onNewMessage = { payload -> newMessagePayload = payload },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.NEW_MESSAGE_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals("Share me", newMessagePayload?.body)
        assertEquals(listOf("content://mms/part/1"), newMessagePayload?.attachmentUris)
    }

    @Test
    fun forwardSheet_debouncesRapidContactSearchKeystrokesAndClearsImmediatelyOnBlank() {
        val searchQueries = mutableListOf<String>()
        val davidMatch =
            ForwardRecentChatItem(
                threadKey = "contact:15553334444",
                threadId = -1L,
                recipientAddresses = listOf("+15553334444"),
                displayLabel = "David Miller",
                subtitle = "+15553334444",
                isGroup = false,
                timestampEpochMs = 0L,
            )

        composeRule.setContent {
            MySmsTheme {
                ConversationForwardBottomSheet(
                    payload = PendingForwardPayload(body = "Forwarded hello", attachmentUris = emptyList()),
                    onLoadRecentChats = { emptyList() },
                    onSearchContacts = { query, _ ->
                        searchQueries += query
                        if (query.equals("David", ignoreCase = true)) listOf(davidMatch) else emptyList()
                    },
                    onSelectChat = { _, _ -> },
                    onNewMessage = {},
                    onDismiss = {},
                    searchDebounceMs = FORWARD_CONTACT_SEARCH_DEBOUNCE_MS,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        for (ch in listOf("D", "a", "v", "i", "d")) {
            composeRule.onNodeWithTag(ConversationForwardSheetTestTags.SEARCH_FIELD).performTextInput(ch)
            composeRule.mainClock.advanceTimeBy(30L)
        }
        assertTrue("Expected rapid keystrokes to be debounced before delay elapses", searchQueries.isEmpty())

        composeRule.mainClock.advanceTimeBy(FORWARD_CONTACT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(listOf("David"), searchQueries)
        composeRule.onNodeWithText("David Miller").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag(ConversationForwardSheetTestTags.SEARCH_FIELD).performTextClearance()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(composeRule.onAllNodesWithText("David Miller").fetchSemanticsNodes().isEmpty())
        assertEquals(1, searchQueries.size)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun resolver_searchAdditionalContacts_rethrowsCancellationException() =
        runTest {
            val cancellingContacts = mockk<ContactsResolver>()
            coEvery { cancellingContacts.searchContactsCancellable(any(), any()) } throws CancellationException("cancelled")

            try {
                RecentForwardChatsResolver.searchAdditionalContacts(
                    query = "Dav",
                    existingChats = emptyList(),
                    contactsResolver = cancellingContacts,
                    vaultedThreadLookupDao = db.vaultTrashDao(),
                    isPrivateVaultLocked = true,
                    ioDispatcher = Dispatchers.Unconfined,
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected
            }
        }

    private fun summaryEntity(
        threadId: Long,
        sender: String,
        ts: Long,
        isMms: Boolean = false,
        isOtp: Boolean = false,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = "thread:$threadId",
            threadId = threadId,
            latestMessageRowId = threadId * 10L,
            latestMessageIsMms = isMms,
            senderAddress = sender,
            snippet = "Latest snippet",
            timestampEpochMs = ts,
            latestMessageIsRead = true,
            subId = 1,
            mmsDownloadState = "NOT_APPLICABLE",
            unreadCount = 0,
            isOtp = isOtp,
            hasAutoPayNotice = false,
            category = SmsCategory.PERSONAL.name,
            updatedAtEpochMs = ts,
        )
}

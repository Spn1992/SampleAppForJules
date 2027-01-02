package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadReplyDraftMetadataKeys
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeRoute
import com.mysmsapp.privatesms.feature.compose.ComposeTestTags
import com.mysmsapp.privatesms.feature.compose.ComposeViewModel
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1432ComposeChatJumpNavigationTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                Shadows.shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var draftStore: DraftMmsAttachmentStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        draftStore = DraftMmsAttachmentStore.createForTest(context.filesDir)
        draftStore.clearAllStagedAttachments()
    }

    @After
    fun tearDown() {
        draftStore.clearAllStagedAttachments()
        db.close()
    }

    @Test
    fun directShareJumpBannerTap_handsOffDraftAndAttachmentsBeforePoppingComposeDestination() =
        runBlocking {
            val threadId = 420L
            val address = "+15550104200"
            val sharedPhoto = "content://media/external/images/media/4201"
            seedExistingConversation(threadId = threadId, address = address, displayTitle = "Alice")

            val fakeRepo = FakeDraftTelephonyRepository()
            val loader = createStagedLoader(setOf(sharedPhoto), draftStore)
            val vm = buildComposeViewModel(telephonyThreadRepository = fakeRepo, mmsAttachmentUriLoader = loader)

            composeRule.setContent {
                TestDirectShareJumpNavHost(
                    viewModel = vm,
                    initialRecipients = address,
                    initialBody = "Direct share caption",
                    initialAttachmentUris = listOf(sharedPhoto),
                )
            }

            composeRule.onNodeWithTag(TAG_OPEN_DIRECT_SHARE_COMPOSE).performClick()
            composeRule.waitUntil(timeoutMillis = 3_000L) {
                composeRule
                    .onAllNodes(hasTestTag(ComposeTestTags.OPEN_EXISTING_CONVERSATION_BUTTON))
                    .fetchSemanticsNodes()
                    .isNotEmpty() &&
                    vm.uiState.value.pendingAttachments.size == 1
            }

            vm.onToggleSubjectFieldVisibility()
            vm.onSubjectChanged("Shared album")
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(ComposeTestTags.OPEN_EXISTING_CONVERSATION_BUTTON).performClick()

            composeRule.waitUntil(timeoutMillis = 3_000L) {
                composeRule
                    .onAllNodes(hasTestTag(TAG_CONVERSATION_SCREEN))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            composeRule.onNodeWithTag(TAG_CONVERSATION_THREAD_INFO).assertTextEquals("$address:$threadId")
            composeRule.onNodeWithTag(TAG_CONVERSATION_SCREEN).assertIsDisplayed()

            // Verify handoff completed before ComposeDestination was popped.
            assertEquals("Direct share caption", fakeRepo.providerDrafts[threadId])
            val subjectKey = ThreadReplyDraftMetadataKeys.replySubjectDraftKey(threadId, address)!!
            val attachmentsKey = ThreadReplyDraftMetadataKeys.replyAttachmentsDraftKey(threadId, address)!!
            assertEquals("Shared album", db.appMetadataDao().getByKey(subjectKey)?.metadataValue)
            val transferred =
                MmsDraftAttachmentCodec.decodeAttachments(
                    db
                        .appMetadataDao()
                        .getByKey(attachmentsKey)
                        ?.metadataValue
                        .orEmpty(),
                )
            assertEquals(1, transferred.size)
            assertTrue(draftStore.isStagedTokenReadable(transferred.single().uri))

            // Verify ComposeDestination dispose did NOT write stale compose keys back.
            assertNull(db.appMetadataDao().getByKey("compose_draft_recipients"))
            assertNull(db.appMetadataDao().getByKey("compose_draft_body"))
            assertNull(db.appMetadataDao().getByKey("compose_draft_subject_v1"))
            assertNull(db.appMetadataDao().getByKey("compose_draft_attachments_v1"))
        }

    @Composable
    private fun TestDirectShareJumpNavHost(
        viewModel: ComposeViewModel,
        initialRecipients: String,
        initialBody: String,
        initialAttachmentUris: List<String>,
    ) {
        MySmsTheme(darkTheme = false) {
            val navController = rememberNavController()
            NavHost(
                navController = navController,
                startDestination = AppRoutes.Inbox,
            ) {
                composable<AppRoutes.Inbox> {
                    Column(modifier = Modifier.testTag(TAG_INBOX_SCREEN)) {
                        TextButton(
                            onClick = { navController.navigate(ComposeDestination()) },
                            modifier = Modifier.testTag(TAG_OPEN_DIRECT_SHARE_COMPOSE),
                        ) {
                            Text("Open Direct Share Compose")
                        }
                    }
                }
                composable<ComposeDestination> {
                    ComposeRoute(
                        viewModel = viewModel,
                        initialRecipients = initialRecipients,
                        initialBody = initialBody,
                        initialAttachmentUris = initialAttachmentUris,
                        onBackClick = { navController.popBackStack() },
                        onMessageSent = { navController.popBackStack() },
                        onOpenExistingConversation = { target ->
                            openExistingConversationFromCompose(
                                navController = navController,
                                senderAddress = target.senderAddress,
                                threadId = target.threadId,
                            )
                        },
                    )
                }
                composable<AppRoutes.Conversation> { conversationEntry ->
                    val route = conversationEntry.toRoute<AppRoutes.Conversation>()
                    Column(modifier = Modifier.testTag(TAG_CONVERSATION_SCREEN)) {
                        Text(
                            text = "${route.senderAddress}:${route.threadId}",
                            modifier = Modifier.testTag(TAG_CONVERSATION_THREAD_INFO),
                        )
                    }
                }
            }
        }
    }

    private suspend fun seedExistingConversation(
        threadId: Long,
        address: String,
        displayTitle: String,
    ) {
        val now = 1_767_500_000_000L
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                providerMessageId = threadId * 10L,
                protocol = MessageProtocol.SMS,
                threadId = threadId,
                address = address,
                normalizedAddress = SenderAddressNormalizer.DEFAULT.normalize(address),
                displayTitle = displayTitle,
                previewSummary = "Earlier message",
                timestampMillis = now,
                isRead = true,
                storageState = MessageStorageState.PROVIDER_BACKED,
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
    }

    private fun buildComposeViewModel(
        telephonyThreadRepository: TelephonyThreadRepository,
        mmsAttachmentUriLoader: MmsAttachmentUriLoader,
    ): ComposeViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = context.packageName
                override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent()

                override fun createAppInfoSettingsIntent(): Intent = Intent()
            }
        val custodyHandler = mockk<OutboundSmsCustodyHandler>(relaxed = true)
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = custodyHandler,
            mmsAttachmentUriLoader = mmsAttachmentUriLoader,
            appMetadataDao = db.appMetadataDao(),
            telephonyThreadRepository = telephonyThreadRepository,
            ioDispatcher = Dispatchers.Unconfined,
            inboxThreadSummaryDao = db.inboxThreadSummaryDao(),
            boundedMessageQueryDao = db.boundedMessageQueryDao(),
            draftMmsAttachmentStore = draftStore,
            vaultMembershipResolver = VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()),
        )
    }

    private class FakeDraftTelephonyRepository : TelephonyThreadRepository {
        val providerDrafts = LinkedHashMap<Long, String>()

        override suspend fun resolveThreadId(address: String): Long = -1L

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = emptyList()

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = providerDrafts[threadId]

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean {
            if (threadId > 0L) {
                providerDrafts[threadId] = body
            }
            return true
        }
    }

    private fun createStagedLoader(
        readableUris: Set<String>,
        store: DraftMmsAttachmentStore,
    ): MmsAttachmentUriLoader =
        object : MmsAttachmentUriLoader {
            override fun inspectUri(uri: Uri): DraftMmsAttachment {
                val raw = uri.toString()
                if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                    return store.inspectStagedToken(raw)
                        ?: DraftMmsAttachment(uri = raw, contentType = "image/jpeg", displayName = "staged.jpg", sizeBytes = 0L)
                }
                return DraftMmsAttachment(
                    uri = raw,
                    contentType = "image/jpeg",
                    displayName = "shared.jpg",
                    sizeBytes = 2_048L,
                )
            }

            override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                val raw = uri.toString()
                if (MmsDraftAttachmentCodec.isStagedDraftTokenUri(raw)) {
                    val token = store.inspectStagedToken(raw) ?: return null
                    val bytes = store.openInputStream(raw)?.use { it.readBytes() } ?: return null
                    return MmsAttachmentInput(
                        contentType = token.contentType,
                        bytes = bytes,
                        filename = token.displayName,
                    )
                }
                return if (raw in readableUris) {
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = byteArrayOf(7, 8, 9, 10),
                        filename = "shared.jpg",
                    )
                } else {
                    null
                }
            }
        }

    private companion object {
        const val TAG_INBOX_SCREEN = "test_n1432_inbox_screen"
        const val TAG_OPEN_DIRECT_SHARE_COMPOSE = "test_n1432_open_direct_share_compose"
        const val TAG_CONVERSATION_SCREEN = "test_n1432_conversation_screen"
        const val TAG_CONVERSATION_THREAD_INFO = "test_n1432_conversation_thread_info"
    }
}

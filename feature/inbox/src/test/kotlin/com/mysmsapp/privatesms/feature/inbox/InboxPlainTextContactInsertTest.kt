package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class InboxPlainTextContactInsertTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var fakeContactsProvider: FakeInboxContactsProvider

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fakeContactsProvider =
            Robolectric
                .buildContentProvider(FakeInboxContactsProvider::class.java)
                .create(ContactsContract.AUTHORITY)
                .get()
    }

    @Test
    fun `ConversationAttachPickerMenu renders Contact as text (SMS) and Contact card (MMS) with 48dp targets`() {
        var contactTextClicks = 0
        var contactCardClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationAttachPickerMenu(
                    expanded = true,
                    onDismissRequest = {},
                    onFallbackAttachClick = {},
                    onAttachVisualMediaClick = {},
                    onAttachContactClick = { contactCardClicks++ },
                    onAttachDocumentClick = {},
                    onInsertContactTextClick = { contactTextClicks++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("conversation_attach_menu_contact_text")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact as text (SMS)").assertIsDisplayed()

        composeRule
            .onNodeWithTag("conversation_attach_menu_contact")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Contact card (MMS)").assertIsDisplayed()

        composeRule.onNodeWithTag("conversation_attach_menu_contact_text").performClick()
        assertEquals(1, contactTextClicks)
        assertEquals(0, contactCardClicks)
    }

    @Test
    fun `resolveInboxContactPhoneNumbers resolves single, deduplicated multi-number, and empty contacts`() =
        runBlocking {
            fakeContactsProvider.contactRows +=
                listOf(
                    FakeInboxContact("101", "Ananya Sharma"),
                    FakeInboxContact("201", "Anand Verma"),
                    FakeInboxContact("301", "No Phone Contact"),
                )
            fakeContactsProvider.phoneRows +=
                listOf(
                    FakeInboxPhone("101", "Ananya Sharma", "+91 98201 44510", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE),
                    FakeInboxPhone("201", "Anand Verma", "+91 98112 77320", ContactsContract.CommonDataKinds.Phone.TYPE_WORK),
                    FakeInboxPhone("201", "Anand Verma", "+91 98112 77320", ContactsContract.CommonDataKinds.Phone.TYPE_WORK),
                    FakeInboxPhone("201", "Anand Verma", "+91 98112 00001", ContactsContract.CommonDataKinds.Phone.TYPE_HOME),
                )

            val single =
                resolveInboxContactPhoneNumbers(
                    context = context,
                    contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "101"),
                )
            assertEquals(1, single.size)
            assertEquals("Ananya Sharma: +91 98201 44510", single.single().formatAsPlainText())

            val multi =
                resolveInboxContactPhoneNumbers(
                    context = context,
                    contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "201"),
                )
            assertEquals(2, multi.size)
            assertEquals(listOf("+91 98112 77320", "+91 98112 00001"), multi.map { it.phoneNumber })

            val empty =
                resolveInboxContactPhoneNumbers(
                    context = context,
                    contactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "301"),
                )
            assertTrue(empty.isEmpty())
        }

    @Test
    fun `ConversationMoveRuleScreen inserts plain-text contact for single, multi-number, and empty phone cases without staging MMS`() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        seedSampleContacts()

        var nextPickedContactUri: Uri? = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "101")
        var currentDraft by mutableStateOf("")
        val stagedAttachments = mutableListOf<List<Uri>>()
        val feedbackMessages = mutableListOf<String>()
        val registryOwner =
            fakeContactActivityResultRegistryOwner(
                shouldGrantPermission = { true },
                nextPickedContactUri = { nextPickedContactUri },
            )

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state = sampleUiState().copy(replyDraft = currentDraft),
                        onReplyDraftChanged = { currentDraft = it },
                        onAddAttachments = { stagedAttachments += it },
                        onShowActionFeedback = { feedbackMessages += it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Single-number contact into empty draft
        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact_text").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { currentDraft.isNotEmpty() }
        assertEquals("Ananya Sharma: +91 98201 44510", currentDraft)
        assertTrue(stagedAttachments.isEmpty())

        // 2. Multi-number contact into non-empty draft -> shows chooser dialog and appends with space separator
        nextPickedContactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "201")
        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact_text").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodesWithTag("conversation_multi_number_picker_dialog")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("conversation_multi_number_option_1").performClick()
        composeRule.waitForIdle()
        assertEquals("Ananya Sharma: +91 98201 44510 Anand Verma: +91 98112 00001", currentDraft)
        assertTrue(stagedAttachments.isEmpty())

        // 3. Contact with no phone number -> shows feedback without modifying draft or staging attachments
        nextPickedContactUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, "301")
        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact_text").performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { feedbackMessages.isNotEmpty() }
        assertEquals("Ananya Sharma: +91 98201 44510 Anand Verma: +91 98112 00001", currentDraft)
        assertEquals(listOf(context.getString(R.string.inbox_contact_no_phone_number)), feedbackMessages)
        assertTrue(stagedAttachments.isEmpty())
    }

    private fun seedSampleContacts() {
        fakeContactsProvider.contactRows +=
            listOf(
                FakeInboxContact("101", "Ananya Sharma"),
                FakeInboxContact("201", "Anand Verma"),
                FakeInboxContact("301", "No Phone"),
            )
        fakeContactsProvider.phoneRows +=
            listOf(
                FakeInboxPhone("101", "Ananya Sharma", "+91 98201 44510", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE),
                FakeInboxPhone("201", "Anand Verma", "+91 98112 77320", ContactsContract.CommonDataKinds.Phone.TYPE_WORK),
                FakeInboxPhone("201", "Anand Verma", "+91 98112 00001", ContactsContract.CommonDataKinds.Phone.TYPE_HOME),
            )
    }

    @Test
    fun `ConversationMoveRuleScreen gates contact text insert on READ_CONTACTS and degrades cleanly when denied`() {
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        val launchedContracts = mutableListOf<String>()
        var grantPermission = false
        val feedbackMessages = mutableListOf<String>()
        val registryOwner =
            fakeContactActivityResultRegistryOwner(
                onLaunchContract = { launchedContracts += it },
                shouldGrantPermission = { grantPermission },
                nextPickedContactUri = { null },
            )

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state = sampleUiState(),
                        onAddAttachments = {},
                        onShowActionFeedback = { feedbackMessages += it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact_text").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("RequestPermission"), launchedContracts)
        assertEquals(listOf(context.getString(R.string.inbox_insert_contact_permission_denied)), feedbackMessages)

        launchedContracts.clear()
        grantPermission = true
        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact_text").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("RequestPermission", "PickContact"), launchedContracts)
    }

    private fun sampleUiState(): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919820100101"),
            messages = emptyList(),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            contactDisplayName = "Aarav",
            isSmsRoleHeld = true,
        )

    private fun fakeContactActivityResultRegistryOwner(
        onLaunchContract: (String) -> Unit = {},
        shouldGrantPermission: () -> Boolean,
        nextPickedContactUri: () -> Uri?,
    ): ActivityResultRegistryOwner =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I : Any?, O : Any?> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        val contractName = contract::class.java.simpleName
                        onLaunchContract(contractName)
                        when (contractName) {
                            "RequestPermission" -> dispatchResult(requestCode, shouldGrantPermission())
                            "PickContact" -> dispatchResult(requestCode, nextPickedContactUri())
                        }
                    }
                }
        }
}

private data class FakeInboxContact(
    val id: String,
    val displayName: String,
)

private data class FakeInboxPhone(
    val contactId: String,
    val displayName: String,
    val number: String,
    val type: Int,
)

private class FakeInboxContactsProvider : ContentProvider() {
    val contactRows = mutableListOf<FakeInboxContact>()
    val phoneRows = mutableListOf<FakeInboxPhone>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val path = uri.path.orEmpty()
        return when {
            path.contains("/data/phones") -> {
                val targetId = selectionArgs?.firstOrNull()
                val cursor =
                    MatrixCursor(
                        arrayOf(
                            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                            ContactsContract.CommonDataKinds.Phone.NUMBER,
                            ContactsContract.CommonDataKinds.Phone.TYPE,
                            ContactsContract.CommonDataKinds.Phone.LABEL,
                        ),
                    )
                phoneRows
                    .filter { targetId == null || it.contactId == targetId }
                    .forEach { row ->
                        cursor.addRow(arrayOf<Any?>(row.displayName, row.number, row.type, null))
                    }
                cursor
            }
            path.contains("/contacts/") -> {
                val targetId = uri.lastPathSegment
                val cursor =
                    MatrixCursor(
                        arrayOf(
                            ContactsContract.Contacts._ID,
                            ContactsContract.Contacts.DISPLAY_NAME,
                        ),
                    )
                contactRows
                    .filter { it.id == targetId }
                    .forEach { row ->
                        cursor.addRow(arrayOf<Any?>(row.id, row.displayName))
                    }
                cursor
            }
            else -> MatrixCursor(arrayOf(ContactsContract.Contacts._ID))
        }
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}

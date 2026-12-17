package com.mysmsapp.privatesms

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveAm1AppTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `IncomingComposeUriValidator accepts valid external content URIs and rejects unsafe URIs`() {
        val ownPkg = "com.mysmsapp.privatesms"
        assertTrue(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "content://com.example.gallery/media/photo1.jpg",
                ownPackageName = ownPkg,
            ),
        )
        assertFalse(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "content://com.mysmsapp.privatesms.fileprovider/private/db.sqlite",
                ownPackageName = ownPkg,
            ),
        )
        assertFalse(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "content://settings/secure",
                ownPackageName = ownPkg,
            ),
        )
        assertFalse(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "content://attacker@com.example.gallery/photo.jpg",
                ownPackageName = ownPkg,
            ),
        )
        assertFalse(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "content://com.example.gallery/media/../secret.txt",
                ownPackageName = ownPkg,
            ),
        )
        assertFalse(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "content://com.example.gallery/media/%2e%2e/secret.txt",
                ownPackageName = ownPkg,
            ),
        )
        assertFalse(
            IncomingComposeUriValidator.isValidContentAttachmentUri(
                rawUri = "file:///etc/passwd",
                ownPackageName = ownPkg,
            ),
        )
    }

    @Test
    fun `ComposeSmsEntryActivity drops traversal, settings, and internal content URIs before forwarding`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val traversalIntent =
            Intent(context, ComposeSmsEntryActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "image/jpeg"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_STREAM, Uri.parse("content://com.example.gallery/media/%2e%2e/secret.jpg"))
            }

        ActivityScenario.launch<ComposeSmsEntryActivity>(traversalIntent).use {
            shadowOf(Looper.getMainLooper()).idle()
            val forwarded = shadowOf(context.applicationContext as Application).nextStartedActivity
            assertNotNull(forwarded)
            assertTrue(
                "Path-traversal content URIs must be stripped",
                forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS).isNullOrEmpty(),
            )
        }

        val internalProviderIntent =
            Intent(context, ComposeSmsEntryActivity::class.java).apply {
                action = Intent.ACTION_SEND
                type = "application/octet-stream"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(
                    Intent.EXTRA_STREAM,
                    Uri.parse("content://${context.packageName}.fileprovider/databases/vault.db"),
                )
            }

        ActivityScenario.launch<ComposeSmsEntryActivity>(internalProviderIntent).use {
            shadowOf(Looper.getMainLooper()).idle()
            val forwarded = shadowOf(context.applicationContext as Application).nextStartedActivity
            assertNotNull(forwarded)
            assertTrue(
                "Internal app provider URIs must be stripped",
                forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS).isNullOrEmpty(),
            )
        }
    }

    @Test
    fun `extractComposeDraftFromActivityIntent filters out internal and traversal URIs`() {
        val intent =
            Intent().apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, "+15551234567")
                putExtra(ComposeDestination.EXTRA_BODY, "Hello")
                putStringArrayListExtra(
                    ComposeDestination.EXTRA_ATTACHMENT_URIS,
                    arrayListOf(
                        "content://com.example.gallery/media/safe.jpg",
                        "content://com.mysmsapp.privatesms.provider/internal",
                        "content://com.example.gallery/%2e%2e/secret",
                        "file:///data/local/tmp/x",
                    ),
                )
            }

        val draft =
            extractComposeDraftFromActivityIntent(
                source = intent,
                ownPackageName = "com.mysmsapp.privatesms",
            )
        assertNotNull(draft)
        assertEquals(listOf("content://com.example.gallery/media/safe.jpg"), draft!!.attachmentUris)
    }

    @Test
    fun `OnboardingRestoreScreen invokes restore backup, import XML, and skip callbacks`() {
        var restoreClicked = 0
        var xmlClicked = 0
        var skipClicked = 0

        composeRule.setContent {
            MySmsTheme {
                OnboardingRestoreScreen(
                    onRestoreBackupClick = { restoreClicked++ },
                    onImportXmlClick = { xmlClicked++ },
                    onSkipToInboxClick = { skipClicked++ },
                )
            }
        }

        composeRule.onNodeWithTag(OnboardingRestoreTestTags.SCREEN).assertIsDisplayed()
        composeRule.onNodeWithTag(OnboardingRestoreTestTags.RESTORE_BACKUP_BUTTON).performClick()
        composeRule.onNodeWithTag(OnboardingRestoreTestTags.IMPORT_XML_BUTTON).performClick()
        composeRule.onNodeWithTag(OnboardingRestoreTestTags.SKIP_TO_INBOX_BUTTON).performClick()

        assertEquals(1, restoreClicked)
        assertEquals(1, xmlClicked)
        assertEquals(1, skipClicked)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `InboxThreadRow supports single-tap avatar selection, custom accessibility action, and Spacebar shortcut`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:am1",
                threadId = 42L,
                senderAddress = "+15550001111",
                displayTitle = "Alex",
                avatarInitials = "A",
                snippet = "See you soon",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "1m",
                unreadCount = 1,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )
        var selectionToggles = 0

        composeRule.setContent {
            MySmsTheme {
                InboxThreadRow(
                    thread = thread,
                    paletteIndex = 0,
                    isSelected = false,
                    onClick = {},
                    onLongClick = { selectionToggles++ },
                )
            }
        }

        // 1. Single-tap on 48dp avatar toggles selection
        composeRule.onNodeWithTag(InboxTestTags.threadSelectAvatar(thread.threadKey)).performClick()
        assertEquals(1, selectionToggles)

        // 2. Custom accessibility action toggles selection
        val rowSemantics = composeRule.onNodeWithTag(InboxTestTags.threadRow(thread.threadKey)).fetchSemanticsNode()
        val selectAction =
            rowSemantics.config[SemanticsActions.CustomActions]
                .firstOrNull { it.label.contains("Select", ignoreCase = true) }
        assertNotNull("CustomAccessibilityAction for selecting conversation must exist", selectAction)
        composeRule.runOnIdle { selectAction!!.action() }
        assertEquals(2, selectionToggles)

        // 3. Hardware keyboard Spacebar toggles selection
        composeRule
            .onNodeWithTag(InboxTestTags.threadRow(thread.threadKey))
            .requestFocus()
            .performKeyInput {
                pressKey(Key.Spacebar)
            }
        composeRule.waitForIdle()
        assertEquals(3, selectionToggles)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun `InboxSwipeActionBackground renders STAR action across Light, Dark, and AMOLED themes`() {
        val thread =
            InboxThreadSummary(
                threadKey = "thread:star",
                threadId = 43L,
                senderAddress = "+15550002222",
                displayTitle = "Sam",
                avatarInitials = "S",
                snippet = "Important note",
                timestampEpochMs = 1_765_500_000_000L,
                formattedTimestamp = "2m",
                unreadCount = 0,
                isMms = false,
                category = SmsCategory.PERSONAL,
            )

        composeRule.setContent {
            listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED).forEach { pref ->
                MySmsTheme(themePreference = pref) {
                    InboxSwipeActionBackground(
                        direction = SwipeToDismissBoxValue.EndToStart,
                        thread = thread,
                        leftSwipeAction = InboxSwipeAction.STAR,
                        rightSwipeAction = InboxSwipeAction.MOVE_TO,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(3, composeRule.onAllNodesWithText("Star").fetchSemanticsNodes().size)
    }
}

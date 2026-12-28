package com.mysmsapp.privatesms.core.designsystem

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EnumStringResolversTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun inboxFilterTab_labelResCoversEveryEntryWithUniqueNonBlankStrings() {
        val resolved =
            InboxFilterTab.entries.associateWith { tab ->
                val resId = tab.labelRes()
                assertNotEquals("Expected non-zero string resource for $tab", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $tab", text.isNotBlank())
                text
            }

        assertEquals(InboxFilterTab.entries.size, resolved.values.toSet().size)
        assertEquals("All Messages", resolved[InboxFilterTab.ALL_MESSAGES])
        assertEquals("Personal", resolved[InboxFilterTab.PERSONAL])
        assertEquals("Transactions", resolved[InboxFilterTab.TRANSACTIONS])
        assertEquals("Promotions", resolved[InboxFilterTab.PROMOTIONS])
        assertEquals("Starred", resolved[InboxFilterTab.STARRED])
        assertEquals("Archived", resolved[InboxFilterTab.ARCHIVED])
    }

    @Test
    fun inboxSwipeAction_labelResCoversEveryEntryWithUniqueNonBlankStrings() {
        val resolved =
            InboxSwipeAction.entries.associateWith { action ->
                val resId = action.labelRes()
                assertNotEquals("Expected non-zero string resource for $action", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $action", text.isNotBlank())
                text
            }

        assertEquals(InboxSwipeAction.entries.size, resolved.values.toSet().size)
        assertEquals("Off", resolved[InboxSwipeAction.OFF])
        assertEquals("Pin / Unpin", resolved[InboxSwipeAction.PIN])
        assertEquals("Mark read / unread", resolved[InboxSwipeAction.MARK_READ_UNREAD])
        assertEquals("Archive", resolved[InboxSwipeAction.ARCHIVE])
        assertEquals("Move to", resolved[InboxSwipeAction.MOVE_TO])
        assertEquals("Star", resolved[InboxSwipeAction.STAR])
        assertEquals("Mute / Unmute", resolved[InboxSwipeAction.MUTE])
        assertEquals("Snooze", resolved[InboxSwipeAction.SNOOZE])
        assertEquals("Move to Trash", resolved[InboxSwipeAction.MOVE_TO_TRASH])
    }

    @Test
    fun otpRetentionWindow_labelResCoversEveryEntryWithUniqueNonBlankStrings() {
        val resolved =
            OtpRetentionWindow.entries.associateWith { window ->
                val resId = window.labelRes()
                assertNotEquals("Expected non-zero string resource for $window", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $window", text.isNotBlank())
                text
            }

        assertEquals(OtpRetentionWindow.entries.size, resolved.values.toSet().size)
        assertEquals("Off", resolved[OtpRetentionWindow.OFF])
        assertEquals("1 day", resolved[OtpRetentionWindow.DAYS_1])
        assertEquals("3 days", resolved[OtpRetentionWindow.DAYS_3])
        assertEquals("7 days", resolved[OtpRetentionWindow.DAYS_7])
        assertEquals("30 days", resolved[OtpRetentionWindow.DAYS_30])
    }

    @Test
    fun folderRetentionWindow_labelResCoversEveryEntryWithUniqueNonBlankStrings() {
        val resolved =
            FolderRetentionWindow.entries.associateWith { window ->
                val resId = window.labelRes()
                assertNotEquals("Expected non-zero string resource for $window", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $window", text.isNotBlank())
                text
            }

        assertEquals(FolderRetentionWindow.entries.size, resolved.values.toSet().size)
        assertEquals("Off", resolved[FolderRetentionWindow.OFF])
        assertEquals("7 days", resolved[FolderRetentionWindow.DAYS_7])
        assertEquals("30 days", resolved[FolderRetentionWindow.DAYS_30])
        assertEquals("1 year", resolved[FolderRetentionWindow.DAYS_365])
    }

    @Test
    fun messageProtocol_labelResCoversEveryEntryWithUniqueNonBlankStrings() {
        val resolved =
            MessageProtocol.entries.associateWith { protocol ->
                val resId = protocol.labelRes()
                assertNotEquals("Expected non-zero string resource for $protocol", 0, resId)
                val text = context.getString(resId)
                assertTrue("Expected non-blank label for $protocol", text.isNotBlank())
                text
            }

        assertEquals(MessageProtocol.entries.size, resolved.values.toSet().size)
        assertEquals("SMS", resolved[MessageProtocol.SMS])
        assertEquals("MMS", resolved[MessageProtocol.MMS])
    }
}

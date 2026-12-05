package com.rupeevault.privatesms

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rupeevault.privatesms.core.database.OfflinePassbookRepository
import com.rupeevault.privatesms.core.database.PrivateSmsDatabase
import com.rupeevault.privatesms.core.designsystem.PassbookColors
import com.rupeevault.privatesms.core.designsystem.RupeeVaultTheme
import com.rupeevault.privatesms.feature.finance.PassbookScreen
import com.rupeevault.privatesms.feature.finance.PassbookUiState
import com.rupeevault.privatesms.feature.finance.PassbookViewModel
import com.rupeevault.privatesms.feature.inbox.AllMessagesScreen
import com.rupeevault.privatesms.feature.reminders.RemindersScreen

enum class TopLevelTab(val label: String) {
    MESSAGES("Messages"),
    REMINDERS("Reminders"),
    FINANCE("Finance"),
    SEARCH("Search")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Enforce SPEC.md Section 5.3: FLAG_SECURE on Finance views
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        val db = PrivateSmsDatabase.buildEncrypted(applicationContext)
        val repository = OfflinePassbookRepository(db.passbookDao())
        val viewModel = PassbookViewModel(repository = repository)

        setContent {
            RupeeVaultTheme {
                val uiState by viewModel.uiState.collectAsState()
                RupeeVaultAppShell(
                    uiState = uiState,
                    onToggleHideBalances = viewModel::toggleHideBalances,
                    onToggleFinanceLock = viewModel::toggleFinanceLock,
                    onSelectTransaction = viewModel::selectTransaction,
                    onApplyOverride = viewModel::applyTransactionOverride,
                    onHighlightSms = viewModel::highlightSourceSms
                )
            }
        }
    }
}

@Composable
fun RupeeVaultAppShell(
    uiState: PassbookUiState,
    onToggleHideBalances: () -> Unit,
    onToggleFinanceLock: () -> Unit,
    onSelectTransaction: (String?) -> Unit,
    onApplyOverride: (String, com.rupeevault.privatesms.core.model.FinancialTransactionState, String?) -> Unit,
    onHighlightSms: (String?) -> Unit,
    initialTab: TopLevelTab = TopLevelTab.FINANCE
) {
    var currentTab by remember { mutableStateOf(initialTab) }
    var searchQuery by remember { mutableStateOf("") }

    Scaffold(
        containerColor = PassbookColors.Surface,
        bottomBar = {
            PrimaryBottomNavigation(
                currentTab = currentTab,
                onSelectTab = { currentTab = it }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                TopLevelTab.FINANCE -> PassbookScreen(
                    state = uiState,
                    onToggleHideBalances = onToggleHideBalances,
                    onToggleFinanceLock = onToggleFinanceLock,
                    onSelectTransaction = onSelectTransaction,
                    onApplyOverride = onApplyOverride,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        currentTab = TopLevelTab.MESSAGES
                    }
                )
                TopLevelTab.REMINDERS -> RemindersScreen(
                    reminders = uiState.summary.syncedReminders,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        currentTab = TopLevelTab.MESSAGES
                    }
                )
                TopLevelTab.MESSAGES -> AllMessagesScreen(
                    messages = uiState.messages,
                    highlightedSmsId = uiState.highlightedSmsId
                )
                TopLevelTab.SEARCH -> OfflineSearchTab(
                    state = uiState,
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        currentTab = TopLevelTab.MESSAGES
                    }
                )
            }
        }
    }
}

@Composable
private fun OfflineSearchTab(
    state: PassbookUiState,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenSourceSms: (String) -> Unit
) {
    val filtered = remember(state.messages, query) {
        if (query.isBlank()) state.messages
        else state.messages.filter {
            it.body.contains(query, ignoreCase = true) ||
                it.senderAddress.contains(query, ignoreCase = true) ||
                it.smsId.contains(query, ignoreCase = true)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("Offline FTS Search (RRN, UMN, Merchant, Sender)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        AllMessagesScreen(
            messages = filtered,
            highlightedSmsId = state.highlightedSmsId,
            modifier = Modifier.clickable { filtered.firstOrNull()?.let { onOpenSourceSms(it.smsId) } }
        )
    }
}

@Composable
fun PrimaryBottomNavigation(
    currentTab: TopLevelTab,
    onSelectTab: (TopLevelTab) -> Unit
) {
    Surface(
        color = PassbookColors.SurfaceContainerLowest,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BottomNavPill(
                tab = TopLevelTab.MESSAGES,
                icon = Icons.Outlined.Sms,
                selected = currentTab == TopLevelTab.MESSAGES,
                onClick = { onSelectTab(TopLevelTab.MESSAGES) }
            )
            BottomNavPill(
                tab = TopLevelTab.REMINDERS,
                icon = Icons.Outlined.NotificationsActive,
                selected = currentTab == TopLevelTab.REMINDERS,
                onClick = { onSelectTab(TopLevelTab.REMINDERS) }
            )
            BottomNavPill(
                tab = TopLevelTab.FINANCE,
                icon = if (currentTab == TopLevelTab.FINANCE) {
                    Icons.Filled.AccountBalanceWallet
                } else {
                    Icons.Outlined.AccountBalanceWallet
                },
                selected = currentTab == TopLevelTab.FINANCE,
                onClick = { onSelectTab(TopLevelTab.FINANCE) }
            )
            BottomNavPill(
                tab = TopLevelTab.SEARCH,
                icon = Icons.Outlined.Search,
                selected = currentTab == TopLevelTab.SEARCH,
                onClick = { onSelectTab(TopLevelTab.SEARCH) }
            )
        }
    }
}

@Composable
private fun BottomNavPill(
    tab: TopLevelTab,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bgColor = if (selected) PassbookColors.PrimaryContainer else Color.Transparent
    val fgColor = if (selected) PassbookColors.OnPrimaryContainer else PassbookColors.OnSurfaceVariant

    Column(
        modifier = Modifier
            .background(bgColor, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("nav_tab_${tab.name}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = tab.label,
            tint = fgColor,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = tab.label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fgColor
        )
    }
}

package com.musa.ai.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.musa.ai.SwipeTabs

/**
 * Musa Conversational UI — side drawer (Phase 2).
 *
 * This is where the secondary destinations live now: Memory, Proof
 * dashboard, Settings. The old top bar crowded them into every chat; here
 * they are one tap away instead.
 *
 * Phone control has TWO entries (ChatGPT design review): this drawer item,
 * and typing a natural request in the chat. The drawer item sends the
 * prompt "ما المهام التي تستطيع تنفيذها على هاتفي؟" into the same chat
 * system — it is not a separate screen.
 *
 * Items without a backend (search, spaces, recent) are shown greyed with a
 * "قريباً" badge and do nothing on tap: the app keeps only the current
 * conversation in memory, so there is no history to search yet. They are
 * placeholders, not dead buttons pretending to work.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDrawer(
    onNewChat: () -> Unit,
    savedConversationIds: List<String> = emptyList(),
    savedConversationTitles: Map<String, String> = emptyMap(),
    onOpenConversation: (String) -> Unit = {},
    onOpenMemory: () -> Unit,
    onOpenDashboard: () -> Unit,
    onOpenAgents: () -> Unit = {},
    onOpenDebate: () -> Unit = {},
    onOpenLiveWindow: () -> Unit = {},
    onOpenLinux: () -> Unit = {},
    onOpenPlugins: () -> Unit = {},
    onPhoneControl: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Nav batch1 #101: bottom search filters saved conversations by title.
    var query by remember { mutableStateOf("") }
    val visibleIds = savedConversationIds.filter { id ->
        query.isBlank() || (savedConversationTitles[id] ?: "").contains(query.trim(), ignoreCase = true)
    }
    ModalDrawerSheet(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = "موسى AI",
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = "مساعدك الذكي",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        HorizontalDivider()
        // Nav batch2 #61/#66: swipe between conversations and tools tabs.
        SwipeTabs(tabs = listOf("المحادثات", "الأدوات")) { tab ->
            Column {
                if (tab == 0) {
                    NavigationDrawerItem(
                        label = { Text("محادثة جديدة") },
                        selected = false,
                        onClick = { onClose(); onNewChat() },
                        icon = { Icon(Icons.Filled.Add, contentDescription = null) }
                    )
                    Text("المحادثات المحفوظة", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    visibleIds.take(10).forEachIndexed { index, id ->
                        NavigationDrawerItem(label = { Text(savedConversationTitles[id]?.takeIf { it.isNotBlank() } ?: "محادثة ${index + 1}", maxLines = 1) }, selected = false, onClick = { onClose(); onOpenConversation(id) }, icon = { Icon(Icons.Filled.History, contentDescription = null) })
                    }
                    // Nav batch1 #101: bottom search stays at the bottom.
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("ابحث في المحادثات…") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "بحث") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                } else {
                    NavigationDrawerItem(
                        label = { Text("مساحات موسى") },
                        selected = false,
                        onClick = { /* no backend yet — see KDoc */ },
                        icon = { Icon(Icons.Filled.GridView, contentDescription = null) },
                        badge = { Text("قريباً", style = MaterialTheme.typography.labelSmall) }
                    )
                    NavigationDrawerItem(label = { Text("الذاكرة") }, selected = false, onClick = { onClose(); onOpenMemory() }, icon = { Icon(Icons.Filled.Memory, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("لوحة الإثبات والأداء") }, selected = false, onClick = { onClose(); onOpenDashboard() }, icon = { Icon(Icons.Filled.Assessment, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("الوكلاء الحاضنة") }, selected = false, onClick = { onClose(); onOpenAgents() }, icon = { Icon(Icons.Filled.SmartToy, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("المناظرة") }, selected = false, onClick = { onClose(); onOpenDebate() }, icon = { Icon(Icons.Filled.Forum, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("النافذة الحية") }, selected = false, onClick = { onClose(); onOpenLiveWindow() }, icon = { Icon(Icons.Filled.LiveTv, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("لينكس") }, selected = false, onClick = { onClose(); onOpenLinux() }, icon = { Icon(Icons.Filled.Terminal, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("الإضافات") }, selected = false, onClick = { onClose(); onOpenPlugins() }, icon = { Icon(Icons.Filled.Extension, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("التحكم في الهاتف") }, selected = false, onClick = { onClose(); onPhoneControl() }, icon = { Icon(Icons.Filled.PhoneAndroid, contentDescription = null) })
                    NavigationDrawerItem(label = { Text("الإعدادات") }, selected = false, onClick = { onClose(); onOpenSettings() }, icon = { Icon(Icons.Filled.Settings, contentDescription = null) })
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

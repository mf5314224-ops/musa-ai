package com.musa.ai

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Plugin cards: a browsable catalog of Musa AI capabilities with an
 * enable/disable switch per plugin, persisted in SharedPreferences.
 *
 * Honesty rules:
 * - [MusaPlugin.available] is false for capabilities that do not exist yet;
 *   such cards are labelled "غير متاح بعد" and their switch is disabled.
 *   Toggling one on is refused by [togglePlugin] too, not only in the UI.
 * - A switch records the user's preference only. It does not by itself
 *   grant Android permissions or bypass the approval tier: phone control
 *   still needs the accessibility service, and ASK_* tiers still ask.
 */

/** How much approval a plugin needs before the agent may use it. */
enum class PluginApprovalTier(val labelAr: String, val descAr: String) {
    AUTO("تلقائي", "يعمل بدون سؤال"),
    ASK_ONCE("موافقة مرة", "يسأل أول مرة فقط"),
    ASK_EVERY_TIME("موافقة كل مرة", "يسأل قبل كل استخدام"),
}

enum class PluginCategory(val labelAr: String) {
    SYSTEM("النظام"),
    DEVICE("الهاتف"),
    KNOWLEDGE("المعرفة"),
    AUTOMATION("الأتمتة"),
    COMMUNICATION("التواصل"),
}

data class MusaPlugin(
    val id: String,
    val titleAr: String,
    val descAr: String,
    val category: PluginCategory,
    val approvalTier: PluginApprovalTier,
    /** Current enabled state (catalog default, then the saved preference). */
    val enabled: Boolean,
    /** False = capability does not exist yet; shown honestly, cannot enable. */
    val available: Boolean,
    /** Short honest note, e.g. what is missing or what else is required. */
    val availabilityNoteAr: String,
)

/**
 * Built-in catalog. Availability reflects the app as of CI #212:
 * memory/share/files exist; phone control exists via the accessibility
 * bridge (opt-in, asks every time); in-app browser is not built yet, so it is marked unavailable;
 * terminal (in-app Linux) and voice exist with stated prerequisites.
 */
val BUILT_IN_PLUGINS: List<MusaPlugin> = listOf(
    MusaPlugin(
        id = "terminal",
        titleAr = "الطرفية",
        descAr = "تشغيل أوامر لينكس داخل التطبيق.",
        category = PluginCategory.SYSTEM,
        approvalTier = PluginApprovalTier.ASK_EVERY_TIME,
        enabled = false,
        available = true,
        availabilityNoteAr = "متاح بعد تثبيت لينكس من شاشته داخل التطبيق.",
    ),
    MusaPlugin(
        id = "files",
        titleAr = "الملفات",
        descAr = "قراءة وكتابة ملفات التطبيق والمحادثات المحفوظة.",
        category = PluginCategory.SYSTEM,
        approvalTier = PluginApprovalTier.ASK_ONCE,
        enabled = true,
        available = true,
        availabilityNoteAr = "متاح لملفات التطبيق فقط.",
    ),
    MusaPlugin(
        id = "browser",
        titleAr = "المتصفح",
        descAr = "فتح صفحات الويب وقراءتها من داخل التطبيق.",
        category = PluginCategory.KNOWLEDGE,
        approvalTier = PluginApprovalTier.ASK_ONCE,
        enabled = false,
        available = false,
        availabilityNoteAr = "غير متاح بعد — لا يوجد متصفح داخل التطبيق حتى الآن.",
    ),
    MusaPlugin(
        id = "phone_control",
        titleAr = "التحكم في الهاتف",
        descAr = "قراءة الشاشة والضغط والكتابة عبر خدمة الإتاحة، مع زر إيقاف فوري.",
        category = PluginCategory.DEVICE,
        approvalTier = PluginApprovalTier.ASK_EVERY_TIME,
        enabled = false,
        available = true,
        availabilityNoteAr = "يتطلب تفعيل خدمة الإتاحة يدويًا من إعدادات الهاتف. لا كلمات مرور أبدًا.",
    ),
    MusaPlugin(
        id = "memory",
        titleAr = "الذاكرة",
        descAr = "تذكّر المحادثات والمعلومات المحفوظة والبحث فيها.",
        category = PluginCategory.KNOWLEDGE,
        approvalTier = PluginApprovalTier.AUTO,
        enabled = true,
        available = true,
        availabilityNoteAr = "متاح.",
    ),
    MusaPlugin(
        id = "scheduler",
        titleAr = "الجدولة",
        descAr = "تشغيل مهام وتذكيرات في أوقات محددة.",
        category = PluginCategory.AUTOMATION,
        approvalTier = PluginApprovalTier.ASK_ONCE,
        enabled = false,
        available = true,
        availabilityNoteAr = "متاح — المهام المجدولة تحتاج موافقتك قبل إنشائها.",
    ),
    MusaPlugin(
        id = "share",
        titleAr = "المشاركة",
        descAr = "مشاركة المحادثات والنصوص مع تطبيقات أخرى.",
        category = PluginCategory.COMMUNICATION,
        approvalTier = PluginApprovalTier.ASK_EVERY_TIME,
        enabled = true,
        available = true,
        availabilityNoteAr = "متاح — لا يُرسل شيء بدون تأكيدك.",
    ),
    MusaPlugin(
        id = "voice",
        titleAr = "الصوت",
        descAr = "التحدث مع موسى والاستماع إلى ردوده صوتيًا.",
        category = PluginCategory.COMMUNICATION,
        approvalTier = PluginApprovalTier.ASK_ONCE,
        enabled = false,
        available = true,
        availabilityNoteAr = "متاح — يحتاج إذن الميكروفون ومفتاح Gemini في الإعدادات.",
    ),
)

// ------------------------------------------------------------------
// Pure logic (unit-tested in PluginPipTest.kt — no Android dependencies)
// ------------------------------------------------------------------

/** Light Arabic normalisation so search matches common spelling variants. */
fun normalizePluginQuery(text: String): String {
    val builder = StringBuilder()
    for (ch in text.trim().lowercase()) {
        when (ch) {
            'إ', 'أ', 'آ' -> builder.append('ا')
            'ة' -> builder.append('ه')
            'ى' -> builder.append('ي')
            'ؤ' -> builder.append('و')
            'ئ' -> builder.append('ي')
            // Arabic diacritics (tashkeel) are dropped.
            in '\u064B'..'\u065F', '\u0670' -> Unit
            else -> builder.append(ch)
        }
    }
    return builder.toString().replace(Regex("\\s+"), " ")
}

/**
 * Pure filter/search over the catalog. A blank [query] matches everything;
 * null [category]/[tier] mean "no restriction".
 */
fun filterPlugins(
    plugins: List<MusaPlugin>,
    query: String = "",
    category: PluginCategory? = null,
    tier: PluginApprovalTier? = null,
    onlyEnabled: Boolean = false,
): List<MusaPlugin> {
    val needle = normalizePluginQuery(query)
    return plugins.filter { plugin ->
        if (category != null && plugin.category != category) return@filter false
        if (tier != null && plugin.approvalTier != tier) return@filter false
        if (onlyEnabled && !plugin.enabled) return@filter false
        if (needle.isEmpty()) return@filter true
        val haystack = normalizePluginQuery(
            "${plugin.id} ${plugin.titleAr} ${plugin.descAr} " +
                "${plugin.category.labelAr} ${plugin.approvalTier.labelAr}",
        )
        needle.split(' ').all { token -> token.isEmpty() || haystack.contains(token) }
    }
}

/**
 * Pure toggle. Unknown ids leave the list unchanged, and an unavailable
 * plugin can never be switched on (switching it off is always allowed).
 */
fun togglePlugin(plugins: List<MusaPlugin>, id: String, enabled: Boolean): List<MusaPlugin> =
    plugins.map { plugin ->
        when {
            plugin.id != id -> plugin
            enabled && !plugin.available -> plugin.copy(enabled = false)
            else -> plugin.copy(enabled = enabled)
        }
    }

/** Ids of currently enabled plugins (for persistence). */
fun enabledPluginIds(plugins: List<MusaPlugin>): Set<String> =
    plugins.filter { it.enabled && it.available }.map { it.id }.toSet()

/**
 * Applies a saved enabled-id set to the catalog. A null set means "nothing
 * saved yet" and keeps catalog defaults; unavailable plugins stay off even
 * if a stale saved set contains them.
 */
fun applyEnabledPluginIds(
    plugins: List<MusaPlugin>,
    enabledIds: Set<String>?,
): List<MusaPlugin> {
    if (enabledIds == null) {
        return plugins.map { if (it.available) it else it.copy(enabled = false) }
    }
    return plugins.map { plugin ->
        plugin.copy(enabled = plugin.available && plugin.id in enabledIds)
    }
}

// ------------------------------------------------------------------
// Persistence (SharedPreferences "musa_plugins")
// ------------------------------------------------------------------

const val PLUGIN_PREFS_NAME: String = "musa_plugins"
private const val PLUGIN_PREFS_KEY_ENABLED_IDS: String = "enabled_ids"

/** Saved enabled ids, or null when the user has never changed a switch. */
fun loadEnabledPluginIds(context: Context): Set<String>? {
    val prefs = context.getSharedPreferences(PLUGIN_PREFS_NAME, Context.MODE_PRIVATE)
    if (!prefs.contains(PLUGIN_PREFS_KEY_ENABLED_IDS)) return null
    // Copy: the returned set must not be mutated by callers.
    return prefs.getStringSet(PLUGIN_PREFS_KEY_ENABLED_IDS, emptySet())?.toSet()
}

fun saveEnabledPluginIds(context: Context, enabledIds: Set<String>) {
    context.getSharedPreferences(PLUGIN_PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putStringSet(PLUGIN_PREFS_KEY_ENABLED_IDS, enabledIds.toSet())
        .apply()
}

// ------------------------------------------------------------------
// UI
// ------------------------------------------------------------------

@Composable
fun PluginCardsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var plugins by remember {
        mutableStateOf(applyEnabledPluginIds(BUILT_IN_PLUGINS, loadEnabledPluginIds(context)))
    }
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf<PluginCategory?>(null) }
    var tier by remember { mutableStateOf<PluginApprovalTier?>(null) }

    val visible = remember(plugins, query, category, tier) {
        filterPlugins(plugins, query = query, category = category, tier = tier)
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("الإضافات", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("رجوع") }
        }
        Text(
            "فعّل أو عطّل قدرات موسى. الإضافة غير المتاحة بعد لا يمكن تفعيلها، " +
                "والتفعيل لا يلغي طلب الموافقة المكتوب على البطاقة.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(12.dp))

        // Category filter chips.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PluginFilterChip(
                label = "كل الفئات",
                selected = category == null,
                onClick = { category = null },
            )
            PluginCategory.values().forEach { entry ->
                PluginFilterChip(
                    label = entry.labelAr,
                    selected = category == entry,
                    onClick = { category = if (category == entry) null else entry },
                )
            }
        }
        Spacer(Modifier.height(8.dp))

        // Approval-tier filter chips.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PluginFilterChip(
                label = "كل مستويات الموافقة",
                selected = tier == null,
                onClick = { tier = null },
            )
            PluginApprovalTier.values().forEach { entry ->
                PluginFilterChip(
                    label = entry.labelAr,
                    selected = tier == entry,
                    onClick = { tier = if (tier == entry) null else entry },
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        if (visible.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "لا توجد إضافات مطابقة لبحثك.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    "جرّب كلمة أخرى أو امسح الفلاتر.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(visible, key = { it.id }) { plugin ->
                    PluginCard(
                        plugin = plugin,
                        onToggle = { enabled ->
                            plugins = togglePlugin(plugins, plugin.id, enabled)
                            saveEnabledPluginIds(context, enabledPluginIds(plugins))
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        // Bottom search field, always reachable above the keyboard.
        Text(McpGate.policyAr(), style = MaterialTheme.typography.bodySmall)
        McpLiveCall()
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("ابحث في الإضافات") },
            placeholder = { Text("مثال: ذاكرة، هاتف، مشاركة") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PluginCard(plugin: MusaPlugin, onToggle: (Boolean) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    plugin.titleAr,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = plugin.enabled,
                    onCheckedChange = onToggle,
                    enabled = plugin.available,
                    modifier = Modifier.semantics {
                        contentDescription =
                            if (plugin.available) {
                                "تفعيل إضافة ${plugin.titleAr}"
                            } else {
                                "إضافة ${plugin.titleAr} غير متاحة بعد"
                            }
                    },
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(plugin.descAr, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PluginTagChip(plugin.category.labelAr)
                PluginTagChip("${plugin.approvalTier.labelAr} — ${plugin.approvalTier.descAr}")
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (plugin.available) {
                    plugin.availabilityNoteAr
                } else {
                    "غير متاح بعد. ${plugin.availabilityNoteAr}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (plugin.available) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }
    }
}

@Composable
private fun PluginFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier
            .clickable(onClick = onClick)
            .semantics { contentDescription = "فلتر: $label" },
    ) {
        Text(
            text = if (selected) "✓ $label" else label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun PluginTagChip(label: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun McpLiveCall() {
    var endpoint by remember { mutableStateOf("") }
    var tool by remember { mutableStateOf("list_directory") }
    var argsJson by remember { mutableStateOf("{}") }
    var approved by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column {
        OutlinedTextField(endpoint, { endpoint = it }, label = { Text("رابط MCP (HTTPS)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(tool, { tool = it }, label = { Text("أداة MCP") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(argsJson, { argsJson = it }, label = { Text("وسائط MCP (JSON)") }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = approved, onCheckedChange = { approved = it })
            Text("أوافق على تنفيذ أداة كتابة MCP هذه مرة واحدة")
        }
        TextButton(onClick = {
            scope.launch {
                result = "جارٍ الاتصال…"
                val args = McpArgs.parse(argsJson).getOrElse { result = "وسائط MCP غير صالحة: " + it.message; return@launch }
                result = McpHttpClient(endpoint.trim()).call(tool.trim(), args, approved = approved)
                    .fold({ it.take(500) }, { "فشل MCP: " + (it.message ?: "غير معروف") })
                approved = false
            }
        }) { Text("اتصال MCP حي") }
        if (result.isNotEmpty()) Text(result, style = MaterialTheme.typography.bodySmall)
    }
}

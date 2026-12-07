package com.musa.ai.ui.models

// ─────────────────────────────────────────────────────────────────────────────
// Round 1 deliverable (c) — Model card + ModelRegistry.
// Moved in Round 2 to its integration home:
//   app/src/main/java/com/musa/ai/ui/models/ModelCard.kt
// (package already matched the target location; the round1 copy was deleted
// so exactly one copy exists).
// Round 2 changes (ChatGPT Round 1 critique, sections 3–4):
//   • ModelEntry gains availability (FIRST on the card) + listSection +
//     doNotOfferAsChoice; Gemma 4 E2B is unavailable_now and must never
//     appear as a normal choice.
//   • DEFAULT_MODELS added (was only promised in the Round 1 header) in
//     the new readiness order: available → different use → experimental.
//   • ModelRegistry gains groupBySection(), an experimental filter, and
//     offerableModels(); route() / switchTo() never return a
//     do_not_offer_as_choice model.
// Round 2 changes (Gemini Round 1 supplementary critique, Neon 4):
//   • P0 routing trap fixed: ModelEntry gains installed / downloadBanned /
//     requiresApiKey / status / selectable (mirroring models.json); route()
//     filters on installed && !downloadBanned for local models and on
//     hasApiKey for cloud models, excludes CLOUD_LIVE_VOICE unless live
//     voice is requested, and requires ModelCapability.CHAT for text chat.
//   • minContextTokens is fail-closed: unknown (null) context FAILS when
//     minContextTokens > 0 (null is no longer treated as infinite).
//   • Qwen3-4B is REJECTED for now (Gemini Q3: ~3.0–3.7 GB peak,
//     OOM/LMKD risk; thresholds Peak RSS < 3.5 GB, MemAvailable ≥ 1.5 GB
//     in models.json) — status DOWNLOADABLE, selectable=false.
//   • ModelCard name Text gains weight(1f) + maxLines=1 + Ellipsis;
//     the category line uses Arabic labels (ModelCategory.arabicLabel).
//   • offerableModels() / switchTo() never return a download-banned,
//     uninstalled-local, or PLACEHOLDER model as a normal choice.
// Source of truth for the data: council/round1/models.json (15 models,
// 7 ✅ verified, 8 ⚠️ unverified). The registry below takes its list as a
// constructor argument so models.json can be embedded as an asset and parsed
// in a later round; the in-code DEFAULT_MODELS list is the same 15 entries
// in condensed form (id/name/category/capabilities only) so the router is
// usable before the asset pipeline exists.
// Dependencies: NONE new — Compose BOM 2024.09.00 + material3 (already in
// app/build.gradle.kts) and the Android framework ConnectivityManager.
// Tests (unit, app/src/test): ModelRegistryTest — search finds by Arabic
// name after alef normalization; filter(offline=true) returns only local
// models; route() with no network returns a local model; route() for a
// vision request returns null with NoModelAvailable when no vision model
// is verified; route() never returns an unverified model unless
// allowUnverified=true.
// Security / performance note: the registry never contains API keys and
// never performs network calls itself — connection detection only reads
// the current NetworkCapabilities. Search/filter/route are O(n) over at
// most a few hundred entries (< 1 ms on device).
// Impact in numbers: one registry replaces per-screen model if/else
// chains; auto-route picks a usable model in < 1 ms instead of a failed
// cloud call (which costs a 30 s timeout + a retry).
// ─────────────────────────────────────────────────────────────────────────────

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One catalog entry — mirrors models.json. Nullable fields mean "unknown,
 * verify before use" (never an invented number). [verified] is false for
 * every entry whose model ID / price was not confirmed in this project.
 */
data class ModelEntry(
    val id: String,
    val name: String,
    val vendor: String,
    val category: ModelCategory,
    val parametersB: Double? = null,
    val contextTokens: Int? = null,
    val capabilities: Set<ModelCapability>,
    val arabicQuality: String? = null,
    val license: String? = null,
    val ramNote: String? = null,
    val speed: String? = null,
    val costPerMillionTokens: String? = null,
    val tools: Boolean? = null,
    val json: Boolean? = null,
    val vision: Boolean? = null,
    val streaming: Boolean? = null,
    val offline: Boolean,
    /** ≤ 120 chars: strongest capability + most important limitation. */
    val description: String,
    val verified: Boolean,
    /**
     * Round 2 — availability is the FIRST thing the card shows, before the
     * quality description. Values mirror models.json "availability".
     */
    val availability: ModelAvailability,
    /** Round 2 — which list section this model belongs to (models.json "list_section"). */
    val listSection: ModelListSection,
    /**
     * Round 2 — true means this entry must NEVER appear as a normal choice
     * (models.json "do_not_offer_as_choice"). Currently only Gemma 4 E2B:
     * download BANNED by owner rule, so it is catalog-only, never offered.
     */
    val doNotOfferAsChoice: Boolean = false,
    /**
     * Round 2 (Gemini supplementary critique, P0 routing trap) — explicit
     * booleans mirroring models.json. Routers must NEVER parse free text
     * for these decisions: gemma4-e2b is verified=true with 128000 context
     * but its file is NOT on the phone and its download is BANNED, so
     * installed=false + downloadBanned=true must exclude it from routing.
     * Defaults are fail-closed (not installed, not selectable) so any entry
     * constructed without these fields can never be routed or offered.
     */
    val installed: Boolean = false,
    val downloadBanned: Boolean = false,
    val requiresApiKey: Boolean = false,
    /** Round 2 (Gemini) — explicit status mirroring models.json "status". */
    val status: ModelStatus = ModelStatus.PLACEHOLDER,
    /** Round 2 (Gemini) — false means never offer as a normal choice. */
    val selectable: Boolean = false
)

/** Round 2 — availability status; shown FIRST on the card, before the description. */
enum class ModelAvailability(val label: String) {
    AVAILABLE_NOW("متاح الآن"),
    NEEDS_API_KEY("يحتاج مفتاح API"),
    NEEDS_SEPARATE_ACCOUNT_SETUP("يحتاج إعداد حساب منفصل"),
    UNTESTED("غير مختبر"),
    UNAVAILABLE_NOW("غير متاح حالياً")
}

/** Round 2 — list section by readiness (models.json "list_section"). */
enum class ModelListSection(val label: String) {
    AVAILABLE("متاح الآن"),
    DIFFERENT_USE("استخدام مختلف"),
    EXPERIMENTAL("تجريبي / غير جاهز")
}

enum class ModelCategory { LOCAL, CLOUD_FREE, CLOUD, CLOUD_LIVE_VOICE }

/** Round 2 (Gemini) — Arabic label for the category line (RTL: never show raw English enum names mixed with Arabic). */
val ModelCategory.arabicLabel: String
    get() = when (this) {
        ModelCategory.LOCAL -> "محلي"
        ModelCategory.CLOUD_FREE -> "سحابي مجاني"
        ModelCategory.CLOUD -> "سحابي"
        ModelCategory.CLOUD_LIVE_VOICE -> "صوت حي سحابي"
    }

/** Round 2 (Gemini) — explicit status mirroring models.json "status". */
enum class ModelStatus { INSTALLED, DOWNLOADABLE, BANNED, CLOUD_READY, PLACEHOLDER }

enum class ModelCapability {
    CHAT, THINKING, TOOLS, STREAMING, VISION, LIVE_VOICE, SUMMARIZATION, CODE, REASONING
}

/** What the caller needs — the router matches on these, not on names. */
data class RouteRequest(
    val needsVision: Boolean = false,
    val needsTools: Boolean = false,
    val needsThinking: Boolean = false,
    val needsLiveVoice: Boolean = false,
    val minContextTokens: Int = 0,
    val offlineOnly: Boolean = false,
    /** Unverified models are never returned unless the caller opts in. */
    val allowUnverified: Boolean = false
)

sealed interface RouteResult {
    data class Selected(val model: ModelEntry) : RouteResult
    data class NoModelAvailable(val reason: String) : RouteResult
}

/**
 * The model card. The two Text lines below are the mandatory layout from
 * the master plan (Axis 5) — name 15.sp SemiBold, description 11.sp with
 * 14.sp line height, max 2 lines, onSurfaceVariant, ellipsis. Do not
 * change their sizes: the small description is a deliberate density rule
 * for a 60+ model catalog.
 */
@Composable
fun ModelCard(
    model: ModelEntry,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(modifier = Modifier.fillMaxWidth()) {
                // Round 2 (Gemini) — name takes the available width and
                // ellipsizes instead of pushing the badge off-screen; the
                // old Spacer(weight 1f) is removed because the name itself
                // now carries weight(1f). Sizes unchanged (15.sp SemiBold).
                Text(
                    text = model.name,
                    modifier = Modifier.weight(1f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (model.verified) "✅" else "⚠️",
                    fontSize = 15.sp
                )
            }
            // Round 2 — availability status FIRST, before the quality
            // description (ChatGPT Round 1 critique §10). The two Text lines
            // below it are the mandatory layout (name 15.sp SemiBold,
            // description 11.sp / 14.sp / maxLines 2 / onSurfaceVariant /
            // Ellipsis) — their sizes are unchanged.
            Text(
                text = model.availability.label,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                color = MaterialTheme.colorScheme.primary,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = model.description,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 2,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                // Round 2 (Gemini) — Arabic category label (RTL); never mix
                // raw English enum names with Arabic on this line.
                text = model.vendor + " · " + model.category.arabicLabel + if (model.offline) " · يعمل دون إنترنت" else " · يحتاج إنترنت",
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Round 2 — the same 15 entries as models.json, condensed (nullable detail
 * fields default to null = "unknown, verify before use"), in the new
 * READINESS order: available now → different use → experimental.
 * The card shows availability first; Gemma 4 E2B carries
 * doNotOfferAsChoice = true and must never be offered as a normal choice.
 * Round 2 (Gemini) — every entry also carries installed / downloadBanned /
 * requiresApiKey / status / selectable, byte-identical descriptions to
 * models.json; Qwen3-4B is rejected for now (selectable=false,
 * doNotOfferAsChoice=true) and the 7 PLACEHOLDER entries are never offered.
 */
val DEFAULT_MODELS: List<ModelEntry> = listOf(
    // ── Available now ──
    ModelEntry(
        id = "qwen3-1.7b", name = "Qwen3 1.7B — متوازن",
        vendor = "Qwen (Alibaba) via litert-community",
        category = ModelCategory.LOCAL, parametersB = 1.7, contextTokens = 4096,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.THINKING, ModelCapability.TOOLS, ModelCapability.STREAMING),
        offline = true,
        description = "توازن السرعة والجودة مع تفكير اختياري، لكن مساحته المشتركة للمحادثة والرد محدودة (4096 رمزاً) فتُقطع المحادثات الطويلة.",
        verified = true, availability = ModelAvailability.AVAILABLE_NOW,
        listSection = ModelListSection.AVAILABLE,
        installed = true, downloadBanned = false, requiresApiKey = false, status = ModelStatus.INSTALLED, selectable = true
    ),
    ModelEntry(
        id = "qwen3-0.6b-nothink", name = "Qwen3 0.6B — سريع",
        vendor = "Qwen (Alibaba) via litert-community",
        category = ModelCategory.LOCAL, parametersB = 0.6, contextTokens = null,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.SUMMARIZATION, ModelCapability.STREAMING),
        offline = true,
        description = "الأسرع على الجهاز — 80 رمز/ثانية في قياس معلن والسرعة الفعلية تختلف — ويعمل دون إنترنت، لكن إجاباته قصيرة وبدون تفكير.",
        verified = true, availability = ModelAvailability.AVAILABLE_NOW,
        listSection = ModelListSection.AVAILABLE,
        installed = true, downloadBanned = false, requiresApiKey = false, status = ModelStatus.INSTALLED, selectable = true
    ),
    ModelEntry(
        id = "gemini-3.5-flash-lite", name = "Gemini 3.5 Flash-Lite",
        vendor = "Google",
        category = ModelCategory.CLOUD_FREE,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.TOOLS, ModelCapability.STREAMING),
        offline = false,
        description = "في حزمة Gemini المجانية — الحصة الحالية 500 طلب/يوم من المزود وقد تتغير — وهو الأضعف في المهام المعقدة.",
        verified = true, availability = ModelAvailability.AVAILABLE_NOW,
        listSection = ModelListSection.AVAILABLE,
        installed = true, downloadBanned = false, requiresApiKey = true, status = ModelStatus.CLOUD_READY, selectable = true
    ),
    ModelEntry(
        id = "gemini-2.5-flash", name = "Gemini 2.5 Flash",
        vendor = "Google",
        category = ModelCategory.CLOUD_FREE,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.TOOLS, ModelCapability.STREAMING),
        offline = false,
        description = "سريع ومتوازن في حزمة Gemini، لكن أسعاره الحالية غير مؤكدة وتحتاج مراجعة.",
        verified = true, availability = ModelAvailability.AVAILABLE_NOW,
        listSection = ModelListSection.AVAILABLE,
        installed = true, downloadBanned = false, requiresApiKey = true, status = ModelStatus.CLOUD_READY, selectable = true
    ),
    ModelEntry(
        id = "gemini-3.8-flash", name = "Gemini 3.8 Flash",
        vendor = "Google",
        category = ModelCategory.CLOUD_FREE,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.TOOLS, ModelCapability.STREAMING),
        offline = false,
        description = "الأقوى في حزمة Gemini الحالية، لكنه احتياطي أخير بعد مهلة سابقة ويحتاج إنترنت.",
        verified = true, availability = ModelAvailability.AVAILABLE_NOW,
        listSection = ModelListSection.AVAILABLE,
        installed = true, downloadBanned = false, requiresApiKey = true, status = ModelStatus.CLOUD_READY, selectable = true
    ),
    // ── Different use ──
    ModelEntry(
        id = "gemini-3.8-live", name = "Gemini 3.8 Live — صوت حي",
        vendor = "Google",
        category = ModelCategory.CLOUD_LIVE_VOICE,
        capabilities = setOf(ModelCapability.LIVE_VOICE, ModelCapability.STREAMING),
        offline = false,
        description = "صوت حي ثنائي الاتجاه بالعربية، لكنه يحتاج مفتاح Gemini في التطبيق ويعمل في المقدمة فقط.",
        verified = true, availability = ModelAvailability.NEEDS_API_KEY,
        listSection = ModelListSection.DIFFERENT_USE,
        installed = true, downloadBanned = false, requiresApiKey = true, status = ModelStatus.CLOUD_READY, selectable = true
    ),
    // ── Experimental / not ready ──
    ModelEntry(
        id = "qwen3-4b-mixed-int4", name = "Qwen3 4B — محلي محتمل",
        vendor = "Qwen (Alibaba) via litert-community",
        category = ModelCategory.LOCAL, parametersB = 4.0, contextTokens = 4096,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.THINKING, ModelCapability.STREAMING),
        offline = true,
        description = "مرفوض حالياً — خطر نفاد الذاكرة؛ يبقى 1.7B المحلي حتى يثبت قياس الذاكرة بقاء 1.5 جيجا متاحة.",
        verified = false, availability = ModelAvailability.UNTESTED,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = false, status = ModelStatus.DOWNLOADABLE, selectable = false, doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "gemma4-e2b", name = "Gemma 4 E2B — الأقوى",
        vendor = "Google via litert-community",
        category = ModelCategory.LOCAL, parametersB = 2.0, contextTokens = 128000,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.STREAMING),
        offline = true,
        description = "غير متاح حالياً — تنزيله محظور بأمر المالك حتى اكتمال المراحل؛ لا يظهر كخيار عادي.",
        verified = true, availability = ModelAvailability.UNAVAILABLE_NOW,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = true, requiresApiKey = false, status = ModelStatus.BANNED, selectable = false,
        doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "chatgpt-openai", name = "ChatGPT (OpenAI)",
        vendor = "OpenAI",
        category = ModelCategory.CLOUD,
        capabilities = setOf(ModelCapability.CHAT),
        offline = false,
        description = "مساعد عام قوي للكورسات، لكن ربطه في التطبيق إعداد API منفصل قد تكون له تكلفة مستقلة؛ الحساب وحده لا يكفي.",
        verified = false, availability = ModelAvailability.NEEDS_SEPARATE_ACCOUNT_SETUP,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = true, status = ModelStatus.PLACEHOLDER, selectable = false, doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "qwen-api-alibaba", name = "Qwen API (Alibaba Cloud)",
        vendor = "Alibaba Cloud",
        category = ModelCategory.CLOUD,
        capabilities = setOf(ModelCapability.CHAT),
        offline = false,
        description = "نماذج Qwen السحابية من علي بابا، لكن المعرّف والسعر غير مؤكدين ولم يُسجَّل بعد.",
        verified = false, availability = ModelAvailability.NEEDS_SEPARATE_ACCOUNT_SETUP,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = true, status = ModelStatus.PLACEHOLDER, selectable = false, doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "kimi-moonshot", name = "Kimi (Moonshot AI)",
        vendor = "Moonshot AI",
        category = ModelCategory.CLOUD,
        capabilities = setOf(ModelCapability.CHAT),
        offline = false,
        description = "نموذج Moonshot بسياق طويل، لكن لا توجد طبقة API مجانية والسعر والمعرّف غير مؤكدين.",
        verified = false, availability = ModelAvailability.NEEDS_SEPARATE_ACCOUNT_SETUP,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = true, status = ModelStatus.PLACEHOLDER, selectable = false, doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "claude-anthropic", name = "Claude (Anthropic)",
        vendor = "Anthropic",
        category = ModelCategory.CLOUD,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.CODE),
        offline = false,
        description = "ممتاز في الكود والتحليل، لكنه غير مسجل بعد والمعرّف والسعر غير مؤكدين.",
        verified = false, availability = ModelAvailability.NEEDS_SEPARATE_ACCOUNT_SETUP,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = true, status = ModelStatus.PLACEHOLDER, selectable = false, doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "glm-zhipu", name = "GLM (Zhipu AI)",
        vendor = "Zhipu AI",
        category = ModelCategory.CLOUD,
        capabilities = setOf(ModelCapability.CHAT),
        offline = false,
        description = "نماذج Zhipu السحابية، لكن المعرّف والسعر غير مؤكدين ولم يُسجَّل بعد.",
        verified = false, availability = ModelAvailability.NEEDS_SEPARATE_ACCOUNT_SETUP,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = true, status = ModelStatus.PLACEHOLDER, selectable = false, doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "copilot-microsoft", name = "Microsoft Copilot",
        vendor = "Microsoft",
        category = ModelCategory.CLOUD,
        capabilities = setOf(ModelCapability.CHAT),
        offline = false,
        description = "مساعد مايكروسوفت المدمج، لكن إتاحة API داخل التطبيق غير مؤكدة.",
        verified = false, availability = ModelAvailability.NEEDS_SEPARATE_ACCOUNT_SETUP,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = true, status = ModelStatus.PLACEHOLDER, selectable = false, doNotOfferAsChoice = true
    ),
    ModelEntry(
        id = "deepseek", name = "DeepSeek",
        vendor = "DeepSeek",
        category = ModelCategory.CLOUD,
        capabilities = setOf(ModelCapability.CHAT, ModelCapability.REASONING),
        offline = false,
        description = "استدلال قوي استخدمه المالك في محادثات سابقة، لكن المعرّف والسعر الحاليين غير مؤكدين.",
        verified = false, availability = ModelAvailability.NEEDS_SEPARATE_ACCOUNT_SETUP,
        listSection = ModelListSection.EXPERIMENTAL,
        installed = false, downloadBanned = false, requiresApiKey = true, status = ModelStatus.PLACEHOLDER, selectable = false, doNotOfferAsChoice = true
    )
)

/**
 * Search / filter / auto-route / connection-detect / switch.
 * Pure logic except [isOnline], which reads the framework
 * ConnectivityManager (no new permission: ACCESS_NETWORK_STATE is already
 * declared in the manifest).
 *
 * Round 2 (Gemini supplementary critique) — [hasApiKey] is true only when
 * a Gemini API key is actually present in the app's prefs (geminiKey).
 * It defaults to false (fail-closed): route() never auto-picks a cloud
 * model whose requiresApiKey is true unless the key is present, and
 * route(needsLiveVoice=true) never picks gemini-3.8-live without a key.
 * Callers that know the key is stored must construct the registry with
 * hasApiKey=true; offerableModels() still LISTS needs-key models (labelled
 * with their availability) so the user can add the key — listing is not
 * auto-selecting.
 */
class ModelRegistry(
    private val models: List<ModelEntry>,
    private val context: Context,
    private val hasApiKey: Boolean = false
) {

    /** Arabic-aware normalizer (same rule as the memory keyword matcher): */
    private fun normalize(text: String): String = text
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ة', 'ه').replace('ى', 'ي')
        .lowercase()

    /** Search by name, vendor, or capability — Arabic-aware, case-insensitive. */
    fun search(query: String): List<ModelEntry> {
        val q = normalize(query.trim())
        if (q.isEmpty()) return models
        return models.filter { model ->
            normalize(model.name).contains(q) ||
                normalize(model.vendor).contains(q) ||
                model.capabilities.any { normalize(it.name).contains(q) } ||
                normalize(model.description).contains(q)
        }
    }

    /** Filter by any combination of facets; null facet = no constraint. */
    fun filter(
        category: ModelCategory? = null,
        offlineOnly: Boolean? = null,
        verifiedOnly: Boolean? = null,
        capability: ModelCapability? = null,
        /** Round 2 — experimental filter: false hides the experimental section. */
        includeExperimental: Boolean = true,
        /** Round 2 — false hides one list section entirely. */
        listSection: ModelListSection? = null
    ): List<ModelEntry> = models.filter { model ->
        (category == null || model.category == category) &&
            (offlineOnly == null || model.offline == offlineOnly) &&
            (verifiedOnly == null || model.verified == verifiedOnly) &&
            (capability == null || capability in model.capabilities) &&
            (includeExperimental || model.listSection != ModelListSection.EXPERIMENTAL) &&
            (listSection == null || model.listSection == listSection)
    }

    /**
     * Round 2 — section grouping helper: models grouped by readiness
     * (available / different use / experimental), in that display order.
     */
    fun groupBySection(): Map<ModelListSection, List<ModelEntry>> {
        val order = listOf(
            ModelListSection.AVAILABLE,
            ModelListSection.DIFFERENT_USE,
            ModelListSection.EXPERIMENTAL
        )
        return order.associateWith { section ->
            models.filter { it.listSection == section }
        }.filterValues { it.isNotEmpty() }
    }

    /**
     * Round 2 — the ONLY list the picker may offer as normal choices.
     * Never returns a do_not_offer_as_choice model (e.g. Gemma 4 E2B:
     * download banned by owner rule), a download-banned model, a
     * PLACEHOLDER entry (product family with no model ID), a
     * non-selectable entry (rejected Qwen3-4B included), an unavailable
     * model, or a LOCAL model whose file is not installed on the phone.
     * Cloud models are offered when their integration works (installed);
     * a missing API key does NOT hide them from the list — the card shows
     * "needs API key" so the user can add it — but route() never
     * auto-selects them without the key. Use this for every user-facing
     * model list; the raw [models] list is catalog data only.
     */
    fun offerableModels(): List<ModelEntry> = models.filter { model ->
        !model.doNotOfferAsChoice &&
            !model.downloadBanned &&
            model.selectable &&
            model.status != ModelStatus.PLACEHOLDER &&
            model.availability != ModelAvailability.UNAVAILABLE_NOW &&
            (!model.offline || model.installed)
    }

    /** True when the device currently has a validated internet path. */
    fun isOnline(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /**
     * Auto-route: returns the best usable model for [request], or
     * NoModelAvailable with the exact reason. Order of elimination
     * (Round 2 Gemini supplementary critique — the old sort by verified
     * then contextTokens routed to banned gemma4-e2b, 128000 context,
     * over every real model, and sent plain text chat to audio-only
     * gemini-3.8-live):
     * do_not_offer_as_choice / download-banned / PLACEHOLDER /
     * non-selectable (never, even with allowUnverified=true) → unverified
     * (unless allowed) → local model not installed → cloud model whose
     * API key is missing (requiresApiKey && !hasApiKey) → offline-only
     * mismatch → live-voice model when live voice was NOT requested, and
     * text chat without ModelCapability.CHAT → missing capability →
     * context: unknown context FAILS when minContextTokens > 0
     * (fail-closed; null is no longer treated as infinite) → no network
     * for cloud models.
     * Among survivors: prefer verified, then local when offline-only,
     * then the largest context, then the smallest parameter count
     * (fastest on device) for local models.
     */
    fun route(request: RouteRequest): RouteResult {
        val online = isOnline()
        val candidates = models.filter { model ->
            // Round 2 (Gemini) — banned / placeholder / non-selectable
            // models are never candidates, even with allowUnverified=true.
            !model.doNotOfferAsChoice &&
                !model.downloadBanned &&
                model.selectable &&
                model.status != ModelStatus.PLACEHOLDER &&
                (request.allowUnverified || model.verified) &&
                // Local models: the file must actually be on the phone.
                // Cloud models: a required API key must actually be present.
                (!model.offline || model.installed) &&
                (!model.requiresApiKey || hasApiKey) &&
                (!request.offlineOnly || model.offline) &&
                (!request.needsVision || model.vision == true) &&
                (!request.needsTools || model.tools == true) &&
                (!request.needsThinking ||
                    ModelCapability.THINKING in model.capabilities) &&
                // Live-voice models only when live voice is requested;
                // plain text chat requires CHAT (live-only gemini-3.8-live
                // has no CHAT capability, so it can never win a text route).
                (request.needsLiveVoice || model.category != ModelCategory.CLOUD_LIVE_VOICE) &&
                (!request.needsLiveVoice || ModelCapability.LIVE_VOICE in model.capabilities) &&
                (request.needsLiveVoice || ModelCapability.CHAT in model.capabilities) &&
                // Fail-closed context: unknown (null) context FAILS when a
                // minimum is required — it is not infinite context.
                (request.minContextTokens <= 0 ||
                    (model.contextTokens != null &&
                        model.contextTokens >= request.minContextTokens)) &&
                (model.offline || online)
        }
        if (candidates.isEmpty()) {
            val reason = when {
                !online && !request.offlineOnly ->
                    "لا يوجد اتصال بالإنترنت ولا نموذج محلي يطابق الطلب"
                request.needsLiveVoice && !hasApiKey ->
                    "الصوت الحي يحتاج مفتاح Gemini في الإعدادات"
                request.needsVision -> "لا يوجد نموذج رؤية مؤكد في الكتالوج"
                request.needsLiveVoice -> "لا يوجد نموذج صوت حي مؤكد في الكتالوج"
                !request.allowUnverified ->
                    "لا يوجد نموذج مؤكد يطابق الطلب (النماذج غير المؤكدة مستبعدة)"
                else -> "لا يوجد نموذج يطابق الطلب"
            }
            return RouteResult.NoModelAvailable(reason)
        }
        val best = candidates.sortedWith(
            compareByDescending<ModelEntry> { it.verified }
                .thenByDescending { it.offline && request.offlineOnly }
                .thenByDescending { it.contextTokens ?: 0 }
                .thenBy { it.parametersB ?: Double.MAX_VALUE }
        ).first()
        return RouteResult.Selected(best)
    }

    /**
     * Switch to [modelId]: fails fast with the exact reason when the model
     * is unknown, unverified (unless allowed), download-banned, a
     * PLACEHOLDER, non-selectable, a local model whose file is not
     * installed, or a cloud model whose API key is missing — or needs
     * internet while offline. Returns the entry on success.
     */
    fun switchTo(modelId: String, allowUnverified: Boolean = false): RouteResult {
        val model = models.firstOrNull { it.id == modelId }
            ?: return RouteResult.NoModelAvailable("النموذج غير موجود في الكتالوج: $modelId")
        if (model.doNotOfferAsChoice) {
            return RouteResult.NoModelAvailable(
                "النموذج غير متاح كخيار عادي (محظور/غير متاح حالياً): $modelId"
            )
        }
        if (model.downloadBanned) {
            return RouteResult.NoModelAvailable(
                "تنزيل النموذج محظور بأمر المالك: $modelId"
            )
        }
        if (model.status == ModelStatus.PLACEHOLDER || !model.selectable) {
            return RouteResult.NoModelAvailable(
                "النموذج غير جاهز كخيار عادي (عائلة منتجات بلا معرّف مؤكد، أو مرفوض حالياً): $modelId"
            )
        }
        if (model.offline && !model.installed) {
            return RouteResult.NoModelAvailable(
                "النموذج المحلي غير مثبّت على الهاتف: $modelId"
            )
        }
        if (model.requiresApiKey && !hasApiKey) {
            return RouteResult.NoModelAvailable(
                "النموذج يحتاج مفتاح API غير مدخل في الإعدادات: $modelId"
            )
        }
        if (!model.verified && !allowUnverified) {
            return RouteResult.NoModelAvailable(
                "النموذج غير مؤكد (المعرّف/السعر يحتاجان تحققاً): $modelId"
            )
        }
        if (!model.offline && !isOnline()) {
            return RouteResult.NoModelAvailable(
                "النموذج سحابي ولا يوجد اتصال بالإنترنت: $modelId"
            )
        }
        return RouteResult.Selected(model)
    }
}

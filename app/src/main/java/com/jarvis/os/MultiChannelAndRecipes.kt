package com.jarvis.os

import java.util.Locale

/**
 * Pure-JVM multi-channel adapter configuration for WhatsApp, Instagram, and Telegram.
 * Uses string action constants so unit tests run cleanly on JVM without Android stubs.
 */
object ChannelAdapters {

    const val ACTION_SEND = "android.intent.action.SEND"
    const val ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"

    const val PKG_INSTAGRAM = "com.instagram.android"
    const val PKG_TELEGRAM = "org.telegram.messenger"

    enum class Channel { WHATSAPP, INSTAGRAM, TELEGRAM }

    data class LaunchProfileConfig(
        val channel: Channel,
        val profile: String,
        val packageName: String,
        val userHandleLabel: String,
        val intentAction: String,
        val mimeType: String?,
        val selectorPriority: List<String>
    )

    private val concreteMimeRegex = Regex("^[a-z0-9.+\\-]+/[a-z0-9.+\\-]+$", RegexOption.IGNORE_CASE)

    fun isAllowedInstagramMime(mimeType: String): Boolean {
        val m = mimeType.trim().lowercase(Locale.ROOT)
        if (m.isEmpty() || m.contains("*")) return false
        return concreteMimeRegex.matches(m)
    }

    fun buildLaunchConfig(
        channel: Channel,
        profile: String,
        mimeType: String? = null,
        multipleAttachments: Boolean = false
    ): LaunchProfileConfig {
        val normalizedProfile = if (profile.trim().equals("TWIN", ignoreCase = true)) "TWIN" else "PRIMARY"
        val userHandle = if (normalizedProfile == "TWIN") "UserHandle{999}" else "UserHandle{0}"
        val intentAction = if (multipleAttachments) ACTION_SEND_MULTIPLE else ACTION_SEND

        return when (channel) {
            Channel.WHATSAPP -> {
                val resolved = WhatsAppProfileResolver.resolve(normalizedProfile)
                LaunchProfileConfig(
                    channel = Channel.WHATSAPP,
                    profile = resolved.profile.name,
                    packageName = resolved.packageName,
                    userHandleLabel = resolved.userHandleLabel,
                    intentAction = intentAction,
                    mimeType = mimeType?.trim()?.takeIf { it.isNotEmpty() },
                    selectorPriority = listOf("viewId", "contentDesc", "boundsPct")
                )
            }
            Channel.INSTAGRAM -> {
                val cleanMime = mimeType?.trim()?.takeIf { it.isNotEmpty() }
                if (cleanMime != null && !isAllowedInstagramMime(cleanMime)) {
                    throw IllegalArgumentException("Instagram requires a concrete MIME type without wildcards, got: $cleanMime")
                }
                LaunchProfileConfig(
                    channel = Channel.INSTAGRAM,
                    profile = normalizedProfile,
                    packageName = PKG_INSTAGRAM,
                    userHandleLabel = userHandle,
                    intentAction = intentAction,
                    mimeType = cleanMime,
                    selectorPriority = listOf("contentDesc", "viewId", "boundsPct")
                )
            }
            Channel.TELEGRAM -> {
                LaunchProfileConfig(
                    channel = Channel.TELEGRAM,
                    profile = normalizedProfile,
                    packageName = PKG_TELEGRAM,
                    userHandleLabel = userHandle,
                    intentAction = intentAction,
                    mimeType = mimeType?.trim()?.takeIf { it.isNotEmpty() },
                    selectorPriority = listOf("contentDesc", "boundsPct", "viewId")
                )
            }
        }
    }
}

/**
 * Pure-JVM safety guard preventing cross-brand/cross-account posting mistakes.
 */
object BrandAccountGuard {

    data class GuardResult(
        val allowed: Boolean,
        val reasonAr: String = ""
    )

    private fun norm(s: String): String {
        return s.trim()
            .replace("\u0640", "")
            .replace(Regex("[\u064B-\u065F\u0670]"), "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)
    }

    fun verifyTarget(
        expectedPackage: String,
        actualPackage: String,
        expectedAccountLabel: String,
        actualAccountLabel: String
    ): GuardResult {
        val expPkg = expectedPackage.trim().lowercase(Locale.ROOT)
        val actPkg = actualPackage.trim().lowercase(Locale.ROOT)
        if (expPkg.isNotEmpty() && expPkg != actPkg) {
            return GuardResult(
                allowed = false,
                reasonAr = "تعارض في الحزمة: المتوقع ($expectedPackage) لكن الفعلي ($actualPackage)"
            )
        }
        val expAcc = norm(expectedAccountLabel)
        val actAcc = norm(actualAccountLabel)
        if (expAcc.isNotEmpty() && expAcc != actAcc) {
            return GuardResult(
                allowed = false,
                reasonAr = "تعارض في الحساب/العلامة التجارية: المتوقع «$expectedAccountLabel» لكن الفعلي «$actualAccountLabel»"
            )
        }
        return GuardResult(allowed = true, reasonAr = "")
    }
}

/**
 * Pure-JVM abstract multi-target recipe engine with dry-run promotion gate,
 * checkpoint resumption, archived/excluded filtering, and draft ownership arbitration.
 */
object AbstractRecipeEngine {

    enum class RecipeState { DRAFT, DRY_RUN, VERIFIED }

    data class RecipeCheckpoint(
        val recipeId: String,
        val lastCompletedIndex: Int,
        val totalTargets: Int
    ) {
        fun nextIndex(): Int = (lastCompletedIndex + 1).coerceAtLeast(0)
        fun isComplete(): Boolean = totalTargets <= 0 || lastCompletedIndex >= totalTargets - 1
    }

    data class ExpandedStep(
        val targetIndex: Int,
        val target: String,
        val renderedCommand: String
    )

    enum class DraftOwner { NONE, SKILL, RECIPE }

    @Volatile
    var activeDraftOwner: String? = null

    private fun norm(s: String): String {
        return s.trim()
            .replace("\u0640", "")
            .replace(Regex("[\u064B-\u065F\u0670]"), "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)
    }

    fun canPromoteToVerified(current: RecipeState): Boolean {
        return current == RecipeState.DRY_RUN || current == RecipeState.VERIFIED
    }

    fun isTargetEligible(
        target: String,
        excludedTargets: Set<String>,
        archivedRowTargets: Set<String> = emptySet()
    ): Boolean {
        val n = norm(target)
        if (n.isEmpty()) return false
        val excludedNorm = excludedTargets.map { norm(it) }.toSet()
        if (n in excludedNorm) return false
        val archivedNorm = archivedRowTargets.map { norm(it) }.toSet()
        if (n in archivedNorm) return false
        return true
    }

    fun expandForEachTarget(
        template: String,
        targets: List<String>,
        params: Map<String, String>,
        excludedTargets: Set<String> = emptySet(),
        archivedRowTargets: Set<String> = emptySet()
    ): List<ExpandedStep> {
        val eligible = targets.filter { isTargetEligible(it, excludedTargets, archivedRowTargets) }
        return eligible.mapIndexed { idx, target ->
            var rendered = template.replace("{target}", target).replace("{{target}}", target)
            for ((k, v) in params) {
                rendered = rendered.replace("{$k}", v).replace("{{$k}}", v)
            }
            ExpandedStep(targetIndex = idx, target = target, renderedCommand = rendered)
        }
    }

    fun remainingSteps(
        allSteps: List<ExpandedStep>,
        checkpoint: RecipeCheckpoint
    ): List<ExpandedStep> {
        if (checkpoint.isComplete()) return emptyList()
        val start = checkpoint.nextIndex()
        return allSteps.filter { it.targetIndex >= start }
    }

    fun resolveDraftCommandOwner(
        activeDraftOwner: String?,
        rawCommand: String
    ): DraftOwner {
        val n = norm(rawCommand)
        if (n.contains("وصفه") || n.contains("recipe")) return DraftOwner.RECIPE
        if (n.contains("مهاره") || n.contains("skill")) return DraftOwner.SKILL
        return when (activeDraftOwner?.trim()?.uppercase(Locale.ROOT)) {
            "RECIPE" -> DraftOwner.RECIPE
            "SKILL" -> DraftOwner.SKILL
            else -> DraftOwner.NONE
        }
    }
}

/**
 * Pure-JVM deterministic routing precedence classifier for CommandGrammar.
 * Guarantees Emergency Stop always beats every other layer.
 */
object CommandGrammarPrecedence {

    enum class RouteLayer(val rank: Int) {
        EMERGENCY_STOP(0),
        P7_RECIPES(1),
        SKILL_RECORDER(2),
        P3_STAGE_1(3),
        P6_SCHEDULER(4),
        P4_GROUP_CATEGORIES(5),
        P1_WORK_VAULT(6),
        EXISTING_COMMANDS(7)
    }

    private fun norm(s: String): String {
        return s.trim()
            .replace("\u0640", "")
            .replace(Regex("[\u064B-\u065F\u0670]"), "")
            .replace(Regex("[أإآٱ]"), "ا")
            .replace('ى', 'ي')
            .replace('ة', 'ه')
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)
    }

    fun classifyRoute(rawInput: String): RouteLayer {
        val n = norm(rawInput)
        if (n.isEmpty()) return RouteLayer.EXISTING_COMMANDS

        // Rank 0: Emergency Stop
        if (n == "طارئ" || n == "ايقاف طارئ" || n == "emergency" || n == "emergency stop" || n.startsWith("ايقاف طارئ ")) {
            return RouteLayer.EMERGENCY_STOP
        }

        // Rank 1: P7 Recipes
        if (n.contains("علم وصفه") || n.contains("جرب وصفه") || n.contains("اعتمد وصفه") ||
            n.contains("شغل وصفه") || n.contains("قائمه الوصفات") || n.contains("run recipe")
        ) {
            return RouteLayer.P7_RECIPES
        }

        // Rank 2: Skill Recorder
        if (n.contains("علم جارفيس") || n.contains("مهارات التطبيقات") || n.contains("احفظ المهاره") ||
            n.contains("جرب ملف مهاره") || n.contains("save skill")
        ) {
            return RouteLayer.SKILL_RECORDER
        }

        // Rank 3: P3 Stage-1 (self-learning / business asset / routing)
        if (n.contains("ذاكره الاعمال") || n.contains("ملخص الجلسه") || n.contains("قالب متعلم") ||
            n.contains("احصائيات التوجيه")
        ) {
            return RouteLayer.P3_STAGE_1
        }

        // Rank 4: P6 Scheduler
        if (n.contains("جدول حمله") || n.contains("جدوله حمله") || n.contains("الحملات المجدوله") ||
            n.contains("الغي الجدوله") || n.contains("schedule campaign")
        ) {
            return RouteLayer.P6_SCHEDULER
        }

        // Rank 5: P4 Group Categories
        if (n.contains("تصنيف القروب") || n.contains("تصنيفات القروبات") || n.contains("صنف القروب") ||
            n.contains("فئه القروب") || n.contains("فئات القروبات") || n.contains("group category")
        ) {
            return RouteLayer.P4_GROUP_CATEGORIES
        }

        // Rank 6: P1 WorkVault & AI Consent Gate
        if (n.contains("اغلق اذن الذكاء") || n.contains("الغ اذن الذكاء") || n.contains("افتح اذن الذكاء") ||
            n.contains("فعل اذن الذكاء") || n.contains("خزنه العمل") || n.contains("خزنتي") ||
            n.contains("ملفات العمل") || n.contains("حزمه عمل") || n.contains("revoke ai consent")
        ) {
            return RouteLayer.P1_WORK_VAULT
        }

        return RouteLayer.EXISTING_COMMANDS
    }
}

/**
 * Pure-JVM JarvisDb v7 schema DDL (strictly zero FTS5 virtual tables for budget Android SQLite compatibility).
 */
object JarvisDbV7Schema {

    const val TARGET_DB_VERSION = 7

    fun getMigrationV7Statements(): List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS vault_entities (
            id TEXT PRIMARY KEY,
            zone TEXT NOT NULL,
            entity_type TEXT NOT NULL,
            name TEXT NOT NULL,
            name_norm TEXT NOT NULL,
            notes TEXT DEFAULT '',
            updated_at_ms INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS vault_items (
            id TEXT PRIMARY KEY,
            entity_id TEXT NOT NULL,
            zone TEXT NOT NULL,
            entity_type TEXT NOT NULL,
            title TEXT NOT NULL,
            content TEXT NOT NULL,
            content_norm TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'CURATED',
            media_uri TEXT DEFAULT '',
            mime_type TEXT DEFAULT '',
            sha256 TEXT DEFAULT '',
            size_bytes INTEGER NOT NULL DEFAULT 0,
            tags_json TEXT DEFAULT '[]',
            created_at_ms INTEGER NOT NULL DEFAULT 0,
            updated_at_ms INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS vault_bundles (
            id TEXT PRIMARY KEY,
            entity_id TEXT NOT NULL,
            name TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS vault_bundle_items (
            bundle_id TEXT NOT NULL,
            item_id TEXT NOT NULL,
            PRIMARY KEY (bundle_id, item_id)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS vault_entity_rules (
            id TEXT PRIMARY KEY,
            entity_id TEXT NOT NULL,
            rule_key TEXT NOT NULL,
            rule_value TEXT NOT NULL,
            updated_at_ms INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS ai_consent_audit (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            ts_ms INTEGER NOT NULL,
            mode TEXT NOT NULL,
            zone TEXT NOT NULL,
            item_count INTEGER NOT NULL,
            decision TEXT NOT NULL,
            detail TEXT DEFAULT ''
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS learned_templates (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            template_key TEXT NOT NULL UNIQUE,
            pattern_norm TEXT NOT NULL,
            response_template TEXT NOT NULL,
            hit_count INTEGER NOT NULL DEFAULT 0,
            last_used_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS business_asset_cache (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            asset_key TEXT NOT NULL UNIQUE,
            entity_id TEXT,
            asset_type TEXT NOT NULL,
            payload_json TEXT NOT NULL,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS routing_stats (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            route_layer TEXT NOT NULL,
            success_count INTEGER NOT NULL DEFAULT 0,
            fallback_count INTEGER NOT NULL DEFAULT 0,
            last_hit_ms INTEGER NOT NULL,
            UNIQUE(route_layer)
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS scheduled_media_campaigns (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            title TEXT NOT NULL,
            channel TEXT NOT NULL DEFAULT 'WHATSAPP',
            account_profile TEXT NOT NULL DEFAULT 'PRIMARY',
            category_filter TEXT NOT NULL DEFAULT 'عام',
            media_uris_json TEXT NOT NULL DEFAULT '[]',
            caption TEXT NOT NULL DEFAULT '',
            sequential_mode INTEGER NOT NULL DEFAULT 1,
            delay_min_sec INTEGER NOT NULL DEFAULT 15,
            delay_max_sec INTEGER NOT NULL DEFAULT 25,
            trigger_at_ms INTEGER NOT NULL,
            status TEXT NOT NULL DEFAULT 'PENDING',
            created_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS recipe_definitions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            recipe_id TEXT NOT NULL UNIQUE,
            display_name_ar TEXT NOT NULL,
            template_command TEXT NOT NULL,
            state TEXT NOT NULL DEFAULT 'DRAFT',
            channel TEXT NOT NULL DEFAULT 'WHATSAPP',
            params_json TEXT NOT NULL DEFAULT '{}',
            created_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS recipe_runs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            recipe_id TEXT NOT NULL,
            last_completed_index INTEGER NOT NULL DEFAULT -1,
            total_targets INTEGER NOT NULL DEFAULT 0,
            status TEXT NOT NULL DEFAULT 'RUNNING',
            started_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_vault_items_entity ON vault_items(entity_id, status)",
        "CREATE INDEX IF NOT EXISTS idx_vault_items_content_norm ON vault_items(content_norm)",
        "CREATE INDEX IF NOT EXISTS idx_vault_items_sha256 ON vault_items(sha256)",
        "CREATE INDEX IF NOT EXISTS idx_vault_bundle_items_bundle ON vault_bundle_items(bundle_id)",
        "CREATE INDEX IF NOT EXISTS idx_ai_consent_audit_ts ON ai_consent_audit(ts_ms DESC)",
        "CREATE INDEX IF NOT EXISTS idx_sched_media_status_trigger ON scheduled_media_campaigns(status, trigger_at_ms)",
        "CREATE INDEX IF NOT EXISTS idx_recipe_runs_recipe ON recipe_runs(recipe_id, status)"
    )

    fun containsForbiddenFts(statements: List<String>): Boolean {
        val ftsRegex = Regex("""\b(fts5|fts4|fts3|using\s+fts)\b""", RegexOption.IGNORE_CASE)
        return statements.any { ftsRegex.containsMatchIn(it) }
    }
}

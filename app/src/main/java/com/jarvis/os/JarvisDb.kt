package com.jarvis.os

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import jarvis.core.Contact
import jarvis.core.TextNorm
import java.io.File
import java.security.MessageDigest

data class InboxMessage(
    val id: Long,
    val userHandle: String,
    val packageName: String,
    val senderRaw: String,
    val text: String,
    val timestampMs: Long,
    val isHandled: Boolean
)

data class MediaCacheRow(
    val uriStr: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val sha256: String,
    val dhash: Long,
    val blurVar: Double,
    val isScreenshot: Boolean
)

data class WaGroupItem(
    val id: Long,
    val accountProfile: String,
    val groupName: String,
    val enabled: Boolean,
    val lastMentionedMs: Long
)

data class StatusCampaign(
    val id: Long,
    val accountProfile: String,
    val mediaUri: String,
    val mediaMime: String,
    val caption: String,
    val chunkSize: Int,
    val delayMinSec: Int,
    val delayMaxSec: Int,
    val waveSize: Int,
    val status: String
)

data class StatusCampaignChunk(
    val id: Long,
    val campaignId: Long,
    val chunkIndex: Int,
    val groupsJson: String,
    val status: String,
    val errorDetail: String
)

data class VipContact(
    val id: Long,
    val displayNameRaw: String,
    val phone: String
)

data class PlaybookItem(
    val id: Long,
    val name: String,
    val triggerPhrase: String,
    val stepsJson: String,
    val enabled: Boolean
)

data class ScheduledTask(
    val id: Long,
    val title: String,
    val command: String,
    val triggerAtMs: Long,
    val status: String,
    val recurrence: String = "ONCE",
    val contextTrigger: String = "NONE"
)

data class PendingReplyItem(
    val senderRaw: String,
    val userHandle: String,
    val count: Int,
    val oldestMs: Long,
    val newestMs: Long,
    val lastText: String
)

data class MemoryItem(
    val id: Long,
    val content: String,
    val tag: String,
    val createdAtMs: Long,
    val origin: String = "UNKNOWN"
)

data class WaAutoReplyLogRow(
    val id: Long,
    val ruleId: Long,
    val accountProfile: String,
    val packageName: String,
    val sbnKey: String,
    val senderRaw: String,
    val senderNorm: String,
    val eventKind: String,
    val incomingTextPreview: String,
    val replySent: String,
    val status: String,
    val detail: String,
    val createdAtMs: Long
)

data class SupplierDirectoryRow(
    val id: Long,
    val name: String,
    val nameNorm: String,
    val phone: String,
    val phoneNorm: String,
    val waAccountProfile: String,
    val source: String,
    val notes: String,
    val active: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

data class StockCampaignBindingRow(
    val id: Long,
    val campaignName: String,
    val keywordsRaw: String,
    val keywordsNorm: String,
    val primarySupplierId: Long,
    val backupSupplierId: Long?,
    val customerPriceYer: Double?,
    val customerPriceUsd: Double?,
    val currency: String,
    val replyTemplateAvailable: String,
    val replyTemplateHold: String,
    val autoReplyMode: String,
    val enabled: Boolean,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

data class SupplierStockCheckRow(
    val id: Long,
    val bindingId: Long,
    val customerName: String,
    val customerNorm: String,
    val customerSbnKey: String,
    val customerProfile: String,
    val supplierId: Long,
    val supplierName: String,
    val supplierNorm: String,
    val state: String,
    val supplierReplyRaw: String,
    val extractedQty: Int?,
    val extractedWholesaleCost: Double?,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val expiresAtMs: Long
)

class JarvisDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    init {
        try { setWriteAheadLoggingEnabled(true) } catch (_: Throwable) {}
    }

    companion object {
        const val DB_NAME = "jarvis_os.db"
        const val DB_VERSION = 11
        private const val NOTIF_DEDUP_WINDOW_MS = 15L * 60L * 1000L

        @Volatile private var instance: JarvisDb? = null

        fun getInstance(context: Context): JarvisDb =
            instance ?: synchronized(this) {
                instance ?: JarvisDb(context).also { instance = it }
            }

        fun resetInstance() {
            synchronized(this) {
                try {
                    instance?.close()
                } catch (_: Throwable) {
                }
                instance = null
                ShadowDealLedger.resetEnsureFlag()
                WorkVaultRepository.resetEnsureFlag()
            }
        }

        fun sha256Hex(input: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            return md.digest(input.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

        fun computeContentHash(userHandle: String, packageName: String, senderRaw: String, text: String): String {
            val normSender = TextNorm.key(senderRaw)
            val normText = TextNorm.key(text)
            return sha256Hex("$userHandle|$packageName|$normSender|$normText")
        }

        /**
         * Whole-token matcher on normalized text so short Arabic words like "علي"
         * never match substrings inside "على", "تعليم", or "معلومات".
         */
        fun containsWholeToken(haystackNorm: String, needleNorm: String): Boolean {
            val h = haystackNorm.trim()
            val n = needleNorm.trim()
            if (h.isEmpty() || n.isEmpty()) return false
            val escaped = Regex.escape(n)
            val pattern = Regex("(?<![\\p{L}\\p{N}_])$escaped(?![\\p{L}\\p{N}_])")
            return pattern.containsMatchIn(h)
        }
    }

    @Volatile private var notifDedupEnsured = false
    @Volatile private var mediaCacheEnsured = false
    @Volatile private var chatHistoryEnsured = false
    @Volatile private var crashLogEnsured = false
    @Volatile private var batteryTelemetryEnsured = false
    @Volatile private var excludeRulesEnsured = false

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
        try {
            db.rawQuery("PRAGMA busy_timeout = 3000", null).use { it.moveToFirst() }
        } catch (_: Throwable) {
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        // NOTE: Stock Android SQLite (3.44.5 on itel S686LN / Android 15) lacks FTS5.
        // We use normalized content_norm + LIKE (~2.3ms for 1,000 rows).
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS memories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                content TEXT NOT NULL,
                content_norm TEXT NOT NULL,
                tag TEXT NOT NULL DEFAULT 'general',
                origin TEXT NOT NULL DEFAULT 'USER',
                created_at_ms INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_memories_norm ON memories(content_norm)")

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS contacts (
                id TEXT PRIMARY KEY,
                display_name_raw TEXT NOT NULL,
                name_norm TEXT NOT NULL,
                phone TEXT,
                wa_user_handle TEXT NOT NULL DEFAULT 'UserHandle{0}',
                package_name TEXT NOT NULL DEFAULT 'com.whatsapp.w4b',
                created_at_ms INTEGER NOT NULL
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS aliases (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                alias_raw TEXT NOT NULL,
                alias_norm TEXT NOT NULL,
                contact_id TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL,
                FOREIGN KEY(contact_id) REFERENCES contacts(id) ON DELETE CASCADE
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_aliases_norm ON aliases(alias_norm)")

        // Deduplicated Silent WhatsApp Inbox (solves App Twin notification re-flood)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS inbox_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                dedup_hash TEXT NOT NULL UNIQUE,
                user_handle TEXT NOT NULL,
                package_name TEXT NOT NULL,
                sender_raw TEXT NOT NULL,
                sender_norm TEXT NOT NULL,
                text TEXT NOT NULL,
                timestamp_ms INTEGER NOT NULL,
                is_handled INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_inbox_handled ON inbox_messages(is_handled, timestamp_ms)")

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS skills (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE,
                version INTEGER NOT NULL DEFAULT 1,
                json_body TEXT NOT NULL,
                sha256_hash TEXT NOT NULL,
                target_pkg TEXT NOT NULL,
                target_version_code INTEGER NOT NULL DEFAULT 0,
                max_risk TEXT NOT NULL DEFAULT 'EXTERNAL',
                status TEXT NOT NULL DEFAULT 'PENDING',
                last_success_ms INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS api_usage (
                date_pt TEXT PRIMARY KEY,
                requests_count INTEGER NOT NULL DEFAULT 0,
                tokens_est INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS audit_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ts_ms INTEGER NOT NULL,
                origin TEXT NOT NULL,
                action_type TEXT NOT NULL,
                target TEXT NOT NULL,
                risk TEXT NOT NULL,
                decision TEXT NOT NULL,
                detail TEXT NOT NULL DEFAULT ''
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS trajectories (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                ts_ms INTEGER NOT NULL,
                user_cmd TEXT NOT NULL,
                intent TEXT NOT NULL,
                args_json TEXT NOT NULL,
                confirmed INTEGER NOT NULL DEFAULT 0,
                source TEXT NOT NULL DEFAULT 'USER_LOCAL'
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS scheduled_tasks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                command TEXT NOT NULL,
                trigger_at_ms INTEGER NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0,
                last_run_ms INTEGER NOT NULL DEFAULT 0,
                expires_at_ms INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'PENDING'
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS wa_groups (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_profile TEXT NOT NULL,
                group_name TEXT NOT NULL,
                group_name_norm TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                last_mentioned_ms INTEGER NOT NULL DEFAULT 0,
                UNIQUE(account_profile, group_name_norm)
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS status_campaigns (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account_profile TEXT NOT NULL,
                media_uri TEXT NOT NULL,
                media_mime TEXT NOT NULL DEFAULT 'image/*',
                caption TEXT NOT NULL DEFAULT '',
                chunk_size INTEGER NOT NULL DEFAULT 5,
                delay_min_sec INTEGER NOT NULL DEFAULT 10,
                delay_max_sec INTEGER NOT NULL DEFAULT 20,
                wave_size INTEGER NOT NULL DEFAULT 15,
                status TEXT NOT NULL DEFAULT 'RUNNING',
                created_at_ms INTEGER NOT NULL
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS status_campaign_chunks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                campaign_id INTEGER NOT NULL,
                chunk_index INTEGER NOT NULL,
                groups_json TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'PENDING',
                error_detail TEXT NOT NULL DEFAULT '',
                done_at_ms INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY(campaign_id) REFERENCES status_campaigns(id) ON DELETE CASCADE
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS vip_contacts (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                display_name_raw TEXT NOT NULL,
                name_norm TEXT NOT NULL UNIQUE,
                phone TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS playbooks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE,
                trigger_phrase TEXT NOT NULL,
                trigger_norm TEXT NOT NULL,
                steps_json TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                created_at_ms INTEGER NOT NULL
            )
        """.trimIndent())

        ensureNotifDedupTable(db)
        ensureMediaAnalysisCacheTable(db)
        ensureChatHistoryTable(db)
        ensureCrashLogTable(db)
        ensureBatteryTelemetryTable(db)
        ensurePerformanceIndexes(db)
        ensureV7Schema(db)
        ensureV8Schema(db)
        AppPageMapEngine.ensureTable(db)
        ensureV10Schema(db)
        ensureV11Schema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 3) {
            ensureMediaAnalysisCacheTable(db)
            ensureChatHistoryTable(db)
            ensureCrashLogTable(db)
            runCatching { db.execSQL("ALTER TABLE status_campaign_chunks ADD COLUMN policy_version INTEGER NOT NULL DEFAULT 1") }
        }
        if (oldVersion < 4) {
            ensureBatteryTelemetryTable(db)
        }
        if (oldVersion < 5) {
            ensureNotifDedupTable(db)
        }
        if (oldVersion < 6) {
            ensurePerformanceIndexes(db)
        }
        if (oldVersion < 7) {
            ensureV7Schema(db)
        }
        if (oldVersion < 8) {
            ensureV8Schema(db)
        }
        if (oldVersion < 9) {
            AppPageMapEngine.ensureTable(db)
        }
        if (oldVersion < 10) {
            ensureV10Schema(db)
        }
    }

    private fun ensureV11Schema(db: SQLiteDatabase) {
        val exists = db.rawQuery("PRAGMA table_info(scheduled_tasks)", null).use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            var found = false
            while (cursor.moveToNext()) if (cursor.getString(name) == "delivery_pending") found = true
            found
        }
        if (!exists) db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN delivery_pending INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_reminder_delivery ON scheduled_tasks(delivery_pending, status)")
    }

    private fun ensureV8Schema(db: SQLiteDatabase) {
        ShadowDealLedger.ensureTable(db)
        val taskCols = HashSet<String>()
        db.rawQuery("PRAGMA table_info(scheduled_tasks)", null)?.use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) taskCols.add(c.getString(nameIdx).orEmpty())
            }
        }
        val extraCols = listOf(
            "category" to "TEXT NOT NULL DEFAULT 'PERSONAL'",
            "priority" to "TEXT NOT NULL DEFAULT 'NORMAL'",
            "recurrence_type" to "TEXT NOT NULL DEFAULT 'ONCE'",
            "recurrence_value" to "INTEGER NOT NULL DEFAULT 0",
            "context_trigger" to "TEXT NOT NULL DEFAULT 'NONE'",
            "snooze_count" to "INTEGER NOT NULL DEFAULT 0"
        )
        for ((col, def) in extraCols) {
            if (col !in taskCols) {
                runCatching { db.execSQL("ALTER TABLE scheduled_tasks ADD COLUMN $col $def") }
            }
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS reminder_rule_state (
                rule_key TEXT PRIMARY KEY,
                last_fired_ms INTEGER NOT NULL DEFAULT 0,
                snoozed_until_ms INTEGER NOT NULL DEFAULT 0,
                fire_count INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    fun addSmartReminder(
        title: String,
        command: String,
        triggerAtMs: Long,
        category: String = "PERSONAL",
        priority: String = "NORMAL",
        recurrenceType: String = "ONCE",
        recurrenceValue: Int = 0,
        contextTrigger: String = "NONE"
    ): Long {
        val cv = ContentValues().apply {
            put("title", title.trim())
            put("command", command.trim())
            put("trigger_at_ms", triggerAtMs)
            put("status", "PENDING")
            put("category", category)
            put("priority", priority)
            put("recurrence_type", recurrenceType)
            put("recurrence_value", recurrenceValue)
            put("context_trigger", contextTrigger)
            put("snooze_count", 0)
        }
        return writableDatabase.insert("scheduled_tasks", null, cv)
    }

    fun snoozeScheduledTask(id: Long, newTriggerAtMs: Long, occurrence: Long): Boolean {
        val db = writableDatabase
        db.compileStatement("UPDATE scheduled_tasks SET status = 'PENDING', trigger_at_ms = ?, context_trigger = 'NONE', snooze_count = COALESCE(snooze_count, 0) + 1, delivery_pending = 0 WHERE id = ? AND status = 'DONE' AND COALESCE(snooze_count,0) < 6 AND last_run_ms = ?").use { stmt ->
            stmt.bindLong(1, newTriggerAtMs); stmt.bindLong(2, id); stmt.bindLong(3, occurrence)
            return stmt.executeUpdateDelete() == 1
        }
    }

    fun listPendingContextReminders(contextTrigger: String): List<ScheduledTask> {
        val out = ArrayList<ScheduledTask>()
        readableDatabase.rawQuery(
            "SELECT id, title, command, trigger_at_ms, status FROM scheduled_tasks WHERE status = 'PENDING' AND context_trigger = ? ORDER BY trigger_at_ms ASC",
            arrayOf(contextTrigger)
        ).use { c ->
            while (c.moveToNext()) {
                out.add(ScheduledTask(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4)))
            }
        }
        return out
    }

    private fun ensureV7Schema(db: SQLiteDatabase) {
        for (stmt in JarvisDbV7Schema.getMigrationV7Statements()) {
            db.execSQL(stmt)
        }
        val waCols = HashSet<String>()
        db.rawQuery("PRAGMA table_info(wa_groups)", null)?.use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) waCols.add(c.getString(nameIdx).orEmpty())
            }
        }
        if ("category" !in waCols) {
            runCatching {
                db.execSQL("ALTER TABLE wa_groups ADD COLUMN category TEXT NOT NULL DEFAULT '${GroupCategoryEngine.DEFAULT_CATEGORY}'")
            }
        }
        if ("category_updated_ms" !in waCols) {
            runCatching {
                db.execSQL("ALTER TABLE wa_groups ADD COLUMN category_updated_ms INTEGER NOT NULL DEFAULT 0")
            }
        }
    }

    private fun ensurePerformanceIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_status_trigger ON scheduled_tasks(status, trigger_at_ms)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chunks_campaign_status ON status_campaign_chunks(campaign_id, status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_audit_ts ON audit_log(ts_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_inbox_sender_norm ON inbox_messages(is_handled, sender_norm)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_wa_groups_profile_enabled ON wa_groups(account_profile, enabled)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_playbooks_trigger ON playbooks(enabled, trigger_norm)")
    }

    private fun ensureNotifDedupTable(db: SQLiteDatabase) {
        if (notifDedupEnsured) return
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS notif_dedup (
                content_hash TEXT PRIMARY KEY,
                last_seen_ms INTEGER NOT NULL
            )
        """.trimIndent())
        notifDedupEnsured = true
    }

    private fun ensureMediaAnalysisCacheTable(db: SQLiteDatabase) {
        if (mediaCacheEnsured) return
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS media_analysis_cache (
                uri_str TEXT PRIMARY KEY,
                size_bytes INTEGER NOT NULL,
                modified_ms INTEGER NOT NULL,
                sha256 TEXT NOT NULL,
                dhash INTEGER NOT NULL,
                blur_var REAL NOT NULL,
                is_screenshot INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL
            )
        """.trimIndent())
        mediaCacheEnsured = true
    }

    // ─── Memories ───
    fun addMemory(content: String, tag: String = "general", origin: String = "USER"): Long {
        val cv = ContentValues().apply {
            put("content", content.trim())
            put("content_norm", TextNorm.key(content))
            put("tag", tag)
            put("origin", origin)
            put("created_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.insert("memories", null, cv)
    }

    fun searchMemories(query: String, limit: Int = 15): List<MemoryItem> {
        val norm = TextNorm.key(LocalSearchPolicy.query(query))
        if (limit <= 0) return emptyList()
        if (query.isNotBlank() && norm.isEmpty()) return emptyList()
        val out = ArrayList<MemoryItem>()
        val sql = if (norm.isEmpty()) {
            "SELECT id, content, tag, created_at_ms, origin FROM memories ORDER BY id DESC LIMIT ?"
        } else {
            "SELECT id, content, tag, created_at_ms, origin FROM memories WHERE content_norm LIKE ? ESCAPE '!' ORDER BY id DESC LIMIT ?"
        }
        val args = if (norm.isEmpty()) arrayOf(LocalSearchPolicy.limit(limit).toString()) else arrayOf("%${norm.replace("!", "!!").replace("%", "!%").replace("_", "!_")}%", LocalSearchPolicy.limit(limit).toString())
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(MemoryItem(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4) ?: "UNKNOWN"))
            }
        }
        return out
    }

    internal fun recallMemories(query: String, limit: Int = 15): List<MemoryItem> {
        if (limit <= 0 || RecallPolicy.terms(query).isEmpty()) return emptyList()
        val hits = (listOf(LocalSearchPolicy.query(query)) + RecallPolicy.terms(query)).distinct().take(9)
            .flatMap { searchMemories(it, 30) }.distinctBy { it.id }
        val byId = hits.associateBy { it.id }
        return RecallPolicy.rank(query, hits.map { RecallCandidate(it.id, it.content, it.tag, it.createdAtMs) }, limit)
            .mapNotNull { byId[it.id] }
    }

    fun memoryCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM memories", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    // ─── Contacts & Aliases (JarvisCore compatible) ───
    fun upsertContactAndAlias(
        displayNameRaw: String,
        aliasRaw: String,
        phone: String? = null,
        waUserHandle: String = "UserHandle{0}",
        packageName: String = "com.whatsapp.w4b"
    ): String {
        val contactId = "c_${sha256Hex("${displayNameRaw.trim()}|$waUserHandle").take(12)}"
        val now = System.currentTimeMillis()
        val cValues = ContentValues().apply {
            put("id", contactId)
            put("display_name_raw", displayNameRaw.trim())
            put("name_norm", TextNorm.key(displayNameRaw))
            if (phone != null) put("phone", phone.trim())
            put("wa_user_handle", waUserHandle)
            put("package_name", packageName)
            put("created_at_ms", now)
        }
        writableDatabase.insertWithOnConflict("contacts", null, cValues, SQLiteDatabase.CONFLICT_REPLACE)

        // Ensure primary display name is always searchable
        addAliasIfMissing(displayNameRaw.trim(), contactId)
        if (aliasRaw.isNotBlank() && aliasRaw.trim() != displayNameRaw.trim()) {
            addAliasIfMissing(aliasRaw.trim(), contactId)
        }
        return contactId
    }

    private fun addAliasIfMissing(aliasRaw: String, contactId: String) {
        val norm = TextNorm.key(aliasRaw)
        val exists = readableDatabase.rawQuery(
            "SELECT 1 FROM aliases WHERE alias_raw = ? AND contact_id = ? LIMIT 1",
            arrayOf(aliasRaw, contactId)
        ).use { it.moveToFirst() }
        if (!exists) {
            val av = ContentValues().apply {
                put("alias_raw", aliasRaw)
                put("alias_norm", norm)
                put("contact_id", contactId)
                put("created_at_ms", System.currentTimeMillis())
            }
            writableDatabase.insert("aliases", null, av)
        }
    }

    fun getAllJarvisContacts(): List<Contact> {
        val list = ArrayList<Contact>()
        readableDatabase.rawQuery("SELECT id, display_name_raw FROM contacts ORDER BY display_name_raw", null).use { c ->
            while (c.moveToNext()) {
                list.add(Contact(c.getString(0), c.getString(1)))
            }
        }
        return list
    }

    fun getAllAliasMap(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        readableDatabase.rawQuery("SELECT alias_raw, contact_id FROM aliases", null).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0)] = c.getString(1)
            }
        }
        return map
    }

    fun getContactPhone(contactId: String): String? =
        readableDatabase.rawQuery("SELECT phone FROM contacts WHERE id = ? LIMIT 1", arrayOf(contactId)).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
        }

    // ─── Deduplicated Silent Inbox ───
    fun insertInboxMessage(
        userHandle: String,
        packageName: String,
        senderRaw: String,
        text: String,
        timestampMs: Long
    ): Boolean {
        val cleanText = text.trim()
        val cleanSender = senderRaw.trim()
        if (cleanText.isEmpty() || cleanSender.isEmpty()) return false
        // 15-minute rolling content-hash dedup prevents duplicate App Twin / repost floods
        val contentHash = computeContentHash(userHandle, packageName, cleanSender, cleanText)
        val db = writableDatabase
        val nowMs = if (timestampMs > 0L) timestampMs else System.currentTimeMillis()
        db.beginTransaction()
        try {
            var duplicateWithinWindow = false
            db.rawQuery("SELECT last_seen_ms FROM notif_dedup WHERE content_hash = ? LIMIT 1", arrayOf(contentHash)).use { c ->
                if (c.moveToFirst()) {
                    val lastSeen = c.getLong(0)
                    if (kotlin.math.abs(nowMs - lastSeen) < NOTIF_DEDUP_WINDOW_MS) {
                        duplicateWithinWindow = true
                    }
                }
            }
            if (duplicateWithinWindow) {
                db.setTransactionSuccessful()
                return false
            }
            val dedupCv = ContentValues().apply {
                put("content_hash", contentHash)
                put("last_seen_ms", nowMs)
            }
            db.insertWithOnConflict("notif_dedup", null, dedupCv, SQLiteDatabase.CONFLICT_REPLACE)
            // Prune stale dedup entries older than 6 hours periodically
            if ((nowMs % 50L) == 0L) {
                db.delete("notif_dedup", "last_seen_ms < ?", arrayOf((nowMs - 6L * 3600L * 1000L).toString()))
            }

            // Round timestamp to 5-second bucket as secondary unique key
            val bucket = timestampMs / 5_000L
            val hash = sha256Hex("$userHandle|$packageName|$cleanSender|$cleanText|$bucket")
            val cv = ContentValues().apply {
                put("dedup_hash", hash)
                put("user_handle", userHandle)
                put("package_name", packageName)
                put("sender_raw", cleanSender)
                put("sender_norm", TextNorm.key(cleanSender))
                put("text", cleanText)
                put("timestamp_ms", timestampMs)
                put("is_handled", 0)
            }
            val rowId = db.insertWithOnConflict("inbox_messages", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            db.setTransactionSuccessful()
            return rowId != -1L
        } finally {
            db.endTransaction()
        }
    }

    fun getUnhandledInbox(senderFilter: String? = null, limit: Int = 30): List<InboxMessage> {
        val boundedLimit = LocalSearchPolicy.limit(limit)
        if (boundedLimit == 0) return emptyList()
        val norm = if (!senderFilter.isNullOrBlank()) TextNorm.key(LocalSearchPolicy.query(senderFilter)) else ""
        // An explicit filter that normalizes to nothing must not become an all-inbox query.
        if (!senderFilter.isNullOrBlank() && norm.isEmpty()) return emptyList()
        val sql = if (norm.isEmpty()) {
            "SELECT id, user_handle, package_name, sender_raw, text, timestamp_ms, is_handled FROM inbox_messages WHERE is_handled = 0 ORDER BY timestamp_ms DESC LIMIT ?"
        } else {
            "SELECT id, user_handle, package_name, sender_raw, text, timestamp_ms, is_handled FROM inbox_messages WHERE is_handled = 0 AND sender_norm LIKE ? ESCAPE '!' ORDER BY timestamp_ms DESC LIMIT ?"
        }
        val args = if (norm.isEmpty()) arrayOf(boundedLimit.toString()) else arrayOf(LocalSearchPolicy.literalLike(norm), boundedLimit.toString())
        val out = ArrayList<InboxMessage>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(
                    InboxMessage(
                        id = c.getLong(0),
                        userHandle = c.getString(1),
                        packageName = c.getString(2),
                        senderRaw = c.getString(3),
                        text = c.getString(4),
                        timestampMs = c.getLong(5),
                        isHandled = c.getInt(6) == 1
                    )
                )
            }
        }
        return out
    }

    fun unhandledCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM inbox_messages WHERE is_handled = 0", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }

    fun markAllInboxHandled(): Int {
        val cv = ContentValues().apply { put("is_handled", 1) }
        return writableDatabase.update("inbox_messages", cv, "is_handled = 0", null)
    }

    fun markInboxHandledBySender(senderQuery: String): Int {
        val qNorm = PhoneContactsHelper.normalizeForCmd(senderQuery)
        if (qNorm.isEmpty()) return 0
        val ids = ArrayList<Long>()
        readableDatabase.rawQuery(
            "SELECT id, sender_raw FROM inbox_messages WHERE is_handled = 0",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val sNorm = PhoneContactsHelper.normalizeForCmd(c.getString(1).orEmpty())
                if (sNorm.contains(qNorm)) ids.add(c.getLong(0))
            }
        }
        if (ids.isEmpty()) return 0
        val cv = ContentValues().apply { put("is_handled", 1) }
        var total = 0
        for (id in ids) {
            total += writableDatabase.update("inbox_messages", cv, "id = ?", arrayOf(id.toString()))
        }
        return total
    }

    // ─── Audit & User Trajectories (Needle 3 ready, user-only!) ───
    fun markInboxHandledById(id: Long): Int {
        val cv = ContentValues().apply { put("is_handled", 1) }
        return writableDatabase.update("inbox_messages", cv, "id = ?", arrayOf(id.toString()))
    }

    fun logAudit(origin: String, actionType: String, target: String, risk: String, decision: String, detail: String = "") {
        val cv = ContentValues().apply {
            put("ts_ms", System.currentTimeMillis())
            put("origin", origin)
            put("action_type", actionType)
            put("target", target)
            put("risk", risk)
            put("decision", decision)
            put("detail", detail)
        }
        writableDatabase.insert("audit_log", null, cv)
    }

    fun logUserTrajectory(userCmd: String, intent: String, argsJson: String, confirmed: Boolean) {
        val cv = ContentValues().apply {
            put("ts_ms", System.currentTimeMillis())
            put("user_cmd", userCmd)
            put("intent", intent)
            put("args_json", argsJson)
            put("confirmed", if (confirmed) 1 else 0)
            put("source", "USER_LOCAL")
        }
        writableDatabase.insert("trajectories", null, cv)
    }

    fun getConfirmedTrajectories(limit: Int = 300): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery(
            "SELECT user_cmd, intent FROM trajectories WHERE confirmed = 1 AND source = 'USER_LOCAL' ORDER BY ts_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(c.getString(0) to c.getString(1))
            }
        }
        return out
    }


    // ─── API Usage Quota (Pacific Time date key) ───
    fun getApiUsageToday(datePt: String): Int =
        readableDatabase.rawQuery(
            "SELECT requests_count FROM api_usage WHERE date_pt = ? LIMIT 1",
            arrayOf(datePt)
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun incrementApiUsage(datePt: String, estTokens: Int = 0): Int {
        val wdb = writableDatabase
        wdb.beginTransaction()
        try {
            val prev = wdb.rawQuery(
                "SELECT requests_count, tokens_est FROM api_usage WHERE date_pt = ? LIMIT 1",
                arrayOf(datePt)
            ).use { c -> if (c.moveToFirst()) c.getInt(0) to c.getInt(1) else null }
            val nextCount = (prev?.first ?: 0) + 1
            val nextTokens = (prev?.second ?: 0) + estTokens
            val cv = ContentValues().apply {
                put("date_pt", datePt)
                put("requests_count", nextCount)
                put("tokens_est", nextTokens)
            }
            wdb.insertWithOnConflict("api_usage", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            wdb.setTransactionSuccessful()
            return nextCount
        } finally {
            wdb.endTransaction()
        }
    }

    fun pruneOldHandledInbox(olderThanDays: Int = 30): Int {
        val cutoff = System.currentTimeMillis() - olderThanDays.toLong() * 86_400_000L
        return writableDatabase.delete("inbox_messages", "is_handled = 1 AND timestamp_ms < ?", arrayOf(cutoff.toString()))
    }

    fun getRecentAuditLogs(limit: Int = 25): List<String> {
        val out = ArrayList<String>()
        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
        readableDatabase.rawQuery(
            "SELECT ts_ms, origin, action_type, target, decision, detail FROM audit_log ORDER BY ts_ms DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val ts = fmt.format(java.util.Date(c.getLong(0)))
                val line = "[$ts] ${c.getString(1)} | ${c.getString(2)} -> ${c.getString(3)} (${c.getString(4)})"
                val det = c.getString(5)
                out.add(if (!det.isNullOrBlank()) "$line • ${det.take(60)}" else line)
            }
        }
        return out
    }


    // ─── Pending Reply Tracker (excludes '~' broadcast/ad channels) ───
    fun getPendingReplies(limit: Int = 15): List<PendingReplyItem> {
        val raw = getUnhandledInbox(null, limit = 250)
        val grouped = LinkedHashMap<String, MutableList<InboxMessage>>()
        for (m in raw) {
            if (m.senderRaw.trimStart().startsWith("~")) continue
            val key = "${m.senderRaw.trim()}|${m.userHandle}"
            grouped.getOrPut(key) { ArrayList() }.add(m)
        }
        return grouped.values.mapNotNull { list ->
            val oldest = list.minByOrNull { it.timestampMs } ?: return@mapNotNull null
            val newest = list.maxByOrNull { it.timestampMs } ?: return@mapNotNull null
            PendingReplyItem(
                senderRaw = newest.senderRaw,
                userHandle = newest.userHandle,
                count = list.size,
                oldestMs = oldest.timestampMs,
                newestMs = newest.timestampMs,
                lastText = newest.text
            )
        }.sortedBy { it.oldestMs }.take(limit)
    }

    // ─── Scheduled Tasks / Reminders (setAlarmClock backed) ───
    fun addScheduledTask(title: String, command: String, triggerAtMs: Long): Long {
        val cv = ContentValues().apply {
            put("title", title.trim().ifEmpty { "تذكير JARVIS" })
            put("command", command.trim())
            put("trigger_at_ms", triggerAtMs)
            put("status", "PENDING")
        }
        return writableDatabase.insert("scheduled_tasks", null, cv)
    }

    fun getPendingTimedReminders(): List<ScheduledTask> = getPendingScheduledTasksInternal(true)
    fun getPendingScheduledTasks(): List<ScheduledTask> = getPendingScheduledTasksInternal(false)
    private fun getPendingScheduledTasksInternal(timedOnly: Boolean): List<ScheduledTask> {
        val out = ArrayList<ScheduledTask>()
        readableDatabase.rawQuery(
            "SELECT id, title, command, trigger_at_ms, status, recurrence_type, context_trigger FROM scheduled_tasks WHERE status = 'PENDING'" +
                (if (timedOnly) " AND context_trigger = 'NONE'" else "") + " ORDER BY trigger_at_ms ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(ScheduledTask(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4), c.getString(5), c.getString(6)))
            }
        }
        return out
    }

    fun getDueTasksUntil(untilMs: Long): List<ScheduledTask> {
        val out = ArrayList<ScheduledTask>()
        readableDatabase.rawQuery(
            "SELECT id, title, command, trigger_at_ms, status FROM scheduled_tasks WHERE status = 'PENDING' AND trigger_at_ms <= ? ORDER BY trigger_at_ms ASC",
            arrayOf(untilMs.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(ScheduledTask(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3), c.getString(4)))
            }
        }
        return out
    }

    internal fun countdown(): CountdownSnapshot? = readableDatabase.rawQuery(
        "SELECT id, status, trigger_at_ms, last_run_ms FROM scheduled_tasks WHERE category = 'COUNTDOWN' ORDER BY id DESC LIMIT 1", null
    ).use { c -> if (c.moveToFirst()) CountdownSnapshot(c.getLong(0), c.getString(1), c.getLong(2), c.getLong(3)) else null }

    internal fun isCountdown(id: Long): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM scheduled_tasks WHERE id = ? AND category = 'COUNTDOWN'", arrayOf(id.toString())
    ).use { it.moveToFirst() }

    internal fun startCountdown(durationMs: Long, now: Long): Long {
        val deadline = CountdownPolicy.deadline(now, durationMs) ?: return -1
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (countdown()?.status in setOf("PENDING", "PAUSED")) return -1
            val id = addSmartReminder("انتهى المؤقت / Timer finished", "", deadline, category = "COUNTDOWN")
            check(id > 0)
            db.setTransactionSuccessful()
            return id
        } finally { db.endTransaction() }
    }

    internal fun pauseCountdown(id: Long, now: Long): Boolean {
        val values = ContentValues().apply { put("status", "PAUSED"); put("last_run_ms", now) }
        return writableDatabase.update("scheduled_tasks", values,
            "id = ? AND category = 'COUNTDOWN' AND status = 'PENDING' AND trigger_at_ms > ?",
            arrayOf(id.toString(), now.toString())) == 1
    }

    internal fun resumeCountdown(id: Long, now: Long): Boolean {
        val timer = countdown()?.takeIf { it.id == id && it.status == "PAUSED" } ?: return false
        val deadline = CountdownPolicy.deadline(now, timer.remainingMs(now)) ?: return false
        val values = ContentValues().apply { put("status", "PENDING"); put("trigger_at_ms", deadline); put("last_run_ms", 0L) }
        return writableDatabase.update("scheduled_tasks", values,
            "id = ? AND category = 'COUNTDOWN' AND status = 'PAUSED' AND last_run_ms = ? AND trigger_at_ms = ?",
            arrayOf(id.toString(), timer.pausedAtMs.toString(), timer.dueMs.toString())) == 1
    }

    internal fun cancelCountdown(id: Long): Boolean {
        val values = ContentValues().apply { put("status", "CANCELLED") }
        return writableDatabase.update("scheduled_tasks", values,
            "id = ? AND category = 'COUNTDOWN' AND status IN ('PENDING','PAUSED')",
            arrayOf(id.toString())) == 1
    }

    fun getReminderTitle(id: Long): String? = readableDatabase.rawQuery(
        "SELECT title FROM scheduled_tasks WHERE id = ?", arrayOf(id.toString())
    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun claimDueReminder(id: Long, nowMs: Long): Boolean {
        val cv = ContentValues().apply { put("status", "DONE"); put("last_run_ms", nowMs); put("delivery_pending", 1) }
        return writableDatabase.update("scheduled_tasks", cv,
            "id = ? AND status = 'PENDING' AND context_trigger = 'NONE' AND trigger_at_ms <= ?",
            arrayOf(id.toString(), nowMs.toString())) == 1
    }

    /** The occurrence and its successor commit together. A snooze only repeats the fired row. */
    fun fireTimedOccurrence(id: Long, now: Long): Pair<Boolean, ScheduledTask?> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (!claimDueReminder(id, now)) return false to null
            val successor = db.rawQuery(
                "SELECT title, command, trigger_at_ms, recurrence_type, recurrence_value, snooze_count FROM scheduled_tasks WHERE id = ?",
                arrayOf(id.toString())
            ).use { row ->
                check(row.moveToFirst())
                val type = row.getString(3)
                val minute = row.getInt(4)
                val next = if (row.getInt(5) == 0) ReminderTime.next(row.getLong(2), now, type, minute) else null
                next?.let {
                    val nextId = addSmartReminder(row.getString(0), row.getString(1), it,
                        recurrenceType = type, recurrenceValue = minute)
                    check(nextId > 0)
                    ScheduledTask(nextId, row.getString(0), row.getString(1), it, "PENDING", type)
                }
            }
            db.setTransactionSuccessful()
            return true to successor
        } finally {
            db.endTransaction()
        }
    }

    fun claimContextReminder(id: Long, trigger: String, nowMs: Long): Boolean {
        if (trigger == "NONE") return false
        val cv = ContentValues().apply { put("status", "DONE"); put("last_run_ms", nowMs); put("delivery_pending", 1) }
        return writableDatabase.update("scheduled_tasks", cv,
            "id = ? AND status = 'PENDING' AND context_trigger = ? AND trigger_at_ms <= ?",
            arrayOf(id.toString(), trigger, nowMs.toString())) == 1
    }

    fun pendingReminderDeliveryIds(): List<Long> = readableDatabase.rawQuery(
        "SELECT id FROM scheduled_tasks WHERE delivery_pending = 1 AND status = 'DONE' ORDER BY last_run_ms, id", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) } }

    fun pendingReminderDelivery(id: Long): Pair<String, String>? = readableDatabase.rawQuery(
        "SELECT title, context_trigger FROM scheduled_tasks WHERE id = ? AND delivery_pending = 1 AND status = 'DONE'",
        arrayOf(id.toString())
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) to cursor.getString(1) else null }

    fun reminderOccurrence(id: Long): Long? = readableDatabase.rawQuery(
        "SELECT last_run_ms FROM scheduled_tasks WHERE id = ? AND status = 'DONE'", arrayOf(id.toString())
    ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

    fun acknowledgeReminderDelivery(id: Long) {
        val values = ContentValues().apply { put("delivery_pending", 0) }
        writableDatabase.update("scheduled_tasks", values, "id = ? AND status = 'DONE'", arrayOf(id.toString()))
    }

    fun markScheduledTaskDone(id: Long) {
        val cv = ContentValues().apply {
            put("status", "DONE")
            put("last_run_ms", System.currentTimeMillis())
        }
        writableDatabase.update("scheduled_tasks", cv, "id = ?", arrayOf(id.toString()))
    }

    fun cancelScheduledTask(id: Long): Int {
        val cv = ContentValues().apply { put("status", "CANCELLED") }
        return writableDatabase.update("scheduled_tasks", cv, "id = ? AND status = 'PENDING'", arrayOf(id.toString()))
    }


    // ─── Phase 2: WhatsApp Groups (Primary & Twin separated) ───
    fun upsertWaGroup(accountProfile: String, groupName: String): Boolean {
        val clean = groupName.trim()
        val norm = TextNorm.key(clean)
        if (clean.isEmpty() || norm.isEmpty()) return false
        val cv = ContentValues().apply {
            put("account_profile", accountProfile)
            put("group_name", clean)
            put("group_name_norm", norm)
            put("enabled", 1)
        }
        val row = writableDatabase.insertWithOnConflict("wa_groups", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        return row != -1L
    }

    fun getWaGroups(accountProfile: String, onlyEnabled: Boolean = false): List<WaGroupItem> {
        val out = ArrayList<WaGroupItem>()
        val sql = if (onlyEnabled) {
            "SELECT id, account_profile, group_name, enabled, last_mentioned_ms FROM wa_groups WHERE account_profile = ? AND enabled = 1 ORDER BY id ASC"
        } else {
            "SELECT id, account_profile, group_name, enabled, last_mentioned_ms FROM wa_groups WHERE account_profile = ? ORDER BY enabled DESC, id ASC"
        }
        readableDatabase.rawQuery(sql, arrayOf(accountProfile)).use { c ->
            while (c.moveToNext()) {
                out.add(WaGroupItem(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getLong(4)))
            }
        }
        return out
    }

    fun setAllWaGroupsEnabled(accountProfile: String, enabled: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("wa_groups", cv, "account_profile = ?", arrayOf(accountProfile))
    }

    fun getLatestCampaignReport(): String {
        readableDatabase.rawQuery(
            "SELECT id, account_profile, status FROM status_campaigns ORDER BY id DESC LIMIT 1",
            null
        ).use { c ->
            if (!c.moveToFirst()) return "لا توجد حملات مسجّلة بعد."
            val cid = c.getLong(0)
            val prof = c.getString(1)
            val st = c.getString(2)
            var done = 0
            var failed = 0
            var pending = 0
            readableDatabase.rawQuery(
                "SELECT status, COUNT(*) FROM status_campaign_chunks WHERE campaign_id = ? GROUP BY status",
                arrayOf(cid.toString())
            ).use { cc ->
                while (cc.moveToNext()) {
                    when (cc.getString(0)) {
                        "DONE" -> done = cc.getInt(1)
                        "FAILED" -> failed = cc.getInt(1)
                        "PENDING" -> pending = cc.getInt(1)
                    }
                }
            }
            val total = done + failed + pending
            val reasons = ArrayList<String>()
            if (failed > 0) {
                readableDatabase.rawQuery(
                    "SELECT error_detail, COUNT(*) FROM status_campaign_chunks WHERE campaign_id = ? AND status = 'FAILED' GROUP BY error_detail LIMIT 5",
                    arrayOf(cid.toString())
                ).use { rc ->
                    while (rc.moveToNext()) {
                        val det = rc.getString(0)?.trim().orEmpty().ifEmpty { "سبب غير محدد" }
                        reasons.add("  - $det (${rc.getInt(1)}×)")
                    }
                }
            }
            val reasonBlock = if (reasons.isNotEmpty()) "\nأسباب الفشل:\n" + reasons.joinToString("\n") else ""
            return "تقرير آخر حملة (#$cid • $prof • $st):\n• ناجحة: $done / $total حالة\n• فاشلة: $failed\n• متبقية: $pending$reasonBlock"
        }
    }

    private fun ensureExcludeRulesTable() {
        if (excludeRulesEnsured) return
        writableDatabase.execSQL(
            """
            CREATE TABLE IF NOT EXISTS wa_exclude_rules (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                keyword_raw TEXT NOT NULL,
                keyword_norm TEXT NOT NULL UNIQUE,
                created_at_ms INTEGER NOT NULL
            );
            """.trimIndent()
        )
        excludeRulesEnsured = true
    }

    fun addExcludeKeyword(keyword: String): Boolean {
        val clean = keyword.trim()
        val norm = PhoneContactsHelper.normalizeForCmd(clean)
        if (clean.length < 2 || norm.length < 2) return false
        ensureExcludeRulesTable()
        val cv = ContentValues().apply {
            put("keyword_raw", clean)
            put("keyword_norm", norm)
            put("created_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict("wa_exclude_rules", null, cv, SQLiteDatabase.CONFLICT_IGNORE) > 0
    }

    fun getExcludeKeywords(): List<String> {
        ensureExcludeRulesTable()
        val out = ArrayList<String>()
        readableDatabase.rawQuery("SELECT keyword_raw FROM wa_exclude_rules ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun setWaGroupsEnabledByIds(ids: List<Long>, enabled: Boolean): Int {
        if (ids.isEmpty()) return 0
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        var total = 0
        val wdb = writableDatabase
        wdb.beginTransaction()
        try {
            for (id in ids) {
                total += wdb.update("wa_groups", cv, "id = ?", arrayOf(id.toString()))
            }
            wdb.setTransactionSuccessful()
        } finally {
            wdb.endTransaction()
        }
        return total
    }

    fun setWaGroupsEnabledByKeyword(keyword: String, enabled: Boolean, accountProfile: String? = null): Pair<Int, List<String>> {
        val qNorm = PhoneContactsHelper.normalizeForCmd(keyword)
        if (qNorm.length < 2) return 0 to emptyList()
        val profiles = if (accountProfile != null) listOf(accountProfile) else listOf("PRIMARY", "TWIN")
        val ids = ArrayList<Long>()
        val names = ArrayList<String>()
        for (p in profiles) {
            for (g in getWaGroups(p, onlyEnabled = false)) {
                if (g.enabled != enabled && PhoneContactsHelper.normalizeForCmd(g.groupName).contains(qNorm)) {
                    ids.add(g.id)
                    names.add(g.groupName)
                }
            }
        }
        val changed = setWaGroupsEnabledByIds(ids, enabled)
        return changed to names
    }

    fun enableOnlyMatchingKeywords(accountProfile: String, normKeywords: List<String>): Int {
        val all = getWaGroups(accountProfile, onlyEnabled = false)
        val enableIds = ArrayList<Long>()
        val disableIds = ArrayList<Long>()
        for (g in all) {
            val gNorm = PhoneContactsHelper.normalizeForCmd(g.groupName)
            if (normKeywords.any { k -> gNorm.contains(k) }) enableIds.add(g.id) else disableIds.add(g.id)
        }
        setWaGroupsEnabledByIds(disableIds, false)
        setWaGroupsEnabledByIds(enableIds, true)
        return enableIds.size
    }

    fun getDisabledWaGroups(accountProfile: String? = null): List<WaGroupItem> {
        val out = ArrayList<WaGroupItem>()
        val sql = if (accountProfile != null) {
            "SELECT id, account_profile, group_name, enabled, last_mentioned_ms FROM wa_groups WHERE account_profile = ? AND enabled = 0 ORDER BY group_name ASC"
        } else {
            "SELECT id, account_profile, group_name, enabled, last_mentioned_ms FROM wa_groups WHERE enabled = 0 ORDER BY account_profile ASC, group_name ASC"
        }
        val args = if (accountProfile != null) arrayOf(accountProfile) else null
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(WaGroupItem(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getLong(4)))
            }
        }
        return out
    }

    fun clearWaGroups(accountProfile: String): Int =
        writableDatabase.delete("wa_groups", "account_profile = ?", arrayOf(accountProfile))

    fun countChunksByStatus(campaignId: Long): Triple<Int, Int, Int> {
        var done = 0
        var failed = 0
        var pending = 0
        readableDatabase.rawQuery(
            "SELECT status, COUNT(*) FROM status_campaign_chunks WHERE campaign_id = ? GROUP BY status",
            arrayOf(campaignId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                when (c.getString(0)) {
                    "DONE" -> done += c.getInt(1)
                    "FAILED" -> failed += c.getInt(1)
                    "PENDING", "SUBMITTING", "UNKNOWN" -> pending += c.getInt(1)
                }
            }
        }
        return Triple(done, failed, pending)
    }

    fun setWaGroupEnabled(groupId: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("wa_groups", cv, "id = ?", arrayOf(groupId.toString()))
    }

    fun autoExcludeInactiveGroup(accountProfile: String, groupName: String): Int {
        val clean = groupName.trim()
        val norm = TextNorm.key(clean)
        if (clean.isEmpty()) return 0
        val cv = ContentValues().apply { put("enabled", 0) }
        return writableDatabase.update(
            "wa_groups",
            cv,
            "account_profile = ? AND (group_name = ? OR group_name_norm = ?)",
            arrayOf(accountProfile, clean, norm)
        )
    }

    fun popReplacementGroupForBackfill(campaignId: Long, excludeGroups: Set<String>): String? {
        val wdb = writableDatabase
        wdb.beginTransaction()
        try {
            var chosenChunkId = -1L
            var chosenGroup: String? = null
            var remainingJson: String? = null
            var becomesEmpty = false

            wdb.rawQuery(
                "SELECT id, groups_json FROM status_campaign_chunks WHERE campaign_id = ? AND status = 'PENDING' ORDER BY chunk_index DESC",
                arrayOf(campaignId.toString())
            ).use { c ->
                while (c.moveToNext() && chosenGroup == null) {
                    val cid = c.getLong(0)
                    val rawJson = c.getString(1).orEmpty()
                    val arr = try { org.json.JSONArray(rawJson) } catch (_: Throwable) { org.json.JSONArray() }
                    val list = ArrayList<String>()
                    for (i in 0 until arr.length()) {
                        val g = arr.optString(i, "").trim()
                        if (g.isNotEmpty()) list.add(g)
                    }
                    val pickIdx = list.indexOfFirst { it !in excludeGroups }
                    if (pickIdx >= 0) {
                        chosenChunkId = cid
                        chosenGroup = list.removeAt(pickIdx)
                        if (list.isEmpty()) {
                            becomesEmpty = true
                        } else {
                            val newArr = org.json.JSONArray()
                            for (g in list) newArr.put(g)
                            remainingJson = newArr.toString()
                        }
                    }
                }
            }

            if (chosenGroup != null && chosenChunkId > 0L) {
                val cv = ContentValues()
                if (becomesEmpty) {
                    cv.put("groups_json", "[]")
                    cv.put("status", "DONE")
                    cv.put("error_detail", "نُقلت القروبات للتعويض التلقائي 5/5")
                    cv.put("done_at_ms", System.currentTimeMillis())
                } else {
                    cv.put("groups_json", remainingJson ?: "[]")
                }
                wdb.update("status_campaign_chunks", cv, "id = ?", arrayOf(chosenChunkId.toString()))
                wdb.setTransactionSuccessful()
                return chosenGroup
            }
            return null
        } finally {
            wdb.endTransaction()
        }
    }

    fun countWaGroups(accountProfile: String, onlyEnabled: Boolean = true): Int {
        val sql = if (onlyEnabled) {
            "SELECT COUNT(*) FROM wa_groups WHERE account_profile = ? AND enabled = 1"
        } else {
            "SELECT COUNT(*) FROM wa_groups WHERE account_profile = ?"
        }
        return readableDatabase.rawQuery(sql, arrayOf(accountProfile)).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    // ─── Phase 2: Status Campaigns & Resumable Chunks ───
    fun createStatusCampaign(
        accountProfile: String,
        mediaUri: String,
        mediaMime: String,
        caption: String,
        groups: List<String>,
        chunkSize: Int = 5,
        delayMinSec: Int = 10,
        delayMaxSec: Int = 20,
        waveSize: Int = 15
    ): Long {
        val wdb = writableDatabase
        wdb.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("account_profile", accountProfile)
                put("media_uri", mediaUri)
                put("media_mime", mediaMime)
                put("caption", caption)
                put("chunk_size", chunkSize.coerceIn(1, 5))
                put("delay_min_sec", delayMinSec.coerceIn(5, 120))
                put("delay_max_sec", delayMaxSec.coerceIn(delayMinSec.coerceIn(5, 120), 180))
                put("wave_size", waveSize.coerceIn(5, 40))
                put("status", "PAUSED")
                put("created_at_ms", System.currentTimeMillis())
            }
            val campaignId = wdb.insert("status_campaigns", null, cv)
            val step = chunkSize.coerceIn(1, 5)
            var idx = 0
            var i = 0
            while (i < groups.size) {
                val slice = groups.subList(i, minOf(i + step, groups.size))
                val arr = org.json.JSONArray()
                for (g in slice) arr.put(g)
                val ccv = ContentValues().apply {
                    put("campaign_id", campaignId)
                    put("chunk_index", idx)
                    put("groups_json", arr.toString())
                    put("status", "PENDING")
                }
                wdb.insert("status_campaign_chunks", null, ccv)
                idx++
                i += step
            }
            wdb.setTransactionSuccessful()
            return campaignId
        } finally {
            wdb.endTransaction()
        }
    }

    fun getCampaignById(campaignId: Long): StatusCampaign? {
        readableDatabase.rawQuery(
            "SELECT id, account_profile, media_uri, media_mime, caption, chunk_size, delay_min_sec, delay_max_sec, wave_size, status FROM status_campaigns WHERE id = ? LIMIT 1",
            arrayOf(campaignId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return StatusCampaign(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                    c.getString(4), c.getInt(5), c.getInt(6), c.getInt(7), c.getInt(8), c.getString(9)
                )
            }
        }
        return null
    }

    fun getLatestActiveCampaign(): StatusCampaign? {
        readableDatabase.rawQuery(
            "SELECT id, account_profile, media_uri, media_mime, caption, chunk_size, delay_min_sec, delay_max_sec, wave_size, status FROM status_campaigns WHERE status IN ('RUNNING', 'PAUSED') ORDER BY id DESC LIMIT 1",
            null
        ).use { c ->
            if (c.moveToFirst()) {
                return StatusCampaign(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                    c.getString(4), c.getInt(5), c.getInt(6), c.getInt(7), c.getInt(8), c.getString(9)
                )
            }
        }
        return null
    }

    fun getNextPendingChunk(campaignId: Long): StatusCampaignChunk? {
        readableDatabase.rawQuery(
            "SELECT id, campaign_id, chunk_index, groups_json, status, error_detail FROM status_campaign_chunks WHERE campaign_id = ? AND status = 'PENDING' ORDER BY chunk_index ASC LIMIT 1",
            arrayOf(campaignId.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                return StatusCampaignChunk(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3), c.getString(4), c.getString(5))
            }
        }
        return null
    }

    fun getCampaignProgress(campaignId: Long): Pair<Int, Int> {
        val total = readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM status_campaign_chunks WHERE campaign_id = ?",
            arrayOf(campaignId.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val done = readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM status_campaign_chunks WHERE campaign_id = ? AND status = 'DONE'",
            arrayOf(campaignId.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        return done to total
    }

    fun updateChunkStatus(chunkId: Long, status: String, errorDetail: String = "") {
        val cv = ContentValues().apply {
            put("status", status)
            put("error_detail", errorDetail.take(150))
            if (status == "DONE") put("done_at_ms", System.currentTimeMillis())
        }
        writableDatabase.update("status_campaign_chunks", cv, "id = ?", arrayOf(chunkId.toString()))
    }

    fun updateCampaignStatus(campaignId: Long, status: String) {
        val cv = ContentValues().apply { put("status", status) }
        writableDatabase.update("status_campaigns", cv, "id = ?", arrayOf(campaignId.toString()))
    }

    fun getLatestCampaignAnyStatus(): StatusCampaign? {
        readableDatabase.rawQuery(
            "SELECT id, account_profile, media_uri, media_mime, caption, chunk_size, delay_min_sec, delay_max_sec, wave_size, status FROM status_campaigns ORDER BY id DESC LIMIT 1",
            null
        ).use { c ->
            if (c.moveToFirst()) {
                return StatusCampaign(
                    c.getLong(0), c.getString(1), c.getString(2), c.getString(3),
                    c.getString(4), c.getInt(5), c.getInt(6), c.getInt(7), c.getInt(8), c.getString(9)
                )
            }
        }
        return null
    }

    fun countFailedChunks(campaignId: Long): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM status_campaign_chunks WHERE campaign_id = ? AND status = 'FAILED'",
            arrayOf(campaignId.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun resetFailedChunksToPending(campaignId: Long): Int {
        val cv = ContentValues().apply {
            put("status", "PENDING")
            put("error_detail", "")
        }
        val count = writableDatabase.update(
            "status_campaign_chunks",
            cv,
            "campaign_id = ? AND status = 'FAILED'",
            arrayOf(campaignId.toString())
        )
        if (count > 0) updateCampaignStatus(campaignId, "PAUSED")
        return count
    }

    // ─── Phase 2: VIP Direct-Send Whitelist (Origin.USER only!) ───
    fun addVipContact(displayNameRaw: String, phone: String = ""): Boolean {
        val clean = displayNameRaw.trim()
        val norm = TextNorm.key(clean)
        if (clean.isEmpty() || norm.isEmpty()) return false
        val cv = ContentValues().apply {
            put("display_name_raw", clean)
            put("name_norm", norm)
            put("phone", phone.trim())
            put("created_at_ms", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("vip_contacts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }

    fun removeVipContact(displayNameOrNorm: String): Int {
        val norm = TextNorm.key(displayNameOrNorm)
        return writableDatabase.delete("vip_contacts", "name_norm = ?", arrayOf(norm))
    }

    fun isVipTarget(target: String): Boolean {
        val norm = TextNorm.key(target)
        if (norm.isEmpty()) return false
        return readableDatabase.rawQuery(
            "SELECT 1 FROM vip_contacts WHERE name_norm = ? LIMIT 1",
            arrayOf(norm)
        ).use { it.moveToFirst() }
    }

    fun getAllVipContacts(): List<VipContact> {
        val out = ArrayList<VipContact>()
        readableDatabase.rawQuery(
            "SELECT id, display_name_raw, phone FROM vip_contacts ORDER BY display_name_raw ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(VipContact(c.getLong(0), c.getString(1), c.getString(2)))
            }
        }
        return out
    }

    // ─── Phase 2: JSON Playbooks (Exportable Profile) ───
    fun upsertPlaybook(name: String, triggerPhrase: String, stepsJson: String): Long {
        val cv = ContentValues().apply {
            put("name", name.trim())
            put("trigger_phrase", triggerPhrase.trim())
            put("trigger_norm", TextNorm.key(triggerPhrase))
            put("steps_json", stepsJson.trim())
            put("enabled", 1)
            put("created_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict("playbooks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllPlaybooks(): List<PlaybookItem> {
        val out = ArrayList<PlaybookItem>()
        readableDatabase.rawQuery(
            "SELECT id, name, trigger_phrase, steps_json, enabled FROM playbooks ORDER BY id DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(PlaybookItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1))
            }
        }
        return out
    }

    fun findPlaybookByTrigger(inputNorm: String): PlaybookItem? {
        readableDatabase.rawQuery(
            "SELECT id, name, trigger_phrase, steps_json, enabled FROM playbooks WHERE enabled = 1 AND trigger_norm = ? LIMIT 1",
            arrayOf(inputNorm)
        ).use { c ->
            if (c.moveToFirst()) {
                return PlaybookItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1)
            }
        }
        return null
    }

    // ─── Safe WAL Snapshot via VACUUM INTO ───
    fun vacuumSnapshotTo(destFile: File) {
        if (destFile.exists()) destFile.delete()
        val safePath = destFile.absolutePath.replace("'", "''")
        try {
            writableDatabase.execSQL("VACUUM INTO '$safePath'")
        } catch (_: Throwable) {
            runCatching { writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
            val src = File(writableDatabase.path)
            src.copyTo(destFile, overwrite = true)
        }
    }

    // ─── Persistent Chat History (survives Android process kill) ───
    private fun ensureChatHistoryTable(db: SQLiteDatabase) {
        if (chatHistoryEnsured) return
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS chat_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                text TEXT NOT NULL,
                ts INTEGER NOT NULL
            )
        """.trimIndent())
        chatHistoryEnsured = true
    }

    fun appendChatTurn(role: String, text: String) {
        val db = writableDatabase
        ensureChatHistoryTable(db)
        val cv = ContentValues().apply {
            put("role", role)
            put("text", text.take(1500))
            put("ts", System.currentTimeMillis())
        }
        db.insert("chat_history", null, cv)
        // Keep last 20 turns
        db.execSQL("DELETE FROM chat_history WHERE id NOT IN (SELECT id FROM chat_history ORDER BY id DESC LIMIT 20)")
    }

    fun getRecentChatTurns(limit: Int = 10): List<Pair<String, String>> {
        val db = writableDatabase
        ensureChatHistoryTable(db)
        val out = ArrayList<Pair<String, String>>()
        db.rawQuery(
            "SELECT role, text FROM (SELECT id, role, text FROM chat_history ORDER BY id DESC LIMIT ?) ORDER BY id ASC",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(c.getString(0) to c.getString(1))
            }
        }
        return out
    }

    fun clearChatHistory() {
        val db = writableDatabase
        ensureChatHistoryTable(db)
        db.delete("chat_history", null, null)
    }

    // ─── Diagnostics Crash Log ───
    private fun ensureCrashLogTable(db: SQLiteDatabase) {
        if (crashLogEnsured) return
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS crash_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                tag TEXT NOT NULL,
                message TEXT NOT NULL,
                ts INTEGER NOT NULL
            )
        """.trimIndent())
        crashLogEnsured = true
    }

    private fun scrubSecrets(raw: String): String {
        return raw
            .replace(Regex("AIza[0-9A-Za-z_\\-]{20,}"), "[REDACTED_KEY]")
            .replace(Regex("(?i)(bearer|token|api[_-]?key|password)\\s*[:=]\\s*\\S+"), "$1=[REDACTED]")
            .replace(Regex("\\+?\\d[\\d\\s\\-]{7,16}\\d"), "[PHONE]")
    }

    fun logCrash(tag: String, message: String) {
        try {
            val db = writableDatabase
            ensureCrashLogTable(db)
            val cv = ContentValues().apply {
                put("tag", tag.take(60))
                put("message", scrubSecrets(message).take(500))
                put("ts", System.currentTimeMillis())
            }
            db.insert("crash_log", null, cv)
            db.execSQL("DELETE FROM crash_log WHERE id NOT IN (SELECT id FROM crash_log ORDER BY id DESC LIMIT 50)")
        } catch (_: Throwable) {
        }
    }

    fun getRecentCrashes(limit: Int = 10): List<String> {
        val db = writableDatabase
        ensureCrashLogTable(db)
        val out = ArrayList<String>()
        db.rawQuery("SELECT tag, message, ts FROM crash_log ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                out.add("[${c.getString(0)}] ${c.getString(1)}")
            }
        }
        return out
    }

    fun clearCrashes() {
        val db = writableDatabase
        ensureCrashLogTable(db)
        db.delete("crash_log", null, null)
    }

    // ─── Auto-Pruning (60-day retention, daily gated + protects UNKNOWN/SUBMITTING campaigns) ───
    fun pruneMediaAnalysisCache(maxAgeDays: Int = 90): Int {
        return try {
            val db = writableDatabase
            ensureMediaAnalysisCacheTable(db)
            val cutoff = System.currentTimeMillis() - (maxAgeDays.toLong() * 24L * 3600L * 1000L)
            db.delete("media_analysis_cache", "updated_ms < ?", arrayOf(cutoff.toString()))
        } catch (_: Throwable) {
            0
        }
    }

    fun pruneOldDataIfDue(context: Context, daysToKeep: Int = 60) {
        val prefs = context.applicationContext.getSharedPreferences("jarvis_maint", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong("last_prune_ms", 0L)
        if (now - last < 24L * 3600L * 1000L) return
        pruneOldData(daysToKeep)
        prefs.edit().putLong("last_prune_ms", now).apply()
    }

    fun pruneOldData(daysToKeep: Int = 60) {
        try {
            val cutoff = System.currentTimeMillis() - (daysToKeep.toLong() * 24L * 3600L * 1000L)
            val db = writableDatabase
            val hasUnresolved = db.rawQuery(
                "SELECT COUNT(*) FROM status_campaign_chunks WHERE status IN ('SUBMITTING', 'UNKNOWN')",
                null
            ).use { c -> if (c.moveToFirst()) c.getInt(0) > 0 else false }

            db.delete("inbox_messages", "timestamp_ms < ? AND is_handled = 1", arrayOf(cutoff.toString()))
            if (!hasUnresolved) {
                db.delete("audit_log", "ts_ms < ?", arrayOf(cutoff.toString()))
                db.delete("trajectories", "ts_ms < ?", arrayOf(cutoff.toString()))
            }
            db.delete("chat_history", "ts < ?", arrayOf(cutoff.toString()))
            db.delete("crash_log", "ts < ?", arrayOf(cutoff.toString()))
            pruneMediaAnalysisCache(maxAgeDays = 90)
            pruneWaAutoReplyLogs(maxAgeDays = 30)
        } catch (_: Throwable) {
        }
    }

    // ─── Crash-Safe Chunk State Machine (CON-03) ───
    fun recoverSubmittingChunksAsUnknown(): Int {
        return try {
            val cv = ContentValues().apply {
                put("status", "UNKNOWN")
                put("error_detail", "توقف التطبيق أثناء ضغطة النشر — تحقق من حالتك قبل الاستئناف لتجنب التكرار")
            }
            writableDatabase.update("status_campaign_chunks", cv, "status = ?", arrayOf("SUBMITTING"))
        } catch (failure: Exception) {
            throw IllegalStateException("Unable to recover uncertain campaign submissions", failure)
        }
    }

    // ─── Main-Chat Gemini Tools: Groups & Inbox History Search ───
    fun listWaGroupsFiltered(profile: String? = null, query: String = "", limit: Int = 50): List<WaGroupItem> {
        val out = ArrayList<WaGroupItem>()
        val norm = TextNorm.key(query)
        val where = StringBuilder("1=1")
        val args = ArrayList<String>()
        if (!profile.isNullOrBlank() && profile != "ALL") {
            where.append(" AND account_profile = ?")
            args.add(profile.uppercase())
        }
        if (norm.isNotEmpty()) {
            where.append(" AND (group_name_norm LIKE ? ESCAPE '!' OR group_name LIKE ? ESCAPE '!')")
            args.add(LocalSearchPolicy.literalLike(norm))
            args.add(LocalSearchPolicy.literalLike(LocalSearchPolicy.query(query)))
        }
        args.add(limit.coerceIn(1, 150).toString())
        readableDatabase.rawQuery(
            "SELECT id, account_profile, group_name, enabled, last_mentioned_ms FROM wa_groups WHERE $where ORDER BY enabled DESC, group_name ASC LIMIT ?",
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(WaGroupItem(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getLong(4)))
            }
        }
        return out
    }

    fun searchInboxHistory(query: String = "", senderFilter: String = "", limit: Int = 20): List<InboxMessage> {
        if (limit <= 0) return emptyList()
        val out = ArrayList<InboxMessage>()
        val where = StringBuilder("1=1")
        val args = ArrayList<String>()
        if (senderFilter.isNotBlank()) {
            val sf = LocalSearchPolicy.query(senderFilter)
            val sfNorm = TextNorm.key(sf)
            if (sfNorm.isEmpty()) {
                // Literal punctuation is valid search text; never add a match-all normalized branch.
                where.append(" AND sender_raw LIKE ? ESCAPE '!'")
                args.add(LocalSearchPolicy.literalLike(sf))
            } else {
                where.append(" AND (sender_raw LIKE ? ESCAPE '!' OR sender_norm LIKE ? ESCAPE '!')")
                args.add(LocalSearchPolicy.literalLike(sf))
                args.add(LocalSearchPolicy.literalLike(sfNorm))
            }
        }
        if (query.isNotBlank()) {
            val q = LocalSearchPolicy.literalLike(LocalSearchPolicy.query(query))
            where.append(" AND (text LIKE ? ESCAPE '!' OR sender_raw LIKE ? ESCAPE '!')")
            args.add(q)
            args.add(q)
        }
        args.add(limit.coerceIn(1, 60).toString())
        readableDatabase.rawQuery(
            "SELECT id, user_handle, package_name, sender_raw, text, timestamp_ms, is_handled FROM inbox_messages WHERE $where ORDER BY timestamp_ms DESC LIMIT ?",
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                out.add(InboxMessage(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5), c.getInt(6) == 1))
            }
        }
        return out
    }

    // ─── SmartPhotoCleaner Media Analysis Cache (CMP-02) ───
    fun getCachedMediaAnalysis(uriStr: String, sizeBytes: Long, modifiedMs: Long): MediaCacheRow? {
        return try {
            val db = writableDatabase
            ensureMediaAnalysisCacheTable(db)
            db.rawQuery(
                "SELECT uri_str, size_bytes, modified_ms, sha256, dhash, blur_var, is_screenshot FROM media_analysis_cache WHERE uri_str = ? AND size_bytes = ? AND modified_ms = ? LIMIT 1",
                arrayOf(uriStr, sizeBytes.toString(), modifiedMs.toString())
            ).use { c ->
                if (c.moveToFirst()) {
                    MediaCacheRow(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3), c.getLong(4), c.getDouble(5), c.getInt(6) == 1)
                } else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun upsertMediaAnalysis(row: MediaCacheRow) {
        try {
            val db = writableDatabase
            ensureMediaAnalysisCacheTable(db)
            val cv = ContentValues().apply {
                put("uri_str", row.uriStr)
                put("size_bytes", row.sizeBytes)
                put("modified_ms", row.modifiedMs)
                put("sha256", row.sha256)
                put("dhash", row.dhash)
                put("blur_var", row.blurVar)
                put("is_screenshot", if (row.isScreenshot) 1 else 0)
                put("updated_ms", System.currentTimeMillis())
            }
            db.insertWithOnConflict("media_analysis_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } catch (_: Throwable) {
        }
    }

    fun loadAllMediaAnalysisCache(): Map<String, MediaCacheRow> {
        val out = HashMap<String, MediaCacheRow>()
        return try {
            val db = writableDatabase
            ensureMediaAnalysisCacheTable(db)
            db.rawQuery(
                "SELECT uri_str, size_bytes, modified_ms, sha256, dhash, blur_var, is_screenshot FROM media_analysis_cache",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val row = MediaCacheRow(
                        uriStr = c.getString(0),
                        sizeBytes = c.getLong(1),
                        modifiedMs = c.getLong(2),
                        sha256 = c.getString(3),
                        dhash = c.getLong(4),
                        blurVar = c.getDouble(5),
                        isScreenshot = c.getInt(6) == 1
                    )
                    out[row.uriStr] = row
                }
            }
            out
        } catch (_: Throwable) {
            out
        }
    }

    fun upsertMediaAnalysisBatch(rows: List<MediaCacheRow>) {
        if (rows.isEmpty()) return
        try {
            val db = writableDatabase
            ensureMediaAnalysisCacheTable(db)
            val now = System.currentTimeMillis()
            db.beginTransaction()
            try {
                for (row in rows) {
                    val cv = ContentValues().apply {
                        put("uri_str", row.uriStr)
                        put("size_bytes", row.sizeBytes)
                        put("modified_ms", row.modifiedMs)
                        put("sha256", row.sha256)
                        put("dhash", row.dhash)
                        put("blur_var", row.blurVar)
                        put("is_screenshot", if (row.isScreenshot) 1 else 0)
                        put("updated_ms", now)
                    }
                    db.insertWithOnConflict("media_analysis_cache", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } catch (_: Throwable) {
        }
    }

    // ─── Anti-Ban Daily Status Counter ───
    fun getTodayStatusSentCount(): Int {
        return try {
            val startOfDay = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
            }.timeInMillis
            readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM status_campaign_chunks WHERE status = 'DONE' AND done_at_ms >= ?",
                arrayOf(startOfDay.toString())
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        } catch (_: Throwable) {
            0
        }
    }

    // ─── v1.2.5: Battery Voltage Telemetry + MEM-01 Fast Search + MEM-03 Forget/Explain ───
    private fun ensureBatteryTelemetryTable(db: SQLiteDatabase) {
        if (batteryTelemetryEnsured) return
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS battery_telemetry (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                pct INTEGER NOT NULL,
                voltage_mv INTEGER NOT NULL,
                current_ma INTEGER NOT NULL,
                temp_c REAL NOT NULL,
                charging INTEGER NOT NULL,
                ts INTEGER NOT NULL
            )
        """.trimIndent())
        batteryTelemetryEnsured = true
    }

    fun recordBatteryTelemetry(pct: Int, voltageMv: Int, currentMa: Int, tempC: Float, charging: Boolean) {
        try {
            val db = writableDatabase
            ensureBatteryTelemetryTable(db)
            val cv = ContentValues().apply {
                put("pct", pct)
                put("voltage_mv", voltageMv)
                put("current_ma", currentMa)
                put("temp_c", tempC.toDouble())
                put("charging", if (charging) 1 else 0)
                put("ts", System.currentTimeMillis())
            }
            db.insert("battery_telemetry", null, cv)
            db.execSQL("DELETE FROM battery_telemetry WHERE id NOT IN (SELECT id FROM battery_telemetry ORDER BY id DESC LIMIT 120)")
        } catch (_: Throwable) {
        }
    }

    fun getBatteryTelemetrySummary(limit: Int = 8): List<String> {
        val out = ArrayList<String>()
        try {
            val db = writableDatabase
            ensureBatteryTelemetryTable(db)
            db.rawQuery(
                "SELECT pct, voltage_mv, current_ma, temp_c, charging, ts FROM battery_telemetry ORDER BY id DESC LIMIT ?",
                arrayOf(limit.toString())
            ).use { c ->
                val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                while (c.moveToNext()) {
                    val pct = c.getInt(0)
                    val mv = c.getInt(1)
                    val ma = c.getInt(2)
                    val temp = c.getDouble(3)
                    val ch = if (c.getInt(4) == 1) "⚡" else ""
                    val tStr = fmt.format(java.util.Date(c.getLong(5)))
                    val vStr = "%.2fV".format(java.util.Locale.US, mv / 1000.0)
                    out.add("$tStr • $pct%$ch • $vStr • ${ma}mA • ${"%.1f".format(java.util.Locale.US, temp)}°C")
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    fun searchMemoriesAndInbox(query: String, limit: Int = 12, includeEmptyMessage: Boolean = true): String {
        val clean = LocalSearchPolicy.query(query)
        val qNorm = TextNorm.key(clean)
        if (qNorm.isEmpty()) return if(includeEmptyMessage) "اكتب كلمة للبحث." else ""
        val boundedLimit = LocalSearchPolicy.limit(limit)
        if (boundedLimit == 0) return ""
        val lines = ArrayList<String>()
        try {
            (recallMemories(clean,boundedLimit).ifEmpty { searchMemories(clean,boundedLimit) }).forEach { item ->
                lines.add("🧠 [#${item.id} • ${item.tag} • ${item.origin}] ${java.util.Date(item.createdAtMs)}\n${item.content}")
            }
        } catch (_: Throwable) {
        }
        try {
            readableDatabase.rawQuery(
                "SELECT sender_raw, text FROM inbox_messages WHERE sender_norm LIKE ? ESCAPE '!' OR text LIKE ? ESCAPE '!' ORDER BY timestamp_ms DESC LIMIT ?",
                arrayOf(LocalSearchPolicy.literalLike(qNorm), LocalSearchPolicy.literalLike(clean), boundedLimit.toString())
            ).use { c ->
                while (c.moveToNext()) {
                    lines.add("💬 ${c.getString(0)}: ${c.getString(1).take(120)}")
                }
            }
        } catch (_: Throwable) {
        }
        return if (lines.isEmpty()) {
            if(includeEmptyMessage) "ما لقيت أي نتيجة مطابقة لـ «${query.trim()}» في الذاكرة أو الإشعارات." else ""
        } else {
            "نتائج البحث عن «${query.trim()}» (${lines.size}):\n" + lines.joinToString("\n")
        }
    }

    fun explainEntity(rawName: String): String {
        val key = TextNorm.key(rawName.trim())
        if (key.isEmpty()) return "حدد الاسم الذي تريد معرفة ما يحفظه جارفيس عنه."
        val parts = ArrayList<String>()
        try {
            readableDatabase.rawQuery(
                "SELECT c.display_name_raw, c.phone, a.alias_raw FROM aliases a JOIN contacts c ON c.id = a.contact_id WHERE a.alias_norm LIKE ? OR c.name_norm LIKE ?",
                arrayOf("%$key%", "%$key%")
            ).use { c ->
                while (c.moveToNext()) {
                    parts.add("👤 لقب: «${c.getString(2)}» → ${c.getString(0)} (${c.getString(1) ?: "بدون رقم داخلي"})")
                }
            }
        } catch (_: Throwable) {
        }
        try {
            readableDatabase.rawQuery(
                "SELECT content, tag, origin FROM memories WHERE content_norm LIKE ? ORDER BY created_at_ms DESC LIMIT 8",
                arrayOf("%$key%")
            ).use { c ->
                while (c.moveToNext()) {
                    parts.add("🧠 ذاكرة [${c.getString(1)} | مصدر: ${c.getString(2)}]: ${c.getString(0)}")
                }
            }
        } catch (_: Throwable) {
        }
        return if (parts.isEmpty()) {
            "لا أحفظ أي معلومات أو ألقاب عن «${rawName.trim()}»."
        } else {
            "ما أعرفه عن «${rawName.trim()}»:\n" + parts.joinToString("\n")
        }
    }

    fun forgetEntityByName(rawName: String): String {
        val key = TextNorm.key(rawName.trim())
        if (key.length < 2) return "اكتب اسماً أو كلمة واضحة (حرفان على الأقل) للحذف."
        var memDeleted = 0
        var aliasDeleted = 0
        try {
            val wdb = writableDatabase
            val idsToDelete = ArrayList<Long>()
            wdb.rawQuery(
                "SELECT id, content_norm FROM memories WHERE content_norm LIKE ?",
                arrayOf("%$key%")
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val contentNorm = c.getString(1).orEmpty()
                    if (containsWholeToken(contentNorm, key)) {
                        idsToDelete.add(id)
                    }
                }
            }
            if (idsToDelete.isNotEmpty()) {
                wdb.beginTransaction()
                try {
                    for (id in idsToDelete) {
                        memDeleted += wdb.delete("memories", "id = ?", arrayOf(id.toString()))
                    }
                    wdb.setTransactionSuccessful()
                } finally {
                    wdb.endTransaction()
                }
            }
        } catch (_: Throwable) {
        }
        try {
            aliasDeleted = writableDatabase.delete("aliases", "alias_norm = ?", arrayOf(key))
        } catch (_: Throwable) {
        }
        logAudit("USER", "FORGET_ENTITY", rawName.trim(), "LOCAL", "EXECUTE", "memories=$memDeleted, aliases=$aliasDeleted")
        return if (memDeleted == 0 && aliasDeleted == 0) {
            "ما وجدت ذكريات أو ألقاب مطابقة لـ «${rawName.trim()}»."
        } else {
            "تم نسيان «${rawName.trim()}» ✅ (حُذف: $memDeleted ذاكرة، $aliasDeleted لقب)."
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // v2.8.0 (DB_VERSION = 10) — WhatsApp Auto-Reply & Supplier Stock Relay
    // ═══════════════════════════════════════════════════════════════════════
    private fun ensureV10Schema(db: SQLiteDatabase) {
        // Also ensure wa_exclude_rules exists from schema creation/upgrade
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS wa_exclude_rules (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                keyword_raw TEXT NOT NULL,
                keyword_norm TEXT NOT NULL UNIQUE,
                created_at_ms INTEGER NOT NULL
            )
        """.trimIndent())

        // 1) wa_auto_reply_rules
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS wa_auto_reply_rules (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                account_profile TEXT NOT NULL DEFAULT 'ALL',
                package_filter TEXT NOT NULL DEFAULT 'ALL',
                trigger_type TEXT NOT NULL DEFAULT 'KEYWORD_TOKEN',
                pattern_raw TEXT NOT NULL DEFAULT '',
                pattern_norm TEXT NOT NULL DEFAULT '',
                reply_text TEXT NOT NULL,
                fallback_mode TEXT NOT NULL DEFAULT 'REMOTE_INPUT_ONLY',
                priority INTEGER NOT NULL DEFAULT 100,
                cooldown_sec INTEGER NOT NULL DEFAULT 60,
                daily_cap INTEGER NOT NULL DEFAULT 20,
                respect_quiet_hours INTEGER NOT NULL DEFAULT 1,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_wa_ar_rules_active ON wa_auto_reply_rules(enabled, trigger_type, priority DESC)")

        // 2) wa_auto_reply_logs
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS wa_auto_reply_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                rule_id INTEGER NOT NULL DEFAULT 0,
                account_profile TEXT NOT NULL DEFAULT 'PRIMARY',
                package_name TEXT NOT NULL DEFAULT '',
                sbn_key TEXT NOT NULL DEFAULT '',
                sender_raw TEXT NOT NULL DEFAULT '',
                sender_norm TEXT NOT NULL DEFAULT '',
                event_kind TEXT NOT NULL DEFAULT 'MESSAGE',
                incoming_text_preview TEXT NOT NULL DEFAULT '',
                reply_sent TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT '',
                detail TEXT NOT NULL DEFAULT '',
                created_at_ms INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_wa_ar_logs_cooldown ON wa_auto_reply_logs(sender_norm, rule_id, status, created_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_wa_ar_logs_daily ON wa_auto_reply_logs(status, created_at_ms DESC)")

        // 3) supplier_directory
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS supplier_directory (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                name_norm TEXT NOT NULL,
                phone TEXT NOT NULL DEFAULT '',
                phone_norm TEXT NOT NULL DEFAULT '',
                wa_account_profile TEXT NOT NULL DEFAULT 'PRIMARY',
                source TEXT NOT NULL DEFAULT 'MANUAL',
                notes TEXT NOT NULL DEFAULT '',
                active INTEGER NOT NULL DEFAULT 1,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_supplier_dir_active ON supplier_directory(active, name_norm)")

        // 4) stock_campaign_bindings
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS stock_campaign_bindings (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                campaign_name TEXT NOT NULL,
                keywords_raw TEXT NOT NULL,
                keywords_norm TEXT NOT NULL,
                primary_supplier_id INTEGER NOT NULL,
                backup_supplier_id INTEGER,
                customer_price_yer REAL,
                customer_price_usd REAL,
                currency TEXT NOT NULL DEFAULT 'YER',
                reply_template_available TEXT NOT NULL DEFAULT '',
                reply_template_hold TEXT NOT NULL DEFAULT '',
                auto_reply_mode TEXT NOT NULL DEFAULT 'CONFIRM',
                enabled INTEGER NOT NULL DEFAULT 1,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_stock_bindings_enabled ON stock_campaign_bindings(enabled, id DESC)")

        // 5) supplier_stock_checks
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS supplier_stock_checks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                binding_id INTEGER NOT NULL,
                customer_name TEXT NOT NULL,
                customer_norm TEXT NOT NULL,
                customer_sbn_key TEXT NOT NULL DEFAULT '',
                customer_profile TEXT NOT NULL DEFAULT 'PRIMARY',
                supplier_id INTEGER NOT NULL,
                supplier_name TEXT NOT NULL,
                supplier_norm TEXT NOT NULL,
                state TEXT NOT NULL,
                supplier_reply_raw TEXT NOT NULL DEFAULT '',
                extracted_qty INTEGER,
                extracted_wholesale_cost REAL,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL,
                expires_at_ms INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_stock_checks_supplier_state ON supplier_stock_checks(supplier_norm, state, updated_at_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_stock_checks_binding_state ON supplier_stock_checks(binding_id, state, updated_at_ms DESC)")
    }

    // ─── wa_auto_reply_rules CRUD ───
    fun upsertWaAutoReplyRule(rule: WaAutoReplyPolicy.AutoReplyRule): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("name", rule.name.trim())
            put("enabled", if (rule.enabled) 1 else 0)
            put("account_profile", rule.accountProfile.ifBlank { "ALL" })
            put("package_filter", rule.packageFilter.ifBlank { "ALL" })
            put("trigger_type", rule.triggerType.ifBlank { WaAutoReplyPolicy.TRIGGER_KEYWORD_TOKEN })
            put("pattern_raw", rule.patternRaw.trim())
            put("pattern_norm", WaAutoReplyPolicy.normalizeText(rule.patternRaw))
            put("reply_text", rule.replyText.trim())
            put("fallback_mode", rule.fallbackMode.ifBlank { "REMOTE_INPUT_ONLY" })
            put("priority", rule.priority)
            put("cooldown_sec", rule.cooldownSec.coerceAtLeast(15))
            put("daily_cap", rule.dailyCap.coerceAtLeast(1))
            put("respect_quiet_hours", if (rule.respectQuietHours) 1 else 0)
            put("updated_at_ms", now)
        }
        return if (rule.id > 0L) {
            writableDatabase.update("wa_auto_reply_rules", cv, "id = ?", arrayOf(rule.id.toString()))
            rule.id
        } else {
            cv.put("created_at_ms", now)
            writableDatabase.insert("wa_auto_reply_rules", null, cv)
        }
    }

    fun listWaAutoReplyRules(onlyEnabled: Boolean = false): List<WaAutoReplyPolicy.AutoReplyRule> {
        val out = ArrayList<WaAutoReplyPolicy.AutoReplyRule>()
        val where = if (onlyEnabled) "WHERE enabled = 1" else ""
        readableDatabase.rawQuery(
            """
            SELECT id, name, enabled, account_profile, package_filter, trigger_type,
                   pattern_raw, pattern_norm, reply_text, fallback_mode, priority,
                   cooldown_sec, daily_cap, respect_quiet_hours, created_at_ms, updated_at_ms
            FROM wa_auto_reply_rules $where
            ORDER BY priority DESC, id DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    WaAutoReplyPolicy.AutoReplyRule(
                        id = c.getLong(0),
                        name = c.getString(1).orEmpty(),
                        enabled = c.getInt(2) == 1,
                        accountProfile = c.getString(3).orEmpty(),
                        packageFilter = c.getString(4).orEmpty(),
                        triggerType = c.getString(5).orEmpty(),
                        patternRaw = c.getString(6).orEmpty(),
                        patternNorm = c.getString(7).orEmpty(),
                        replyText = c.getString(8).orEmpty(),
                        fallbackMode = c.getString(9).orEmpty(),
                        priority = c.getInt(10),
                        cooldownSec = c.getInt(11),
                        dailyCap = c.getInt(12),
                        respectQuietHours = c.getInt(13) == 1,
                        createdAtMs = c.getLong(14),
                        updatedAtMs = c.getLong(15)
                    )
                )
            }
        }
        return out
    }

    fun setWaAutoReplyRuleEnabled(id: Long, enabled: Boolean): Int {
        val cv = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update("wa_auto_reply_rules", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteWaAutoReplyRule(id: Long): Int =
        writableDatabase.delete("wa_auto_reply_rules", "id = ?", arrayOf(id.toString()))

    // ─── wa_auto_reply_logs CRUD & Rate Snapshot ───
    fun insertWaAutoReplyLog(
        ruleId: Long,
        accountProfile: String,
        packageName: String,
        sbnKey: String,
        senderRaw: String,
        eventKind: String,
        incomingTextPreview: String,
        replySent: String,
        status: String,
        detail: String = "",
        createdAtMs: Long = System.currentTimeMillis()
    ): Long {
        val cv = ContentValues().apply {
            put("rule_id", ruleId)
            put("account_profile", accountProfile)
            put("package_name", packageName)
            put("sbn_key", sbnKey)
            put("sender_raw", senderRaw)
            put("sender_norm", WaAutoReplyPolicy.normalizeText(senderRaw))
            put("event_kind", eventKind)
            put("incoming_text_preview", incomingTextPreview.take(180))
            put("reply_sent", replySent.take(500))
            put("status", status)
            put("detail", detail.take(240))
            put("created_at_ms", createdAtMs)
        }
        return writableDatabase.insert("wa_auto_reply_logs", null, cv)
    }

    fun getWaAutoReplyRateSnapshot(
        senderNorm: String,
        ruleId: Long,
        nowMs: Long = System.currentTimeMillis()
    ): WaAutoReplyPolicy.AutoReplyRateSnapshot {
        val db = readableDatabase
        val cutoff24h = nowMs - WaAutoReplyPolicy.ROLLING_24H_MS
        val cutoff10m = nowMs - WaAutoReplyPolicy.LOOP_BREAKER_WINDOW_MS

        var lastSenderMs = 0L
        var lastRuleSenderMs = 0L
        var sender10m = 0
        var sender24h = 0
        var rule24h = 0
        var global24h = 0

        if (senderNorm.isNotEmpty()) {
            db.rawQuery(
                "SELECT MAX(created_at_ms) FROM wa_auto_reply_logs WHERE sender_norm = ? AND status = 'SENT'",
                arrayOf(senderNorm)
            ).use { if (it.moveToFirst() && !it.isNull(0)) lastSenderMs = it.getLong(0) }

            if (ruleId > 0L) {
                db.rawQuery(
                    "SELECT MAX(created_at_ms) FROM wa_auto_reply_logs WHERE sender_norm = ? AND rule_id = ? AND status = 'SENT'",
                    arrayOf(senderNorm, ruleId.toString())
                ).use { if (it.moveToFirst() && !it.isNull(0)) lastRuleSenderMs = it.getLong(0) }
            }

            db.rawQuery(
                "SELECT COUNT(*) FROM wa_auto_reply_logs WHERE sender_norm = ? AND status = 'SENT' AND created_at_ms >= ?",
                arrayOf(senderNorm, cutoff10m.toString())
            ).use { if (it.moveToFirst()) sender10m = it.getInt(0) }

            db.rawQuery(
                "SELECT COUNT(*) FROM wa_auto_reply_logs WHERE sender_norm = ? AND status = 'SENT' AND created_at_ms >= ?",
                arrayOf(senderNorm, cutoff24h.toString())
            ).use { if (it.moveToFirst()) sender24h = it.getInt(0) }
        }

        if (ruleId > 0L) {
            db.rawQuery(
                "SELECT COUNT(*) FROM wa_auto_reply_logs WHERE rule_id = ? AND status = 'SENT' AND created_at_ms >= ?",
                arrayOf(ruleId.toString(), cutoff24h.toString())
            ).use { if (it.moveToFirst()) rule24h = it.getInt(0) }
        }

        db.rawQuery(
            "SELECT COUNT(*) FROM wa_auto_reply_logs WHERE status = 'SENT' AND created_at_ms >= ?",
            arrayOf(cutoff24h.toString())
        ).use { if (it.moveToFirst()) global24h = it.getInt(0) }

        return WaAutoReplyPolicy.AutoReplyRateSnapshot(
            lastReplyToSenderMs = lastSenderMs,
            lastReplyByRuleAndSenderMs = lastRuleSenderMs,
            repliesToSenderIn10m = sender10m,
            repliesToSenderIn24h = sender24h,
            repliesForRuleIn24h = rule24h,
            globalRepliesIn24h = global24h
        )
    }

    fun listRecentWaAutoReplyLogs(limit: Int = 30): List<WaAutoReplyLogRow> {
        val out = ArrayList<WaAutoReplyLogRow>()
        readableDatabase.rawQuery(
            """
            SELECT id, rule_id, account_profile, package_name, sbn_key, sender_raw, sender_norm,
                   event_kind, incoming_text_preview, reply_sent, status, detail, created_at_ms
            FROM wa_auto_reply_logs ORDER BY created_at_ms DESC LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    WaAutoReplyLogRow(
                        id = c.getLong(0),
                        ruleId = c.getLong(1),
                        accountProfile = c.getString(2).orEmpty(),
                        packageName = c.getString(3).orEmpty(),
                        sbnKey = c.getString(4).orEmpty(),
                        senderRaw = c.getString(5).orEmpty(),
                        senderNorm = c.getString(6).orEmpty(),
                        eventKind = c.getString(7).orEmpty(),
                        incomingTextPreview = c.getString(8).orEmpty(),
                        replySent = c.getString(9).orEmpty(),
                        status = c.getString(10).orEmpty(),
                        detail = c.getString(11).orEmpty(),
                        createdAtMs = c.getLong(12)
                    )
                )
            }
        }
        return out
    }

    fun countWaAutoRepliesToday(nowMs: Long = System.currentTimeMillis()): Int {
        val cutoff = nowMs - WaAutoReplyPolicy.ROLLING_24H_MS
        return readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM wa_auto_reply_logs WHERE status = 'SENT' AND created_at_ms >= ?",
            arrayOf(cutoff.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    }

    fun pruneWaAutoReplyLogs(maxAgeDays: Int = 30): Int {
        return try {
            val cutoff = System.currentTimeMillis() - (maxAgeDays.toLong() * 24L * 3600L * 1000L)
            writableDatabase.delete("wa_auto_reply_logs", "created_at_ms < ?", arrayOf(cutoff.toString()))
        } catch (_: Throwable) {
            0
        }
    }

    // ─── supplier_directory CRUD ───
    fun upsertSupplier(
        name: String,
        phone: String = "",
        waAccountProfile: String = "PRIMARY",
        source: String = "MANUAL",
        notes: String = "",
        active: Boolean = true,
        id: Long = 0L
    ): Long {
        val cleanName = name.trim()
        val nameNorm = WaAutoReplyPolicy.normalizeText(cleanName)
        val phoneNorm = WaAutoReplyPolicy.phoneSuffix9(phone)
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("name", cleanName)
            put("name_norm", nameNorm)
            put("phone", phone.trim())
            put("phone_norm", phoneNorm)
            put("wa_account_profile", waAccountProfile.ifBlank { "PRIMARY" })
            put("source", source.ifBlank { "MANUAL" })
            put("notes", notes.trim())
            put("active", if (active) 1 else 0)
            put("updated_at_ms", now)
        }
        if (id > 0L) {
            writableDatabase.update("supplier_directory", cv, "id = ?", arrayOf(id.toString()))
            return id
        }
        // Avoid duplicate rows for the same normalized name or phone
        val existingId = readableDatabase.rawQuery(
            if (phoneNorm.length >= 7) {
                "SELECT id FROM supplier_directory WHERE phone_norm = ? OR name_norm = ? LIMIT 1"
            } else {
                "SELECT id FROM supplier_directory WHERE name_norm = ? LIMIT 1"
            },
            if (phoneNorm.length >= 7) arrayOf(phoneNorm, nameNorm) else arrayOf(nameNorm)
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }

        return if (existingId > 0L) {
            writableDatabase.update("supplier_directory", cv, "id = ?", arrayOf(existingId.toString()))
            existingId
        } else {
            cv.put("created_at_ms", now)
            writableDatabase.insert("supplier_directory", null, cv)
        }
    }

    fun listSuppliers(onlyActive: Boolean = false): List<SupplierDirectoryRow> {
        val out = ArrayList<SupplierDirectoryRow>()
        val where = if (onlyActive) "WHERE active = 1" else ""
        readableDatabase.rawQuery(
            """
            SELECT id, name, name_norm, phone, phone_norm, wa_account_profile,
                   source, notes, active, created_at_ms, updated_at_ms
            FROM supplier_directory $where
            ORDER BY active DESC, name ASC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    SupplierDirectoryRow(
                        id = c.getLong(0),
                        name = c.getString(1).orEmpty(),
                        nameNorm = c.getString(2).orEmpty(),
                        phone = c.getString(3).orEmpty(),
                        phoneNorm = c.getString(4).orEmpty(),
                        waAccountProfile = c.getString(5).orEmpty(),
                        source = c.getString(6).orEmpty(),
                        notes = c.getString(7).orEmpty(),
                        active = c.getInt(8) == 1,
                        createdAtMs = c.getLong(9),
                        updatedAtMs = c.getLong(10)
                    )
                )
            }
        }
        return out
    }

    fun getSupplierById(id: Long): SupplierDirectoryRow? {
        readableDatabase.rawQuery(
            """
            SELECT id, name, name_norm, phone, phone_norm, wa_account_profile,
                   source, notes, active, created_at_ms, updated_at_ms
            FROM supplier_directory WHERE id = ? LIMIT 1
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            return SupplierDirectoryRow(
                id = c.getLong(0),
                name = c.getString(1).orEmpty(),
                nameNorm = c.getString(2).orEmpty(),
                phone = c.getString(3).orEmpty(),
                phoneNorm = c.getString(4).orEmpty(),
                waAccountProfile = c.getString(5).orEmpty(),
                source = c.getString(6).orEmpty(),
                notes = c.getString(7).orEmpty(),
                active = c.getInt(8) == 1,
                createdAtMs = c.getLong(9),
                updatedAtMs = c.getLong(10)
            )
        }
    }

    fun findSupplierBySender(senderRaw: String, phone: String = ""): SupplierDirectoryRow? {
        val sNorm = WaAutoReplyPolicy.normalizeText(senderRaw)
        val pNorm = WaAutoReplyPolicy.phoneSuffix9(phone.ifBlank { senderRaw })
        val all = listSuppliers(onlyActive = true)
        return all.firstOrNull { sup ->
            (pNorm.length >= 7 && sup.phoneNorm.length >= 7 && sup.phoneNorm == pNorm) ||
                (sNorm.isNotEmpty() && sup.nameNorm == sNorm) ||
                (sNorm.length >= 3 && sup.nameNorm.length >= 3 && (sNorm.contains(sup.nameNorm) || sup.nameNorm.contains(sNorm)))
        }
    }

    fun deleteSupplier(id: Long): Int =
        writableDatabase.delete("supplier_directory", "id = ?", arrayOf(id.toString()))

    // ─── stock_campaign_bindings CRUD ───
    fun upsertStockCampaignBinding(
        campaignName: String,
        keywordsRaw: String,
        primarySupplierId: Long,
        backupSupplierId: Long? = null,
        customerPriceYer: Double? = null,
        customerPriceUsd: Double? = null,
        currency: String = "YER",
        replyTemplateAvailable: String = "",
        replyTemplateHold: String = "",
        autoReplyMode: String = SupplierStockClassifier.MODE_CONFIRM,
        enabled: Boolean = true,
        id: Long = 0L
    ): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("campaign_name", campaignName.trim())
            put("keywords_raw", keywordsRaw.trim())
            put("keywords_norm", WaAutoReplyPolicy.normalizeText(keywordsRaw))
            put("primary_supplier_id", primarySupplierId)
            if (backupSupplierId != null && backupSupplierId > 0L) put("backup_supplier_id", backupSupplierId) else putNull("backup_supplier_id")
            if (customerPriceYer != null && customerPriceYer > 0.0) put("customer_price_yer", customerPriceYer) else putNull("customer_price_yer")
            if (customerPriceUsd != null && customerPriceUsd > 0.0) put("customer_price_usd", customerPriceUsd) else putNull("customer_price_usd")
            put("currency", currency.ifBlank { "YER" })
            put("reply_template_available", replyTemplateAvailable.trim())
            put("reply_template_hold", replyTemplateHold.trim())
            put("auto_reply_mode", autoReplyMode.ifBlank { SupplierStockClassifier.MODE_CONFIRM })
            put("enabled", if (enabled) 1 else 0)
            put("updated_at_ms", now)
        }
        return if (id > 0L) {
            writableDatabase.update("stock_campaign_bindings", cv, "id = ?", arrayOf(id.toString()))
            id
        } else {
            cv.put("created_at_ms", now)
            writableDatabase.insert("stock_campaign_bindings", null, cv)
        }
    }

    fun listStockCampaignBindings(onlyEnabled: Boolean = false): List<StockCampaignBindingRow> {
        val out = ArrayList<StockCampaignBindingRow>()
        val where = if (onlyEnabled) "WHERE enabled = 1" else ""
        readableDatabase.rawQuery(
            """
            SELECT id, campaign_name, keywords_raw, keywords_norm, primary_supplier_id,
                   backup_supplier_id, customer_price_yer, customer_price_usd, currency,
                   reply_template_available, reply_template_hold, auto_reply_mode,
                   enabled, created_at_ms, updated_at_ms
            FROM stock_campaign_bindings $where
            ORDER BY enabled DESC, id DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StockCampaignBindingRow(
                        id = c.getLong(0),
                        campaignName = c.getString(1).orEmpty(),
                        keywordsRaw = c.getString(2).orEmpty(),
                        keywordsNorm = c.getString(3).orEmpty(),
                        primarySupplierId = c.getLong(4),
                        backupSupplierId = if (c.isNull(5)) null else c.getLong(5),
                        customerPriceYer = if (c.isNull(6)) null else c.getDouble(6),
                        customerPriceUsd = if (c.isNull(7)) null else c.getDouble(7),
                        currency = c.getString(8).orEmpty(),
                        replyTemplateAvailable = c.getString(9).orEmpty(),
                        replyTemplateHold = c.getString(10).orEmpty(),
                        autoReplyMode = c.getString(11).orEmpty(),
                        enabled = c.getInt(12) == 1,
                        createdAtMs = c.getLong(13),
                        updatedAtMs = c.getLong(14)
                    )
                )
            }
        }
        return out
    }

    fun getStockCampaignBindingById(id: Long): StockCampaignBindingRow? =
        listStockCampaignBindings(onlyEnabled = false).firstOrNull { it.id == id }

    fun setStockCampaignBindingMode(id: Long, mode: String): Int {
        val cv = ContentValues().apply {
            put("auto_reply_mode", mode)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update("stock_campaign_bindings", cv, "id = ?", arrayOf(id.toString()))
    }

    fun deleteStockCampaignBinding(id: Long): Int =
        writableDatabase.delete("stock_campaign_bindings", "id = ?", arrayOf(id.toString()))

    // ─── supplier_stock_checks CRUD ───
    fun insertSupplierStockCheck(
        bindingId: Long,
        customerName: String,
        customerSbnKey: String,
        customerProfile: String,
        supplierId: Long,
        supplierName: String,
        state: String,
        expiresAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val cv = ContentValues().apply {
            put("binding_id", bindingId)
            put("customer_name", customerName.trim())
            put("customer_norm", WaAutoReplyPolicy.normalizeText(customerName))
            put("customer_sbn_key", customerSbnKey)
            put("customer_profile", customerProfile.ifBlank { "PRIMARY" })
            put("supplier_id", supplierId)
            put("supplier_name", supplierName.trim())
            put("supplier_norm", WaAutoReplyPolicy.normalizeText(supplierName))
            put("state", state)
            put("supplier_reply_raw", "")
            put("created_at_ms", nowMs)
            put("updated_at_ms", nowMs)
            put("expires_at_ms", expiresAtMs)
        }
        return writableDatabase.insert("supplier_stock_checks", null, cv)
    }

    fun updateSupplierStockCheck(
        id: Long,
        state: String,
        supplierId: Long? = null,
        supplierName: String? = null,
        supplierReplyRaw: String? = null,
        extractedQty: Int? = null,
        extractedWholesaleCost: Double? = null,
        expiresAtMs: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val cv = ContentValues().apply {
            put("state", state)
            put("updated_at_ms", nowMs)
            if (supplierId != null) put("supplier_id", supplierId)
            if (supplierName != null) {
                put("supplier_name", supplierName.trim())
                put("supplier_norm", WaAutoReplyPolicy.normalizeText(supplierName))
            }
            if (supplierReplyRaw != null) put("supplier_reply_raw", supplierReplyRaw.take(500))
            if (extractedQty != null) put("extracted_qty", extractedQty)
            if (extractedWholesaleCost != null) put("extracted_wholesale_cost", extractedWholesaleCost)
            if (expiresAtMs != null) put("expires_at_ms", expiresAtMs)
        }
        return writableDatabase.update("supplier_stock_checks", cv, "id = ?", arrayOf(id.toString()))
    }

    private fun readStockCheckCursor(c: android.database.Cursor): SupplierStockCheckRow =
        SupplierStockCheckRow(
            id = c.getLong(0),
            bindingId = c.getLong(1),
            customerName = c.getString(2).orEmpty(),
            customerNorm = c.getString(3).orEmpty(),
            customerSbnKey = c.getString(4).orEmpty(),
            customerProfile = c.getString(5).orEmpty(),
            supplierId = c.getLong(6),
            supplierName = c.getString(7).orEmpty(),
            supplierNorm = c.getString(8).orEmpty(),
            state = c.getString(9).orEmpty(),
            supplierReplyRaw = c.getString(10).orEmpty(),
            extractedQty = if (c.isNull(11)) null else c.getInt(11),
            extractedWholesaleCost = if (c.isNull(12)) null else c.getDouble(12),
            createdAtMs = c.getLong(13),
            updatedAtMs = c.getLong(14),
            expiresAtMs = c.getLong(15)
        )

    fun getSupplierStockCheckById(id: Long): SupplierStockCheckRow? {
        readableDatabase.rawQuery(
            """
            SELECT id, binding_id, customer_name, customer_norm, customer_sbn_key, customer_profile,
                   supplier_id, supplier_name, supplier_norm, state, supplier_reply_raw,
                   extracted_qty, extracted_wholesale_cost, created_at_ms, updated_at_ms, expires_at_ms
            FROM supplier_stock_checks WHERE id = ? LIMIT 1
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            return if (c.moveToFirst()) readStockCheckCursor(c) else null
        }
    }

    fun listSupplierStockChecks(limit: Int = 30, states: List<String>? = null): List<SupplierStockCheckRow> {
        val out = ArrayList<SupplierStockCheckRow>()
        val where = if (!states.isNullOrEmpty()) {
            "WHERE state IN (${states.joinToString(",") { "?" }})"
        } else ""
        val args = if (!states.isNullOrEmpty()) {
            (states + limit.toString()).toTypedArray()
        } else {
            arrayOf(limit.toString())
        }
        readableDatabase.rawQuery(
            """
            SELECT id, binding_id, customer_name, customer_norm, customer_sbn_key, customer_profile,
                   supplier_id, supplier_name, supplier_norm, state, supplier_reply_raw,
                   extracted_qty, extracted_wholesale_cost, created_at_ms, updated_at_ms, expires_at_ms
            FROM supplier_stock_checks $where
            ORDER BY updated_at_ms DESC LIMIT ?
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) out.add(readStockCheckCursor(c))
        }
        return out
    }

    fun listActiveChecksForSupplier(supplierId: Long): List<SupplierStockCheckRow> {
        val out = ArrayList<SupplierStockCheckRow>()
        readableDatabase.rawQuery(
            """
            SELECT id, binding_id, customer_name, customer_norm, customer_sbn_key, customer_profile,
                   supplier_id, supplier_name, supplier_norm, state, supplier_reply_raw,
                   extracted_qty, extracted_wholesale_cost, created_at_ms, updated_at_ms, expires_at_ms
            FROM supplier_stock_checks
            WHERE supplier_id = ? AND state IN ('PENDING_SUPPLIER', 'BACKUP_ASKED')
            ORDER BY created_at_ms ASC
            """.trimIndent(),
            arrayOf(supplierId.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(readStockCheckCursor(c))
        }
        return out
    }

    fun countActiveStockChecks(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM supplier_stock_checks WHERE state IN ('PENDING_SUPPLIER', 'QUEUED_LOCKED', 'BACKUP_ASKED', 'AWAITING_CONFIRM')",
        null
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun countSupplierAsksSince(supplierId: Long, sinceMs: Long): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM supplier_stock_checks WHERE supplier_id = ? AND created_at_ms >= ?",
        arrayOf(supplierId.toString(), sinceMs.toString())
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
}

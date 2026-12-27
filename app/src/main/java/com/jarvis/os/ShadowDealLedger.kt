package com.jarvis.os

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import jarvis.core.TextNorm
import java.util.Locale

enum class DealBrand { Y_SHOP, IMPORTO }

enum class DealStatus { OPEN, FOLLOW_UP, CLOSED, LOST }

data class ShadowDeal(
    val id: Long = 0L,
    val brand: DealBrand,
    val counterparty: String,
    val itemSummary: String,
    val amountYer: Long = 0L,
    val rawQuote: String = "",
    val status: DealStatus = DealStatus.OPEN,
    val followUpDueMs: Long = 0L,
    val createdAtMs: Long,
    val updatedAtMs: Long
) {
    val isClosed: Boolean get() = status == DealStatus.CLOSED || status == DealStatus.LOST
}

data class StaleDealAlert(
    val deal: ShadowDeal,
    val overdueMs: Long,
    val reason: String
)

data class DealIslandReminder(
    val title: String,
    val subtitle: String
)

/**
 * Local-first Shadow Deal Ledger & Unclosed Loops tracker for Y-SHOP & IMPORTO (v2.4.0).
 * Zero FTS5 (uses *_norm + LIKE for stock Android 15 SQLite compatibility).
 */
object ShadowDealLedger {
    const val TABLE_NAME = "shadow_deals"
    const val DEFAULT_OPEN_STALE_MS = 24L * 60L * 60L * 1000L       // 24h without follow-up
    const val DEFAULT_FOLLOW_UP_STALE_MS = 12L * 60L * 60L * 1000L  // 12h past due

    @Volatile private var tableEnsured = false

    fun createTableStatements(): List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS $TABLE_NAME (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            brand TEXT NOT NULL,
            counterparty TEXT NOT NULL,
            counterparty_norm TEXT NOT NULL,
            item_summary TEXT NOT NULL,
            item_norm TEXT NOT NULL,
            amount_yer INTEGER NOT NULL DEFAULT 0,
            raw_quote TEXT NOT NULL DEFAULT '',
            raw_quote_norm TEXT NOT NULL DEFAULT '',
            status TEXT NOT NULL DEFAULT 'OPEN',
            follow_up_due_ms INTEGER NOT NULL DEFAULT 0,
            created_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_shadow_deals_status_due ON $TABLE_NAME(status, follow_up_due_ms)",
        "CREATE INDEX IF NOT EXISTS idx_shadow_deals_brand_status ON $TABLE_NAME(brand, status)",
        "CREATE INDEX IF NOT EXISTS idx_shadow_deals_cp_norm ON $TABLE_NAME(counterparty_norm)",
        "CREATE INDEX IF NOT EXISTS idx_shadow_deals_item_norm ON $TABLE_NAME(item_norm)"
    )

    fun ensureTable(db: SQLiteDatabase) {
        if (tableEnsured) return
        synchronized(this) {
            if (tableEnsured) return
            for (sql in createTableStatements()) {
                db.execSQL(sql)
            }
            tableEnsured = true
        }
    }

    fun resetEnsureFlag() {
        tableEnsured = false
    }

    fun upsertDeal(jarvisDb: JarvisDb, deal: ShadowDeal): Long {
        val db = jarvisDb.writableDatabase
        ensureTable(db)
        val cv = ContentValues().apply {
            put("brand", deal.brand.name)
            put("counterparty", deal.counterparty.trim())
            put("counterparty_norm", TextNorm.key(deal.counterparty))
            put("item_summary", deal.itemSummary.trim())
            put("item_norm", TextNorm.key(deal.itemSummary))
            put("amount_yer", deal.amountYer.coerceAtLeast(0L))
            put("raw_quote", deal.rawQuote)
            put("raw_quote_norm", TextNorm.key(deal.rawQuote))
            put("status", deal.status.name)
            put("follow_up_due_ms", deal.followUpDueMs)
            put("created_at_ms", deal.createdAtMs)
            put("updated_at_ms", deal.updatedAtMs)
        }
        return if (deal.id > 0L) {
            db.update(TABLE_NAME, cv, "id = ?", arrayOf(deal.id.toString()))
            deal.id
        } else {
            db.insert(TABLE_NAME, null, cv)
        }
    }

    fun updateStatus(
        jarvisDb: JarvisDb,
        dealId: Long,
        status: DealStatus,
        followUpDueMs: Long? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val db = jarvisDb.writableDatabase
        ensureTable(db)
        val cv = ContentValues().apply {
            put("status", status.name)
            put("updated_at_ms", nowMs)
            if (followUpDueMs != null) put("follow_up_due_ms", followUpDueMs)
        }
        return db.update(TABLE_NAME, cv, "id = ?", arrayOf(dealId.toString()))
    }

    fun listDeals(
        jarvisDb: JarvisDb,
        brand: DealBrand? = null,
        statuses: Set<DealStatus>? = null,
        query: String = "",
        limit: Int = 50
    ): List<ShadowDeal> {
        val db = jarvisDb.readableDatabase
        val where = ArrayList<String>()
        val args = ArrayList<String>()

        if (brand != null) {
            where.add("brand = ?")
            args.add(brand.name)
        }
        if (!statuses.isNullOrEmpty()) {
            where.add("status IN (${statuses.joinToString(",") { "?" }})")
            statuses.forEach { args.add(it.name) }
        }
        val qNorm = TextNorm.key(query)
        if (qNorm.isNotEmpty()) {
            where.add("(counterparty_norm LIKE ? OR item_norm LIKE ? OR raw_quote_norm LIKE ?)")
            val like = "%$qNorm%"
            args.add(like); args.add(like); args.add(like)
        }

        val sql = buildString {
            append("SELECT id, brand, counterparty, item_summary, amount_yer, raw_quote, status, follow_up_due_ms, created_at_ms, updated_at_ms FROM ")
            append(TABLE_NAME)
            if (where.isNotEmpty()) append(" WHERE ").append(where.joinToString(" AND "))
            append(" ORDER BY updated_at_ms DESC LIMIT ?")
        }
        args.add(limit.coerceIn(1, 500).toString())

        val out = ArrayList<ShadowDeal>()
        db.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val b = runCatching { DealBrand.valueOf(c.getString(1)) }.getOrDefault(DealBrand.Y_SHOP)
                val s = runCatching { DealStatus.valueOf(c.getString(6)) }.getOrDefault(DealStatus.OPEN)
                out.add(
                    ShadowDeal(
                        id = c.getLong(0),
                        brand = b,
                        counterparty = c.getString(2).orEmpty(),
                        itemSummary = c.getString(3).orEmpty(),
                        amountYer = c.getLong(4),
                        rawQuote = c.getString(5).orEmpty(),
                        status = s,
                        followUpDueMs = c.getLong(7),
                        createdAtMs = c.getLong(8),
                        updatedAtMs = c.getLong(9)
                    )
                )
            }
        }
        return out
    }

    fun listOpenAndFollowUp(jarvisDb: JarvisDb, brand: DealBrand? = null, limit: Int = 100): List<ShadowDeal> =
        listDeals(
            jarvisDb = jarvisDb,
            brand = brand,
            statuses = setOf(DealStatus.OPEN, DealStatus.FOLLOW_UP),
            limit = limit
        )

    fun detectStaleLoops(
        deals: List<ShadowDeal>,
        nowMs: Long,
        openStaleThresholdMs: Long = DEFAULT_OPEN_STALE_MS,
        followUpGraceMs: Long = DEFAULT_FOLLOW_UP_STALE_MS
    ): List<StaleDealAlert> {
        val alerts = ArrayList<StaleDealAlert>()
        for (deal in deals) {
            if (deal.isClosed) continue
            val alert = when {
                deal.followUpDueMs > 0L && nowMs > deal.followUpDueMs -> {
                    StaleDealAlert(deal, nowMs - deal.followUpDueMs, "FOLLOW_UP_DUE_PASSED")
                }
                deal.status == DealStatus.OPEN && (nowMs - deal.updatedAtMs) >= openStaleThresholdMs -> {
                    StaleDealAlert(deal, (nowMs - deal.updatedAtMs) - openStaleThresholdMs, "OPEN_STALE")
                }
                deal.status == DealStatus.FOLLOW_UP && (nowMs - deal.updatedAtMs) >= followUpGraceMs -> {
                    StaleDealAlert(deal, (nowMs - deal.updatedAtMs) - followUpGraceMs, "FOLLOW_UP_IDLE")
                }
                else -> null
            }
            if (alert != null) alerts.add(alert)
        }
        return alerts.sortedByDescending { it.overdueMs }
    }

    fun formatDynamicIslandReminder(alerts: List<StaleDealAlert>): DealIslandReminder? {
        if (alerts.isEmpty()) return null
        val top = alerts.first()
        val d = top.deal
        val brandTag = if (d.brand == DealBrand.IMPORTO) "IMPORTO" else "Y-SHOP"
        val overdueHours = (top.overdueMs / (60L * 60L * 1000L)).coerceAtLeast(1L)
        val count = alerts.size
        val title = if (count == 1) "⏳ متابعة صفقة ($brandTag)" else "⏳ $count صفقات غير مغلقة"
        val cp = d.counterparty.ifBlank { "عميل/مورّد" }.take(24)
        val pricePart = if (d.amountYer > 0L) " • ${"%,d".format(Locale.US, d.amountYer)} ر.ي" else ""
        val subtitle = "$cp$pricePart • متأخر ${overdueHours}س"
        return DealIslandReminder(title = title, subtitle = subtitle)
    }
}

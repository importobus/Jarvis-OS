package com.jarvis.os

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class VaultEntityRecord(
    val id: String,
    val zone: VaultZone,
    val entityType: VaultEntityType,
    val name: String,
    val nameNorm: String,
    val notes: String,
    val updatedAtMs: Long
)

data class VaultStoredItem(
    val item: VaultItem,
    val entityId: String,
    val mediaUri: String,
    val mimeType: String,
    val sha256: String,
    val sizeBytes: Long,
    val createdAtMs: Long
)

data class VaultMigrationScanItem(
    val uri: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String
)

/**
 * Local-first SQLite repository & 0-token file/media utilities for Work Vault.
 * Uses JarvisDb writableDatabase/readableDatabase directly with idempotent CREATE TABLE IF NOT EXISTS.
 */
object WorkVaultRepository {
    private val mediaExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var schemaEnsured = false
    private val schemaLock = Any()

    fun resetEnsureFlag() {
        synchronized(schemaLock) { schemaEnsured = false }
    }

    private fun ensureTables(db: SQLiteDatabase) {
        if (schemaEnsured) return
        synchronized(schemaLock) {
            if (schemaEnsured) return
            ensureTablesLocked(db)
            schemaEnsured = true
        }
    }

    private fun ensureTablesLocked(db: SQLiteDatabase) {
        db.execSQL(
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
            """.trimIndent()
        )
        db.execSQL(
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
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_bundles (
                id TEXT PRIMARY KEY,
                entity_id TEXT NOT NULL,
                name TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_bundle_items (
                bundle_id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                PRIMARY KEY (bundle_id, item_id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS vault_entity_rules (
                id TEXT PRIMARY KEY,
                entity_id TEXT NOT NULL,
                rule_key TEXT NOT NULL,
                rule_value TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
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
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_vault_items_entity_status ON vault_items(entity_id, status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_vault_items_sha256 ON vault_items(sha256)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_vault_items_content_norm ON vault_items(content_norm)")
    }

    private fun seedDefaultsIfNeeded(db: SQLiteDatabase) {
        val now = System.currentTimeMillis()
        val count = db.rawQuery("SELECT COUNT(*) FROM vault_entities", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        if (count > 0) return

        val defaults = listOf(
            VaultEntityRecord(
                id = "ent_importo",
                zone = VaultZone.WORK,
                entityType = VaultEntityType.COMPANY,
                name = "IMPORTO",
                nameNorm = WorkVaultNormalizer.normalize("IMPORTO"),
                notes = "ملف شركة IMPORTO (قابل للتعديل)",
                updatedAtMs = now
            ),
            VaultEntityRecord(
                id = "ent_yshop",
                zone = VaultZone.WORK,
                entityType = VaultEntityType.COMPANY,
                name = "Y-SHOP",
                nameNorm = WorkVaultNormalizer.normalize("Y-SHOP"),
                notes = "ملف شركة Y-SHOP (قابل للتعديل)",
                updatedAtMs = now
            ),
            VaultEntityRecord(
                id = "ent_personal",
                zone = VaultZone.PERSONAL,
                entityType = VaultEntityType.PERSONAL,
                name = "شخصي",
                nameNorm = WorkVaultNormalizer.normalize("شخصي"),
                notes = "منطقة شخصية معزولة — لا ترسل للسحابة إلا بتأكيد صريح",
                updatedAtMs = now
            )
        )
        for (e in defaults) {
            val cv = ContentValues().apply {
                put("id", e.id)
                put("zone", e.zone.name)
                put("entity_type", e.entityType.name)
                put("name", e.name)
                put("name_norm", e.nameNorm)
                put("notes", e.notes)
                put("updated_at_ms", e.updatedAtMs)
            }
            db.insertWithOnConflict("vault_entities", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
        }
    }

    fun listEntities(context: Context, query: String = "", limit: Int? = null): List<VaultEntityRecord> {
        val db = JarvisDb.getInstance(context).writableDatabase
        ensureTables(db)
        seedDefaultsIfNeeded(db)
        val clean = LocalSearchPolicy.query(query)
        val normQ = WorkVaultNormalizer.normalize(clean)
        if (clean.isNotEmpty() && normQ.isEmpty()) return emptyList()
        val rows = ArrayList<VaultEntityRecord>()
        val sql = if (normQ.isEmpty()) {
            "SELECT id, zone, entity_type, name, name_norm, notes, updated_at_ms FROM vault_entities ORDER BY zone ASC, name ASC"
        } else {
            "SELECT id, zone, entity_type, name, name_norm, notes, updated_at_ms FROM vault_entities WHERE name_norm LIKE ? ESCAPE '!' OR notes LIKE ? ESCAPE '!' ORDER BY zone ASC, name ASC"
        }
        val args = if (normQ.isEmpty()) emptyArray<String>() else arrayOf(LocalSearchPolicy.literalLike(normQ), LocalSearchPolicy.literalLike(clean))
        val bounded = limit?.let { LocalSearchPolicy.limit(it) }
        db.rawQuery(if (bounded == null) sql else "$sql LIMIT ?", if (bounded == null) args else args + bounded.toString()).use { c ->
            while (c.moveToNext()) {
                val zone = runCatching { VaultZone.valueOf(c.getString(1)) }.getOrDefault(VaultZone.WORK)
                val type = runCatching { VaultEntityType.valueOf(c.getString(2)) }.getOrDefault(VaultEntityType.COMPANY)
                rows.add(
                    VaultEntityRecord(
                        id = c.getString(0),
                        zone = zone,
                        entityType = type,
                        name = c.getString(3),
                        nameNorm = c.getString(4),
                        notes = c.getString(5).orEmpty(),
                        updatedAtMs = c.getLong(6)
                    )
                )
            }
        }
        return rows
    }

    fun upsertEntity(
        context: Context,
        id: String = "ent_${UUID.randomUUID().toString().take(8)}",
        name: String,
        zone: VaultZone,
        entityType: VaultEntityType,
        notes: String = ""
    ): VaultEntityRecord {
        val db = JarvisDb.getInstance(context).writableDatabase
        ensureTables(db)
        val now = System.currentTimeMillis()
        val norm = WorkVaultNormalizer.normalize(name)
        val cv = ContentValues().apply {
            put("id", id)
            put("zone", zone.name)
            put("entity_type", entityType.name)
            put("name", name.trim())
            put("name_norm", norm)
            put("notes", notes.trim())
            put("updated_at_ms", now)
        }
        db.insertWithOnConflict("vault_entities", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return VaultEntityRecord(id, zone, entityType, name.trim(), norm, notes.trim(), now)
    }

    fun listItemsForEntity(
        context: Context,
        entityId: String,
        statusFilter: VaultRecordStatus? = null
    ): List<VaultStoredItem> {
        val db = JarvisDb.getInstance(context).writableDatabase
        ensureTables(db)
        val sql = if (statusFilter == null) {
            "SELECT id, entity_id, zone, entity_type, title, content, content_norm, status, media_uri, mime_type, sha256, size_bytes, tags_json, created_at_ms, updated_at_ms FROM vault_items WHERE entity_id = ? ORDER BY updated_at_ms DESC"
        } else {
            "SELECT id, entity_id, zone, entity_type, title, content, content_norm, status, media_uri, mime_type, sha256, size_bytes, tags_json, created_at_ms, updated_at_ms FROM vault_items WHERE entity_id = ? AND status = ? ORDER BY updated_at_ms DESC"
        }
        val args = if (statusFilter == null) arrayOf(entityId) else arrayOf(entityId, statusFilter.name)
        val out = ArrayList<VaultStoredItem>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val zone = runCatching { VaultZone.valueOf(c.getString(2)) }.getOrDefault(VaultZone.WORK)
                val type = runCatching { VaultEntityType.valueOf(c.getString(3)) }.getOrDefault(VaultEntityType.COMPANY)
                val status = runCatching { VaultRecordStatus.valueOf(c.getString(7)) }.getOrDefault(VaultRecordStatus.CURATED)
                val tagsJson = c.getString(12).orEmpty()
                val tags = parseTagsJson(tagsJson)
                val item = VaultItem(
                    id = c.getString(0),
                    zone = zone,
                    entityType = type,
                    title = c.getString(4),
                    content = c.getString(5),
                    status = status,
                    contentNorm = c.getString(6),
                    tags = tags,
                    updatedAtMs = c.getLong(14)
                )
                out.add(
                    VaultStoredItem(
                        item = item,
                        entityId = c.getString(1),
                        mediaUri = c.getString(8).orEmpty(),
                        mimeType = c.getString(9).orEmpty(),
                        sha256 = c.getString(10).orEmpty(),
                        sizeBytes = c.getLong(11),
                        createdAtMs = c.getLong(13)
                    )
                )
            }
        }
        return out
    }

    fun addItem(
        context: Context,
        entityId: String,
        zone: VaultZone,
        entityType: VaultEntityType,
        title: String,
        content: String,
        status: VaultRecordStatus = VaultRecordStatus.RAW,
        mediaUri: String = "",
        mimeType: String = "",
        sha256: String = "",
        sizeBytes: Long = 0L,
        tags: List<String> = emptyList()
    ): VaultStoredItem {
        val db = JarvisDb.getInstance(context).writableDatabase
        ensureTables(db)
        seedDefaultsIfNeeded(db)
        val now = System.currentTimeMillis()
        val id = "vi_${UUID.randomUUID().toString().take(10)}"
        val norm = WorkVaultNormalizer.normalize("$title $content")
        val tagsArr = JSONArray().apply { tags.forEach { put(it) } }.toString()
        val cv = ContentValues().apply {
            put("id", id)
            put("entity_id", entityId)
            put("zone", zone.name)
            put("entity_type", entityType.name)
            put("title", title.trim())
            put("content", content.trim())
            put("content_norm", norm)
            put("status", status.name)
            put("media_uri", mediaUri)
            put("mime_type", mimeType)
            put("sha256", sha256)
            put("size_bytes", sizeBytes)
            put("tags_json", tagsArr)
            put("created_at_ms", now)
            put("updated_at_ms", now)
        }
        db.insertWithOnConflict("vault_items", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return VaultStoredItem(
            item = VaultItem(
                id = id,
                zone = zone,
                entityType = entityType,
                title = title.trim(),
                content = content.trim(),
                status = status,
                contentNorm = norm,
                tags = tags,
                updatedAtMs = now
            ),
            entityId = entityId,
            mediaUri = mediaUri,
            mimeType = mimeType,
            sha256 = sha256,
            sizeBytes = sizeBytes,
            createdAtMs = now
        )
    }

    fun updateItemStatus(context: Context, itemId: String, newStatus: VaultRecordStatus) {
        val db = JarvisDb.getInstance(context).writableDatabase
        ensureTables(db)
        val cv = ContentValues().apply {
            put("status", newStatus.name)
            put("updated_at_ms", System.currentTimeMillis())
        }
        db.update("vault_items", cv, "id = ?", arrayOf(itemId))
    }

    fun logConsentAudit(
        context: Context,
        mode: AiConsentMode,
        zone: VaultZone,
        itemCount: Int,
        decision: ConsentDecision,
        detail: String = ""
    ) {
        val db = JarvisDb.getInstance(context).writableDatabase
        ensureTables(db)
        val cv = ContentValues().apply {
            put("ts_ms", System.currentTimeMillis())
            put("mode", mode.name)
            put("zone", zone.name)
            put("item_count", itemCount)
            put("decision", decision.name)
            put("detail", detail.take(240))
        }
        db.insert("ai_consent_audit", null, cv)
    }

    private fun parseTagsJson(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    // ---- 0-Token Local File Operations ----

    fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(8192)
            while (true) {
                val read = fis.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun isSafeFileName(name: String): Boolean {
        if (name.isBlank() || name == "." || name == "..") return false
        if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
        return name.none { ch -> ch.code < 0x20 || ch.code == 0x7F }
    }

    fun renameLocalFile(file: File, newName: String): File? {
        if (!file.exists()) return null
        val trimmed = newName.trim()
        if (!isSafeFileName(trimmed)) return null
        val parent = file.parentFile ?: return null
        val target = File(parent, trimmed)
        val okParent = runCatching {
            target.canonicalFile.parentFile == file.canonicalFile.parentFile
        }.getOrDefault(false)
        if (!okParent) return null
        return if (file.renameTo(target)) target else null
    }

    fun copyLocalFile(source: File, dest: File): Boolean {
        if (!source.exists()) return false
        return runCatching {
            dest.parentFile?.mkdirs()
            source.copyTo(dest, overwrite = true)
            true
        }.getOrDefault(false)
    }

    fun moveLocalFile(source: File, dest: File): Boolean {
        if (!source.exists()) return false
        dest.parentFile?.mkdirs()
        if (source.renameTo(dest)) return true
        return if (copyLocalFile(source, dest)) source.delete() else false
    }

    private fun decodeScaledBitmap(
        file: File,
        maxEdgePx: Int = 1600,
        preserveAlpha: Boolean = false
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null
        var sample = 1
        while ((rawW / sample) > maxEdgePx || (rawH / sample) > maxEdgePx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (preserveAlpha) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    fun convertImageFormat(
        source: File,
        dest: File,
        format: Bitmap.CompressFormat,
        quality: Int = 85
    ): Boolean {
        if (!source.exists()) return false
        var bmp: Bitmap? = null
        return try {
            bmp = decodeScaledBitmap(
                source,
                maxEdgePx = 2048,
                preserveAlpha = (format == Bitmap.CompressFormat.PNG)
            ) ?: return false
            dest.parentFile?.mkdirs()
            FileOutputStream(dest).use { out ->
                bmp.compress(format, quality.coerceIn(10, 100), out)
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            bmp?.recycle()
        }
    }

    fun imagesToPdf(images: List<File>, outPdf: File): Boolean {
        if (images.isEmpty()) return false
        val doc = PdfDocument()
        return try {
            var pageIdx = 1
            for (img in images) {
                if (!img.exists()) continue
                val bmp = decodeScaledBitmap(img, maxEdgePx = 1600, preserveAlpha = false) ?: continue
                try {
                    val info = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, pageIdx++).create()
                    val page = doc.startPage(info)
                    val canvas: Canvas = page.canvas
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(bmp, 0f, 0f, null)
                    doc.finishPage(page)
                } finally {
                    bmp.recycle()
                }
            }
            if (pageIdx == 1) return false
            outPdf.parentFile?.mkdirs()
            FileOutputStream(outPdf).use { doc.writeTo(it) }
            true
        } catch (_: Throwable) {
            false
        } finally {
            doc.close()
        }
    }

    fun bundleToZip(files: List<File>, outZip: File): Boolean {
        val valid = files.filter { it.exists() && it.isFile }
        if (valid.isEmpty()) return false
        return try {
            outZip.parentFile?.mkdirs()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outZip))).use { zos ->
                val buf = ByteArray(8192)
                for (f in valid) {
                    zos.putNextEntry(ZipEntry(f.name))
                    FileInputStream(f).use { fis ->
                        while (true) {
                            val r = fis.read(buf)
                            if (r <= 0) break
                            zos.write(buf, 0, r)
                        }
                    }
                    zos.closeEntry()
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun extractVideoThumbnailAsync(
        context: Context,
        uri: Uri,
        outFile: File,
        onDone: (Boolean) -> Unit
    ) {
        val appCtx = context.applicationContext
        mediaExecutor.execute {
            val ok = extractVideoThumbnail(appCtx, uri, outFile)
            onDone(ok)
        }
    }

    fun extractVideoThumbnail(context: Context, uri: Uri, outFile: File): Boolean {
        val retriever = MediaMetadataRetriever()
        var frame: Bitmap? = null
        return try {
            retriever.setDataSource(context, uri)
            frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    480,
                    480
                )
            } else {
                val raw = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (raw != null && (raw.width > 480 || raw.height > 480)) {
                    val ratio = minOf(480f / raw.width, 480f / raw.height)
                    val scaled = Bitmap.createScaledBitmap(
                        raw,
                        (raw.width * ratio).toInt().coerceAtLeast(1),
                        (raw.height * ratio).toInt().coerceAtLeast(1),
                        true
                    )
                    if (scaled != raw) raw.recycle()
                    scaled
                } else {
                    raw
                }
            }
            val bmp = frame ?: return false
            outFile.parentFile?.mkdirs()
            FileOutputStream(outFile).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            frame?.recycle()
            runCatching { retriever.release() }
        }
    }
}

/**
 * 100% local migration scanner — ZERO Gemini calls.
 * Indexes URIs, sizes, mime types, and SHA-256 hashes only.
 */
object VaultMigrationScanner {
    fun scanDirectory(dir: File): List<VaultMigrationScanItem> {
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        val out = ArrayList<VaultMigrationScanItem>()
        dir.walkTopDown().maxDepth(4).filter { it.isFile }.forEach { f ->
            val sha = runCatching { WorkVaultRepository.computeSha256(f) }.getOrDefault("")
            val mime = guessMime(f.name)
            out.add(
                VaultMigrationScanItem(
                    uri = f.toURI().toString(),
                    name = f.name,
                    mimeType = mime,
                    sizeBytes = f.length(),
                    sha256 = sha
                )
            )
        }
        return out
    }

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "mp4", "mkv", "mov" -> "video/mp4"
            "pdf" -> "application/pdf"
            "ogg", "opus" -> "audio/ogg"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            else -> "application/octet-stream"
        }
    }
}

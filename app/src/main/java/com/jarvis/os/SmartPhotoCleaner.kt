package com.jarvis.os

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import java.security.MessageDigest
import java.util.Locale

data class PhotoCandidate(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val relativePath: String,
    val detail: String = ""
)

data class PhotoScanResult(
    val scannedCount: Int,
    val duplicateUris: List<Uri>,
    val duplicateBytes: Long,
    val screenshotUris: List<Uri>,
    val screenshotBytes: Long,
    val blurryUris: List<Uri>,
    val blurryBytes: Long,
    val duplicateItems: List<PhotoCandidate> = emptyList(),
    val screenshotItems: List<PhotoCandidate> = emptyList(),
    val blurryItems: List<PhotoCandidate> = emptyList(),
    val partialAccessWarning: Boolean = false
) {
    fun formatSummary(): String {
        val dupMb = duplicateBytes / (1024.0 * 1024.0)
        val scrMb = screenshotBytes / (1024.0 * 1024.0)
        val blrMb = blurryBytes / (1024.0 * 1024.0)
        return buildString {
            append("نتائج فحص الاستوديو (تم فحص $scannedCount صورة):\n")
            append("• صور مكررة تماماً: ${duplicateUris.size} (${"%.1f".format(Locale.US, dupMb)} MB)\n")
            append("• لقطات شاشة: ${screenshotUris.size} (${"%.1f".format(Locale.US, scrMb)} MB)\n")
            append("• صور مهزوزة/ضبابية: ${blurryUris.size} (${"%.1f".format(Locale.US, blrMb)} MB)\n")
            if (partialAccessWarning) {
                append("⚠️ تنبيه: إذن الصور مضبوط على «صور محددة فقط» — من إعدادات التطبيق اختر «السماح بالكل» لرؤية كامل الاستوديو.\n")
            }
            append("اضغط أي فئة أدناه لمعاينة الصور واختيار ما تريد نقله لسلة المحذوفات.")
        }
    }
}

object SmartPhotoCleaner {
    private const val MAX_SCAN_IMAGES = 2500
    private const val BLUR_VARIANCE_THRESHOLD = 32.0
    private const val CACHE_BATCH_SIZE = 50

    private data class ScannedPhoto(
        val id: Long,
        val uri: Uri,
        val uriStr: String,
        val name: String,
        val size: Long,
        val relPath: String,
        val modMs: Long,
        val isScreenshot: Boolean
    )

    @Volatile var lastScan: PhotoScanResult? = null
        private set

    fun scanGallery(context: Context): PhotoScanResult {
        val cr = context.contentResolver
        val db = JarvisDb.getInstance(context)
        val hasFullImages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED
        } else true
        val partialWarning = !hasFullImages

        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATE_MODIFIED
        )

        // 0) Bulk pre-load media_analysis_cache in a single SQLite query
        val cacheMap = db.loadAllMediaAnalysisCache()
        val pendingCacheWrites = ArrayList<MediaCacheRow>(CACHE_BATCH_SIZE)
        fun queueCacheWrite(row: MediaCacheRow) {
            pendingCacheWrites.add(row)
            if (pendingCacheWrites.size >= CACHE_BATCH_SIZE) {
                db.upsertMediaAnalysisBatch(pendingCacheWrites)
                pendingCacheWrites.clear()
            }
        }

        // First pass: collect lightweight metadata & count byte-size occurrences
        val photos = ArrayList<ScannedPhoto>(512)
        val sizeCounts = HashMap<Long, Int>(512)

        cr.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val pathIdx = c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            val modIdx = c.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)

            while (c.moveToNext() && photos.size < MAX_SCAN_IMAGES) {
                val id = c.getLong(idIdx)
                val name = c.getString(nameIdx).orEmpty()
                val size = c.getLong(sizeIdx).coerceAtLeast(0L)
                val relPath = if (pathIdx >= 0) c.getString(pathIdx).orEmpty() else ""
                val modMs = if (modIdx >= 0) c.getLong(modIdx) * 1000L else 0L
                val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                val isScreenshot = name.lowercase(Locale.ROOT).contains("screenshot") ||
                    relPath.lowercase(Locale.ROOT).contains("screenshot")
                photos.add(ScannedPhoto(id, uri, uri.toString(), name, size, relPath, modMs, isScreenshot))
                if (size in 1_024L..20_000_000L) {
                    sizeCounts[size] = (sizeCounts[size] ?: 0) + 1
                }
            }
        }

        val seenHashes = HashMap<String, String>()
        val dHashBuckets = HashMap<Int, ArrayList<Pair<Long, String>>>()
        val dupUris = ArrayList<Uri>()
        val dupItems = ArrayList<PhotoCandidate>()
        var dupBytes = 0L
        val scrUris = ArrayList<Uri>()
        val scrItems = ArrayList<PhotoCandidate>()
        var scrBytes = 0L
        val blrUris = ArrayList<Uri>()
        val blrItems = ArrayList<PhotoCandidate>()
        var blrBytes = 0L
        val scanned = photos.size

        for (idx in photos.indices) {
            val photo = photos[idx]
            val orderNum = idx + 1
            if (photo.isScreenshot) {
                scrUris.add(photo.uri)
                scrItems.add(PhotoCandidate(photo.uri, photo.name, photo.size, photo.relPath, "لقطة شاشة"))
                scrBytes += photo.size
            }

            val rawCached = cacheMap[photo.uriStr]
            val cached = if (rawCached != null && rawCached.sizeBytes == photo.size && rawCached.modifiedMs == photo.modMs) {
                rawCached
            } else null

            var hash: String? = cached?.sha256?.ifEmpty { null }
            var dh: Long? = if (cached != null && cached.dhash != 0L) cached.dhash else null
            var variance: Double? = if (cached != null && cached.blurVar >= 0.0) cached.blurVar else null
            var needsSave = false

            // 1) Exact duplicate detection via SHA-256 — ONLY hash files sharing the exact same byte size!
            val hasSizeCollision = (sizeCounts[photo.size] ?: 0) > 1
            if (photo.size in 1_024L..20_000_000L && hasSizeCollision) {
                if (hash == null) {
                    hash = hashUriQuick(context, photo.uri)
                    if (hash != null) needsSave = true
                }
                if (hash != null) {
                    val existingName = seenHashes[hash]
                    if (existingName != null) {
                        dupUris.add(photo.uri)
                        dupItems.add(
                            PhotoCandidate(
                                uri = photo.uri,
                                displayName = photo.name,
                                sizeBytes = photo.size,
                                relativePath = photo.relPath,
                                detail = "نسخة مكررة تماماً (الأصل سيبقى محفوظاً: $existingName)"
                            )
                        )
                        dupBytes += photo.size
                        if (needsSave) queueCacheWrite(MediaCacheRow(photo.uriStr, photo.size, photo.modMs, hash, dh ?: 0L, variance ?: -1.0, photo.isScreenshot))
                        continue
                    } else {
                        seenHashes[hash] = photo.name.ifBlank { "#${photo.id}" }
                    }
                }
            }

            // 1b & 2) Single thumbnail decode for both dHash (up to 1200) and Laplacian sharpness (up to 800)
            val needDHash = !photo.isScreenshot && orderNum <= 1200 && dh == null
            val needBlur = !photo.isScreenshot && orderNum <= 800 && variance == null
            if (needDHash || needBlur) {
                val thumb = loadThumbnail(context, photo.uri, 96)
                if (thumb != null) {
                    try {
                        if (needDHash) {
                            dh = computeDHash64FromBitmap(thumb)
                            if (dh != null) needsSave = true
                        }
                        if (needBlur) {
                            variance = estimateSharpnessVarianceFromBitmap(thumb)
                            if (variance != null) needsSave = true
                        }
                    } finally {
                        thumb.recycle()
                    }
                }
            }

            // 4×16-bit multi-index buckets for full Hamming <= 6 recall (pigeonhole principle)
            if (!photo.isScreenshot && orderNum <= 1200 && dh != null) {
                val k0 = (((dh ushr 48) and 0xFFFFL).toInt()) or (0 shl 16)
                val k1 = (((dh ushr 32) and 0xFFFFL).toInt()) or (1 shl 16)
                val k2 = (((dh ushr 16) and 0xFFFFL).toInt()) or (2 shl 16)
                val k3 = ((dh and 0xFFFFL).toInt()) or (3 shl 16)
                val candidateSet = LinkedHashSet<Pair<Long, String>>()
                dHashBuckets[k0]?.let { candidateSet.addAll(it) }
                dHashBuckets[k1]?.let { candidateSet.addAll(it) }
                dHashBuckets[k2]?.let { candidateSet.addAll(it) }
                dHashBuckets[k3]?.let { candidateSet.addAll(it) }
                val match = candidateSet.firstOrNull { hammingDistance64(it.first, dh) <= 6 }
                if (match != null) {
                    dupUris.add(photo.uri)
                    dupItems.add(
                        PhotoCandidate(
                            uri = photo.uri,
                            displayName = photo.name,
                            sizeBytes = photo.size,
                            relativePath = photo.relPath,
                            detail = "صورة متشابهة بصرياً (dHash — الأصل سيبقى محفوظاً: ${match.second})"
                        )
                    )
                    dupBytes += photo.size
                    if (needsSave) queueCacheWrite(MediaCacheRow(photo.uriStr, photo.size, photo.modMs, hash.orEmpty(), dh, variance ?: -1.0, photo.isScreenshot))
                    continue
                } else {
                    val entry = dh to photo.name.ifBlank { "#${photo.id}" }
                    dHashBuckets.getOrPut(k0) { ArrayList() }.add(entry)
                    dHashBuckets.getOrPut(k1) { ArrayList() }.add(entry)
                    dHashBuckets.getOrPut(k2) { ArrayList() }.add(entry)
                    dHashBuckets.getOrPut(k3) { ArrayList() }.add(entry)
                }
            }

            if (!photo.isScreenshot && orderNum <= 800 && variance != null && variance < BLUR_VARIANCE_THRESHOLD) {
                blrUris.add(photo.uri)
                blrItems.add(
                    PhotoCandidate(
                        uri = photo.uri,
                        displayName = photo.name,
                        sizeBytes = photo.size,
                        relativePath = photo.relPath,
                        detail = "صورة مهزوزة/ضبابية (حدة: ${"%.1f".format(Locale.US, variance)})"
                    )
                )
                blrBytes += photo.size
            }

            if (needsSave) {
                queueCacheWrite(MediaCacheRow(photo.uriStr, photo.size, photo.modMs, hash.orEmpty(), dh ?: 0L, variance ?: -1.0, photo.isScreenshot))
            }
        }

        if (pendingCacheWrites.isNotEmpty()) {
            db.upsertMediaAnalysisBatch(pendingCacheWrites)
            pendingCacheWrites.clear()
        }

        val res = PhotoScanResult(
            scannedCount = scanned,
            duplicateUris = dupUris,
            duplicateBytes = dupBytes,
            screenshotUris = scrUris,
            screenshotBytes = scrBytes,
            blurryUris = blrUris,
            blurryBytes = blrBytes,
            duplicateItems = dupItems,
            screenshotItems = scrItems,
            blurryItems = blrItems,
            partialAccessWarning = partialWarning
        )
        lastScan = res
        db.logAudit(
            "USER", "PHOTO_SCAN", "gallery", "READ", "EXECUTE",
            "scanned=$scanned,dup=${dupUris.size},scr=${scrUris.size},blur=${blrUris.size}"
        )
        return res
    }

    const val MAX_TRASH_BATCH = 100

    fun buildTrashIntentSender(context: Context, uris: List<Uri>) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uris.isNotEmpty()) {
            MediaStore.createTrashRequest(context.contentResolver, uris.take(MAX_TRASH_BATCH), true).intentSender
        } else null

    fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1024L * 1024L -> "${"%.1f".format(Locale.US, bytes / (1024.0 * 1024.0))} MB"
            bytes >= 1024L -> "${bytes / 1024L} KB"
            else -> "$bytes B"
        }
    }

    fun loadThumbnail(context: Context, uri: Uri, sizePx: Int = 220): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return context.contentResolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
            } catch (_: Throwable) {
            }
        }
        return loadPreviewBitmap(context, uri, sizePx)
    }

    fun loadPreviewBitmap(context: Context, uri: Uri, maxDim: Int = 1080): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return null
            var sample = 1
            while ((w / sample) > maxDim || (h / sample) > maxDim) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hashUriQuick(context: Context, uri: Uri): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            context.contentResolver.openInputStream(uri)?.use { ins ->
                val buf = ByteArray(16 * 1024)
                var read: Int
                while (ins.read(buf).also { read = it } > 0) {
                    md.update(buf, 0, read)
                }
            } ?: return null
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun estimateSharpnessVarianceFromBitmap(bmp: Bitmap): Double? {
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w < 16 || h < 16) return null
            val gray = DoubleArray(w * h)
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                gray[i] = 0.299 * r + 0.587 * g + 0.114 * b
            }
            var sum = 0.0
            var sumSq = 0.0
            var count = 0
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    val lap = -4.0 * gray[idx] + gray[idx - 1] + gray[idx + 1] + gray[idx - w] + gray[idx + w]
                    sum += lap
                    sumSq += lap * lap
                    count++
                }
            }
            if (count == 0) return null
            val mean = sum / count
            (sumSq / count) - (mean * mean)
        } catch (_: Throwable) {
            null
        }
    }

    private fun computeDHash64FromBitmap(raw: Bitmap): Long? {
        var scaled: Bitmap? = null
        return try {
            scaled = Bitmap.createScaledBitmap(raw, 9, 8, true)
            var hash = 0L
            var bit = 0
            for (y in 0 until 8) {
                for (x in 0 until 8) {
                    val p1 = scaled.getPixel(x, y)
                    val p2 = scaled.getPixel(x + 1, y)
                    val g1 = ((p1 shr 16) and 0xFF) * 30 + ((p1 shr 8) and 0xFF) * 59 + (p1 and 0xFF) * 11
                    val g2 = ((p2 shr 16) and 0xFF) * 30 + ((p2 shr 8) and 0xFF) * 59 + (p2 and 0xFF) * 11
                    if (g1 > g2) {
                        hash = hash or (1L shl bit)
                    }
                    bit++
                }
            }
            hash
        } catch (_: Throwable) {
            null
        } finally {
            if (scaled != null && scaled != raw) scaled.recycle()
        }
    }

    private fun hammingDistance64(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}

package com.jarvis.os

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class VoiceCommandSpec(
    val count: Int = 1,
    val offset: Int = 0,
    val senderFilter: String? = null
)

object VoiceNoteAnalyzer {
    private const val PREFS = "jarvis_voice_prefs"
    private const val KEY_TWIN_TREE = "twin_tree_uri"
    const val MAX_AUDIO_BYTES = 8 * 1024 * 1024 // 8 MB (~15+ min .opus)

    private val audioExts = setOf("opus", "ogg", "m4a", "mp3", "aac", "wav", "amr", "3gp")
    private val durationRx = Regex("\\b[0-5]?\\d:[0-5]\\d\\b")
    private val timeFmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm", Locale.US) }

    private data class CandidateAudio(
        val name: String,
        val lastModifiedMs: Long,
        val sizeBytes: Long,
        val sourceLabel: String,
        val file: File? = null,
        val uri: Uri? = null
    )

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    fun saveTwinTreeUri(context: Context, uri: Uri) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TWIN_TREE, uri.toString())
            .apply()
    }

    fun getTwinTreeUri(context: Context): Uri? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TWIN_TREE, null)
            ?.trim()
            .orEmpty()
        return if (raw.isNotEmpty()) Uri.parse(raw) else null
    }

    fun parseVoiceAnalyzeCommand(rawInput: String): VoiceCommandSpec? {
        val norm = PhoneContactsHelper.normalizeForCmd(rawInput)
        val hasVoiceWord = norm.contains("تسجيل صوتي") ||
            norm.contains("التسجيل الصوتي") ||
            norm.contains("اخر تسجيل") ||
            norm.contains("التسجيل السابق") ||
            norm.contains("الصوت السابق") ||
            norm.contains("تسجيل قبل الاخير") ||
            norm.contains("اخر صوتي") ||
            norm.contains("صوتيه") ||
            norm.contains("فويس") ||
            norm.contains("voice note") ||
            norm.contains("last voice")
        if (!hasVoiceWord) return null
        if (norm.startsWith("من ارسل") || norm.startsWith("مين ارسل") || norm.startsWith("من بعث")) return null

        var count = 1
        var offset = 0
        when {
            norm.contains("السابق") || norm.contains("قبل الاخير") || norm.contains("اللي قبله") || norm.contains("ثاني اخر") -> {
                offset = 1
            }
            norm.contains("تسجيلين") || norm.contains("صوتيتين") -> count = 2
            else -> {
                Regex("(?:اخر|حلل|فرغ)\\s*(\\d+)\\s*(?:تسجيل|تسجيلات|صوتي|صوتيات)").find(norm)?.let { m ->
                    count = (m.groupValues[1].toIntOrNull() ?: 1).coerceIn(1, 3)
                }
            }
        }

        var senderFilter: String? = null
        val fromIdx = norm.indexOf(" من ")
        if (fromIdx >= 0) {
            val tail = norm.substring(fromIdx + 4)
                .replace("حلل التسجيل", "")
                .replace("حلله", "")
                .replace("فرغه", "")
                .trim()
            if (tail.length >= 2) senderFilter = tail
        }
        return VoiceCommandSpec(count = count, offset = offset, senderFilter = senderFilter)
    }

    fun guessMimeType(name: String, fallbackMime: String? = null): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "opus", "ogg" -> "audio/ogg"
            "m4a", "mp4" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "amr" -> "audio/amr"
            "aac" -> "audio/aac"
            "3gp" -> "audio/3gpp"
            else -> if (!fallbackMime.isNullOrBlank() && fallbackMime.startsWith("audio/")) fallbackMime else "audio/ogg"
        }
    }

    fun analyzeSharedAudioUri(context: Context, uri: Uri, mimeHint: String? = null): CommandResponse {
        return try {
            val bytes = readBytesLimited(context, uri)
                ?: return CommandResponse("تعذّر قراءة ملف الصوت المشارَك (أو حجمه يتجاوز 8 MB).")
            if (bytes.isEmpty()) return CommandResponse("ملف التسجيل المشارَك فارغ.")
            val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "voice_note.opus"
            val mime = guessMimeType(displayName, mimeHint ?: context.contentResolver.getType(uri))
            val prompt = "هذا تسجيل صوتي تمت مشاركته من واتساب أو الهاتف. " +
                "1) فرّغه حرفياً بالعربية (مع فهم اللهجة اليمنية بدقة). " +
                "2) أعطِ ملخصاً سريعاً في سطر أو سطرين. " +
                "3) اذكر المطلوب من المستخدم أو أي موعد/رقم مهم إن وُجد."
            val res = GeminiClient.analyzeAudio(context, bytes, mime, prompt)
            val fullText = "🎙️ تحليل التسجيل المشارَك ($displayName):\n\n${res.message}"
            GeminiClient.recordExternalTurn("تحليل تسجيل صوتي مشارَك ($displayName)", fullText)
            runCatching { JarvisDb.getInstance(context).logAudit("USER", "ANALYZE_SHARED_VOICE", displayName, "READ", "EXECUTE", "bytes=${bytes.size}") }
            CommandResponse(fullText)
        } catch (t: Throwable) {
            CommandResponse("فشل تحليل التسجيل المشارَك: ${t.message}")
        }
    }

    fun analyzeLatestVoiceNotes(context: Context, spec: VoiceCommandSpec): CommandResponse {
        val candidates = ArrayList<CandidateAudio>()

        val localAccess = hasAllFilesAccess()
        var localScanFailed = false
        if (localAccess) {
            runCatching { scanLocalWhatsAppVoiceDirs() }
                .onSuccess { candidates.addAll(it) }
                .onFailure { localScanFailed = true }
        }

        val twinTree = getTwinTreeUri(context)
        val twinReadable = twinTree != null && runCatching {
            context.contentResolver.persistedUriPermissions.any { it.uri == twinTree && it.isReadPermission }
        }.getOrDefault(false)
        if (twinTree != null && twinReadable) {
            candidates.addAll(scanSafTreeAudio(context, twinTree))
        }

        if (candidates.isEmpty()) {
            val guidance = buildString {
                append("لم أجد ملفات تسجيلات صوتية متاحة للقراءة التلقائية.\n")
                if (!localAccess || localScanFailed) {
                    append("• للواتساب الأساسي والعادي: اضغط «📂 إذن الملفات (أساسي)» في تبويب الواتساب.\n")
                }
                if (!twinReadable) {
                    append("• لواتساب المنسوخ (Twin): جرّب «🔗 ربط مجلد Twin»، أو اضغط مطوّلاً على التسجيل في واتساب ← مشاركة ← JARVIS OS (بديل عند تعذر الوصول للمجلد).")
                } else {
                    append("• تأكد أن التنزيل التلقائي للصوتيات مفعّل في واتساب، أو شارك التسجيل مباشرة إلى JARVIS OS.")
                }
            }
            return CommandResponse(guidance)
        }

        val sorted = candidates.distinctBy { it.file?.let { f -> runCatching { f.canonicalPath }.getOrDefault(f.absolutePath) } ?: it.uri.toString() }
            .sortedByDescending { it.lastModifiedMs }
        val chosen = if (!spec.senderFilter.isNullOrBlank()) {
            val matched = matchBySenderNotification(context, sorted, spec.senderFilter)
            if (matched != null) {
                listOf(matched)
            } else {
                return CommandResponse(
                    "لم أجد تسجيلاً صوتياً مطابقاً للمرسل «${spec.senderFilter}» في الإشعارات الحديثة.\n" +
                        "(تأكد من وصول إشعار الرسالة الصوتية أو قل «حلل آخر تسجيل صوتي» بدون تحديد اسم)."
                )
            }
        } else {
            sorted.drop(spec.offset.coerceAtLeast(0)).take(spec.count.coerceIn(1, 3))
        }

        if (chosen.isEmpty()) {
            return CommandResponse("لا يوجد تسجيل أقدم متاح في المجلدات الممسوحة حالياً.")
        }

        val outputs = ArrayList<String>()
        for ((idx, item) in chosen.withIndex()) {
            val bytes = try {
                when {
                    item.file != null -> {
                        if (item.file.length() > MAX_AUDIO_BYTES) null else item.file.inputStream().use { readStreamLimited(it) }
                    }
                    item.uri != null -> readBytesLimited(context, item.uri)
                    else -> null
                }
            } catch (_: Throwable) {
                null
            }
            if (bytes == null || bytes.isEmpty()) {
                outputs.add("• [${item.sourceLabel}] ${item.name}: تعذّرت القراءة أو الحجم أكبر من 8 MB.")
                continue
            }

            val probableSender = guessProbableSender(context, item.lastModifiedMs)
            val senderTag = if (probableSender != null) " • المرسل المرجّح: $probableSender" else " • المرسل غير محدد في الإشعارات"
            val timeTag = (timeFmt.get()?.format(Date(item.lastModifiedMs)).orEmpty())
            val mime = guessMimeType(item.name)
            val prompt = "هذا تسجيل صوتي من واتساب (${item.sourceLabel} الساعة $timeTag$senderTag). " +
                "1) فرّغه حرفياً بالعربية (مع مراعاة اللهجة اليمنية بدقة). " +
                "2) لخّصه في سطر أو سطرين. " +
                "3) حدد المطلوب من المستخدم إن وجد."
            val res = GeminiClient.analyzeAudio(context, bytes, mime, prompt)
            runCatching { JarvisDb.getInstance(context).logAudit("USER", "ANALYZE_VOICE_AUTO", item.sourceLabel, "READ", "EXECUTE", "${item.name} (${bytes.size}B)") }
            val labelIdx = spec.offset.coerceAtLeast(0).toLong() + idx + 1
            val header = "🎙️ تسجيل #$labelIdx [${item.sourceLabel} | $timeTag$senderTag]:"
            outputs.add("$header\n${res.message}")
        }

        val finalMsg = outputs.joinToString("\n\n")
        GeminiClient.recordExternalTurn("تحليل تسجيل صوتي (الترتيب #${spec.offset.coerceAtLeast(0).toLong() + 1})", finalMsg)
        return CommandResponse(finalMsg)
    }

    private fun scanLocalWhatsAppVoiceDirs(): List<CandidateAudio> {
        val extRoot = Environment.getExternalStorageDirectory() ?: return emptyList()
        val roots = listOf(
            File(extRoot, "Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes") to "واتساب أعمال أساسي",
            File(extRoot, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes") to "واتساب عادي",
            File(extRoot, "WhatsApp Business/Media/WhatsApp Business Voice Notes") to "واتساب أعمال (مسار قديم)",
            File(extRoot, "WhatsApp/Media/WhatsApp Voice Notes") to "واتساب عادي (مسار قديم)"
        )

        val out = ArrayList<CandidateAudio>()
        for ((dir, label) in roots) {
            if (!dir.exists() || !dir.isDirectory) continue
            val subDirs = dir.listFiles()
                ?.filter { it.isDirectory && !it.name.equals("Sent", ignoreCase = true) }
                ?.sortedByDescending { it.lastModified() }
                ?.take(3)
                .orEmpty()

            val searchDirs = ArrayList<File>()
            searchDirs.addAll(subDirs)
            searchDirs.add(dir)

            for (d in searchDirs) {
                val files = d.listFiles() ?: continue
                for (f in files) {
                    if (!f.isFile || f.length() <= 100L) continue
                    val ext = f.extension.lowercase(Locale.ROOT)
                    if (ext in audioExts) {
                        out.add(CandidateAudio(f.name, f.lastModified(), f.length(), label, file = f))
                    }
                }
            }
        }
        return out
    }

    private fun scanSafTreeAudio(context: Context, treeUri: Uri): List<CandidateAudio> {
        val out = ArrayList<CandidateAudio>()
        try {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val subFolders = ArrayList<Pair<String, Long>>()

            querySafChildren(context, treeUri, rootDocId) { docId, name, mime, lastMod, size ->
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!name.equals("Sent", ignoreCase = true)) {
                        subFolders.add(docId to lastMod)
                    }
                } else if (isAudioNameOrMime(name, mime) && (size < 0L || size > 100L)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(CandidateAudio(name, lastMod, size, "Twin (SAF)", uri = docUri))
                }
            }

            for ((folderId, _) in subFolders.sortedByDescending { it.second }.take(3)) {
                querySafChildren(context, treeUri, folderId) { docId, name, mime, lastMod, size ->
                    if (mime != DocumentsContract.Document.MIME_TYPE_DIR && isAudioNameOrMime(name, mime) && (size < 0L || size > 100L)) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        out.add(CandidateAudio(name, lastMod, size, "Twin (SAF)", uri = docUri))
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun querySafChildren(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        onRow: (docId: String, name: String, mime: String, lastMod: Long, size: Long) -> Unit
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )
        context.contentResolver.query(childrenUri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1).orEmpty()
                val mime = c.getString(2).orEmpty()
                val mod = if (!c.isNull(3)) c.getLong(3) else 0L
                val size = if (!c.isNull(4)) c.getLong(4) else -1L
                onRow(id, name, mime, mod, size)
            }
        }
    }

    private fun isAudioNameOrMime(name: String, mime: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in audioExts || mime.startsWith("audio/") || mime == "application/ogg"
    }

    private fun looksLikeVoiceNotificationText(rawText: String): Boolean {
        val low = PhoneContactsHelper.normalizeForCmd(rawText)
        return low.contains("صوت") || low.contains("voice") || low.contains("audio") ||
            low.contains("🎤") || durationRx.containsMatchIn(rawText)
    }

    private fun matchBySenderNotification(
        context: Context,
        sortedAudio: List<CandidateAudio>,
        senderFilter: String
    ): CandidateAudio? {
        val msgs = JarvisDb.getInstance(context).getUnhandledInbox(senderFilter, limit = 30)
        val voiceMsg = msgs.firstOrNull { looksLikeVoiceNotificationText(it.text) } ?: msgs.firstOrNull() ?: return null

        return sortedAudio
            .minByOrNull { kotlin.math.abs(it.lastModifiedMs - voiceMsg.timestampMs) }
            ?.takeIf { kotlin.math.abs(it.lastModifiedMs - voiceMsg.timestampMs) <= 180_000L }
    }

    private fun guessProbableSender(context: Context, fileModMs: Long): String? {
        val msgs = JarvisDb.getInstance(context).getUnhandledInbox(null, limit = 40)
        val best = msgs
            .filter { looksLikeVoiceNotificationText(it.text) }
            .minByOrNull { kotlin.math.abs(it.timestampMs - fileModMs) }
            ?: return null
        return if (kotlin.math.abs(best.timestampMs - fileModMs) <= 90_000L) best.senderRaw else null
    }

    private fun readBytesLimited(context: Context, uri: Uri): ByteArray? {
        return context.contentResolver.openInputStream(uri)?.use { readStreamLimited(it) }
    }

    private fun readStreamLimited(ins: java.io.InputStream): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            var read: Int
            while (ins.read(buf).also { read = it } > 0) {
                total += read
                if (total > MAX_AUDIO_BYTES) return null
                out.write(buf, 0, read)
            }
            return out.toByteArray()
    }
}

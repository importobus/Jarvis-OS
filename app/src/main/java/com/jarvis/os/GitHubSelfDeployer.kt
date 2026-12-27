package com.jarvis.os

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class SelfDeployResult(
    val ok: Boolean,
    val message: String,
    val apkFile: File? = null
)

/**
 * One-Tap GitHub Self-Deployer for JARVIS OS.
 * - Pre-Flight Gate: validates flat-root ZIP (settings.gradle.kts, build.gradle.kts, AndroidManifest.xml),
 *   blocks Zip Slip, and blocks leaked API keys before uploading a single byte.
 * - Atomic Git Tree API commit: removes old root jarvis-*.zip and adds the new ZIP in ONE commit
 *   so GitHub Actions runs cleanly once.
 * - Polls the exact head_sha Actions run, downloads the APK artifact safely (stripping Authorization
 *   on Azure Blob redirect), verifies packageName + versionCode + signing certificate SHA-256,
 *   and opens Android's 1-tap Update installer.
 */
object GitHubSelfDeployer {
    private const val MAX_ZIP_BYTES = 15 * 1024 * 1024
    private const val API_BASE = "https://api.github.com"

    fun resolveDisplayName(context: Context, uri: Uri): String {
        var name = "jarvis-update.zip"
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val v = c.getString(0)?.trim().orEmpty()
                    if (v.isNotEmpty()) name = v
                }
            }
        } catch (_: Throwable) {
        }
        val safe = name.replace(Regex("[^A-Za-z0-9._\\-]"), "_")
        return if (safe.lowercase().endsWith(".zip") && safe.lowercase().startsWith("jarvis-")) {
            safe
        } else {
            "jarvis-${System.currentTimeMillis()}.zip"
        }
    }

    fun readAndValidateZip(context: Context, uri: Uri): Pair<ByteArray?, String> {
        val bytes = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                var total = 0
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    total += r
                    if (total > MAX_ZIP_BYTES) {
                        return null to "حجم الملف أكبر من 15 MB — غير مسموح بالرفع."
                    }
                    out.write(buf, 0, r)
                }
                out.toByteArray()
            } ?: return null to "تعذر قراءة ملف الـ ZIP المختار."
        } catch (t: Throwable) {
            return null to "فشل قراءة الملف: ${t.message}"
        }

        if (bytes.size < 100 || bytes[0].toInt() != 0x50 || bytes[1].toInt() != 0x4B) {
            return null to "الملف المختار ليس أرشيف ZIP صالحاً."
        }

        val entryNames = HashSet<String>()
        val secretRx = Regex("AIza[0-9A-Za-z_\\-]{25,}")
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val rawName = entry.name ?: ""
                    if (rawName.contains("..") || rawName.startsWith("/") || rawName.startsWith("\\")) {
                        return null to "حماية أمنية: مسار غير آمن داخل الأرشيف ($rawName)."
                    }
                    val n = rawName.replace('\\', '/')
                    entryNames.add(n)
                    if (!entry.isDirectory && (n.endsWith(".kt") || n.endsWith(".kts") || n.endsWith(".xml") || n.endsWith(".properties"))) {
                        val content = zis.readBytes().toString(Charsets.UTF_8)
                        if (secretRx.containsMatchIn(content)) {
                            return null to "حماية أمنية: تم رصد مفتاح API مسرّب داخل $n — تم إلغاء الرفع."
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        } catch (t: Throwable) {
            return null to "الأرشيف تالف ولا يمكن فك ضغطه: ${t.message}"
        }

        val required = listOf(
            "settings.gradle.kts",
            "build.gradle.kts",
            "app/build.gradle.kts",
            "app/src/main/AndroidManifest.xml"
        )
        val missing = required.filter { it !in entryNames }
        if (missing.isNotEmpty()) {
            return null to "فشل فحص Pre-Flight: الملفات التالية غير موجودة في الجذر المسطّح للـ ZIP:\n${missing.joinToString("، ")}\n(تأكد أن الـ ZIP ليس بداخل مجلد فرعي)."
        }

        return bytes to "نجح فحص Pre-Flight ✅ (${bytes.size / 1024} KB • ${entryNames.size} ملف بجذر مسطّح)"
    }

    fun testConnectionDryRun(context: Context): Pair<Boolean, String> {
        val token = SecureVault.getGithubToken(context)
            ?: return false to "أضف مفتاح GitHub (Fine-Grained PAT) أولاً."
        val repo = SecureVault.getGithubRepo(context)
        return try {
            val (code, body) = ghJsonRequest("GET", "$API_BASE/repos/$repo", token)
            if (code !in 200..299) {
                return false to "تعذر الوصول للمستودع $repo (كود $code${extractGhError(body)}). تأكد من صلاحية المفتاح."
            }
            val repoJson = JSONObject(body)
            val branch = repoJson.optString("default_branch", "main")
            val (c2, b2) = ghJsonRequest("GET", "$API_BASE/repos/$repo/contents?ref=$branch", token)
            val existingZips = ArrayList<String>()
            if (c2 in 200..299) {
                val arr = JSONArray(b2)
                for (i in 0 until arr.length()) {
                    val name = arr.optJSONObject(i)?.optString("name", "").orEmpty()
                    if (name.lowercase().startsWith("jarvis-") && name.lowercase().endsWith(".zip")) {
                        existingZips.add(name)
                    }
                }
            }
            val zipNote = if (existingZips.isEmpty()) "لا يوجد ملف jarvis-*.zip حالياً" else existingZips.joinToString("، ")
            true to "الاتصال سليم ✅\nالمستودع: $repo (الفرع: $branch)\nملفات ZIP الحالية بالجذر: $zipNote"
        } catch (t: Throwable) {
            false to "فشل الفحص: ${t.javaClass.simpleName} (${t.message})"
        }
    }

    fun deployZipAndBuild(
        context: Context,
        zipUri: Uri,
        onProgress: (String) -> Unit
    ): SelfDeployResult {
        val token = SecureVault.getGithubToken(context)
            ?: return SelfDeployResult(false, "أضف مفتاح GitHub (Fine-Grained PAT) أولاً في تبويب النظام.")
        val repo = SecureVault.getGithubRepo(context)
        if (repo.equals("importobus/Jarvis-OS", ignoreCase = true)) {
            return SelfDeployResult(false, "هذا المستودع انتقل إلى المصدر المفكوك. استخدم تنزيل إصدار الفرع الموقّع؛ رفع ZIP القديم لن يبني المصدر الحالي.")
        }
        val zipName = resolveDisplayName(context, zipUri)

        onProgress("1/5 جاري فحص ملف $zipName محلياً (Pre-Flight)...")
        val (zipBytes, preflightMsg) = readAndValidateZip(context, zipUri)
        if (zipBytes == null) {
            return SelfDeployResult(false, preflightMsg)
        }

        return try {
            onProgress("2/5 جاري قراءة حالة المستودع $repo...")
            val (repoCode, repoBody) = ghJsonRequest("GET", "$API_BASE/repos/$repo", token)
            if (repoCode !in 200..299) {
                return SelfDeployResult(false, "تعذر فتح المستودع ($repoCode).")
            }
            val branch = JSONObject(repoBody).optString("default_branch", "main")

            val (refCode, refBody) = ghJsonRequest("GET", "$API_BASE/repos/$repo/git/ref/heads/$branch", token)
            if (refCode !in 200..299) {
                return SelfDeployResult(false, "تعذر قراءة الفرع $branch ($refCode).")
            }
            val headSha = JSONObject(refBody).optJSONObject("object")?.optString("sha", "").orEmpty()
            if (headSha.isBlank()) return SelfDeployResult(false, "رد غير متوقع من GitHub عند قراءة head SHA.")

            val (commitCode, commitBody) = ghJsonRequest("GET", "$API_BASE/repos/$repo/git/commits/$headSha", token)
            if (commitCode !in 200..299) {
                return SelfDeployResult(false, "تعذر قراءة آخر Commit ($commitCode).")
            }
            val baseTreeSha = JSONObject(commitBody).optJSONObject("tree")?.optString("sha", "").orEmpty()
            if (baseTreeSha.isBlank()) return SelfDeployResult(false, "رد غير متوقع من GitHub عند قراءة base tree SHA.")

            val (treeGetCode, treeGetBody) = ghJsonRequest("GET", "$API_BASE/repos/$repo/git/trees/$baseTreeSha", token)
            val oldZips = ArrayList<String>()
            if (treeGetCode in 200..299) {
                val arr = JSONObject(treeGetBody).optJSONArray("tree") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val path = arr.optJSONObject(i)?.optString("path", "").orEmpty()
                    if (path.lowercase().startsWith("jarvis-") && path.lowercase().endsWith(".zip") && path != zipName) {
                        oldZips.add(path)
                    }
                }
            }

            onProgress("3/5 جاري رفع $zipName بـ Commit ذري واحد...")
            val blobPayload = JSONObject()
                .put("content", Base64.encodeToString(zipBytes, Base64.NO_WRAP))
                .put("encoding", "base64")
            val (blobCode, blobBody) = ghJsonRequest("POST", "$API_BASE/repos/$repo/git/blobs", token, blobPayload.toString())
            if (blobCode !in 200..299) {
                return SelfDeployResult(false, "فشل رفع الـ Blob إلى GitHub ($blobCode).")
            }
            val blobSha = JSONObject(blobBody).optString("sha", "")
            if (blobSha.isBlank()) return SelfDeployResult(false, "رد غير متوقع عند رفع الملف $zipName")

            val treeEntries = JSONArray()
            for (old in oldZips) {
                treeEntries.put(
                    JSONObject()
                        .put("path", old)
                        .put("mode", "100644")
                        .put("type", "blob")
                        .put("sha", JSONObject.NULL)
                )
            }
            treeEntries.put(
                JSONObject()
                    .put("path", zipName)
                    .put("mode", "100644")
                    .put("type", "blob")
                    .put("sha", blobSha)
            )

            val newTreePayload = JSONObject()
                .put("base_tree", baseTreeSha)
                .put("tree", treeEntries)
            val (ntCode, ntBody) = ghJsonRequest("POST", "$API_BASE/repos/$repo/git/trees", token, newTreePayload.toString())
            if (ntCode !in 200..299) {
                return SelfDeployResult(false, "فشل إنشاء شجرة الملفات ($ntCode).")
            }
            val newTreeSha = JSONObject(ntBody).optString("sha", "")
            if (newTreeSha.isBlank()) return SelfDeployResult(false, "رد غير متوقع عند إنشاء Git Tree.")

            val newCommitPayload = JSONObject()
                .put("message", "Self-Deploy: $zipName")
                .put("tree", newTreeSha)
                .put("parents", JSONArray().put(headSha))
            val (ncCode, ncBody) = ghJsonRequest("POST", "$API_BASE/repos/$repo/git/commits", token, newCommitPayload.toString())
            if (ncCode !in 200..299) {
                return SelfDeployResult(false, "فشل إنشاء الـ Commit ($ncCode).")
            }
            val newCommitSha = JSONObject(ncBody).optString("sha", "")
            if (newCommitSha.isBlank()) return SelfDeployResult(false, "رد غير متوقع عند إنشاء Git Commit.")

            val patchRefPayload = JSONObject().put("sha", newCommitSha).put("force", false)
            val (prCode, _) = ghJsonRequest("PATCH", "$API_BASE/repos/$repo/git/refs/heads/$branch", token, patchRefPayload.toString())
            if (prCode !in 200..299) {
                return SelfDeployResult(false, "فشل تحديث الفرع $branch ($prCode).")
            }

            // Step 4: Poll Actions run bound strictly to newCommitSha
            onProgress("4/5 تم الرفع ✅ جاري مراقبة بناء GitHub Actions...")
            var runId = -1L
            var conclusion = ""
            val pollStartMs = System.currentTimeMillis()
            val deadlineMs = pollStartMs + 10L * 60_000L
            var pollNum = 0
            while (System.currentTimeMillis() < deadlineMs) {
                Thread.sleep(if (pollNum == 0) 6_000L else 12_000L)
                pollNum++
                val (rCode, rBody) = ghJsonRequest("GET", "$API_BASE/repos/$repo/actions/runs?head_sha=$newCommitSha&per_page=5", token)
                if (rCode in 200..299) {
                    val runs = JSONObject(rBody).optJSONArray("workflow_runs") ?: JSONArray()
                    if (runs.length() > 0) {
                        val run = runs.optJSONObject(0) ?: continue
                        runId = run.optLong("id", -1L)
                        val status = run.optString("status", "")
                        conclusion = run.optString("conclusion", "")
                        val elapsedSec = ((System.currentTimeMillis() - pollStartMs) / 1000L).coerceAtLeast(1L)
                        onProgress("4/5 حالة البناء: $status (${elapsedSec}ث)...")
                        if (status == "completed") break
                    }
                }
            }

            if (runId <= 0L) {
                return SelfDeployResult(false, "تم رفع $zipName بنجاح، لكن لم يظهر تشغيل GitHub Actions خلال المهلة.")
            }
            if (conclusion != "success") {
                return SelfDeployResult(false, "فشل بناء GitHub Actions (النتيجة: ${conclusion.ifEmpty { "timeout" }}). راجع السجل في المستودع — لم يُلمس تطبيقك المثبّت.")
            }

            // Step 5: Download Artifact ZIP, extract APK, verify signature + versionCode
            onProgress("5/5 نجح البناء ✅ جاري تحميل الـ APK وفحص التوقيع...")
            val (artCode, artBody) = ghJsonRequest("GET", "$API_BASE/repos/$repo/actions/runs/$runId/artifacts", token)
            if (artCode !in 200..299) {
                return SelfDeployResult(false, "نجح البناء لكن تعذر جلب قائمة الـ Artifacts ($artCode).")
            }
            val arts = JSONObject(artBody).optJSONArray("artifacts") ?: JSONArray()
            if (arts.length() == 0) {
                return SelfDeployResult(false, "نجح البناء لكن لا توجد ملفات APK في الـ Artifacts.")
            }
            var chosenArt: JSONObject? = null
            for (i in 0 until arts.length()) {
                val a = arts.optJSONObject(i) ?: continue
                if (a.optBoolean("expired", false)) continue
                val aname = a.optString("name", "").lowercase()
                if (aname.contains("apk") || aname.contains("jarvis")) {
                    chosenArt = a
                    break
                }
                if (chosenArt == null) chosenArt = a
            }
            val dlUrl = chosenArt?.optString("archive_download_url", "").orEmpty()
            if (dlUrl.isBlank()) {
                return SelfDeployResult(false, "لا يوجد Artifact صالح أو غير منتهي الصلاحية للتحميل.")
            }
            val artifactZipBytes = downloadArtifactBytes(dlUrl, token)
                ?: return SelfDeployResult(false, "فشل تحميل ملف الـ Artifact من GitHub.")

            val updatesDir = File(context.cacheDir, "updates").apply { if (!exists()) mkdirs() }
            val apkOut = File(updatesDir, "jarvis-update.apk")
            if (apkOut.exists()) apkOut.delete()

            var extracted = false
            ZipInputStream(ByteArrayInputStream(artifactZipBytes)).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    val en = e.name ?: ""
                    if (!e.isDirectory && en.lowercase().endsWith(".apk") && !en.contains("..")) {
                        apkOut.outputStream().use { zis.copyTo(it) }
                        extracted = true
                        break
                    }
                    e = zis.nextEntry
                }
            }
            if (!extracted || !apkOut.exists()) {
                return SelfDeployResult(false, "تم تحميل الـ Artifact لكن لم يُعثر على ملف APK بداخله.")
            }

            val (sigOk, sigMsg) = verifyApkBeforeInstall(context, apkOut)
            if (!sigOk) {
                apkOut.delete()
                return SelfDeployResult(false, sigMsg)
            }

            JarvisDb.getInstance(context).logAudit("USER", "GITHUB_SELF_DEPLOY", zipName, "EXTERNAL", "EXECUTE", "run=$runId")
            SelfDeployResult(true, "اكتمل البناء وفحص التوقيع بنجاح ✅\n$sigMsg\nجاري فتح شاشة التحديث...", apkOut)
        } catch (t: Throwable) {
            SelfDeployResult(false, "خطأ أثناء التحديث الذاتي: ${t.javaClass.simpleName} (${t.message})")
        }
    }

    /** Read-only download from the explicit development branch. Never uploads or modifies main. */
    fun downloadLatestSignedBranch(context: Context): SelfDeployResult {
        val token = SecureVault.getGithubToken(context)
            ?: return SelfDeployResult(false, "يلزم رمز GitHub شخصي بصلاحية قراءة Actions للمستودع الخاص. لا يتم تضمين الرمز داخل APK.")
        val repo = SecureVault.getGithubRepo(context)
        if (!repo.equals("importobus/Jarvis-OS",ignoreCase=true))
            return SelfDeployResult(false,"حدد مستودع importobus/Jarvis-OS في إعدادات GitHub أولاً.")
        return try {
            val encodedBranch = java.net.URLEncoder.encode("reengineering/living-interface","UTF-8")
            val (rc,body) = ghJsonRequest("GET","$API_BASE/repos/$repo/actions/workflows/build.yml/runs?branch=$encodedBranch&status=success&event=workflow_dispatch&per_page=15",token)
            if(rc !in 200..299) return SelfDeployResult(false,"تعذر قراءة إصدارات الفرع: HTTP $rc")
            val runs=JSONObject(body).optJSONArray("workflow_runs") ?: JSONArray()
            var url=""
            for(i in 0 until runs.length()) {
                val run=runs.optJSONObject(i) ?: continue
                if(run.optString("head_branch")!="reengineering/living-interface") continue
                val id=run.optLong("id",0L)
                if(id<=0L) continue
                val (ac,ab)=ghJsonRequest("GET","$API_BASE/repos/$repo/actions/runs/$id/artifacts",token)
                if(ac !in 200..299) continue
                val arts=JSONObject(ab).optJSONArray("artifacts") ?: continue
                for(j in 0 until arts.length()) {
                    val artifact=arts.optJSONObject(j) ?: continue
                    if(artifact.optString("name")=="jarvis-signed-release" && !artifact.optBoolean("expired",true)) {
                        url=artifact.optString("archive_download_url");break
                    }
                }
                if(url.isNotBlank()) break
            }
            if(!url.startsWith("$API_BASE/repos/$repo/actions/artifacts/"))
                return SelfDeployResult(false,"لا يوجد Release موقّع ناجح للفرع. شغّل GitHub Actions بخيار build_signed_release أولاً.")
            val bytes=downloadArtifactBytes(url,token) ?: return SelfDeployResult(false,"فشل تنزيل حزمة التحديث.")
            val dir=File(context.cacheDir,"updates").apply { mkdirs() }
            val file=File.createTempFile("signed-update-",".apk",dir)
            try {
                ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                    var found=false
                    while(true) {
                        val e=zip.nextEntry ?: break
                        if(!e.isDirectory && e.name.substringAfterLast('/')=="app-release.apk" && !e.name.contains("..")) {
                            check(!found) { "multiple APKs" }
                            file.outputStream().use { copyBounded(zip,it) };found=true
                            break
                        }
                    }
                    check(found) { "release APK missing" }
                }
                val result=verifyApkBeforeInstall(context,file)
                if(!result.first) { file.delete(); SelfDeployResult(false,result.second) }
                else SelfDeployResult(true,result.second,file)
            } catch(t:Throwable) { file.delete(); SelfDeployResult(false,"حزمة التحديث غير صالحة: ${t.javaClass.simpleName}") }
        } catch(t:Throwable) { SelfDeployResult(false,"فشل فحص التحديث: ${t.javaClass.simpleName}") }
    }

    private const val MAX_APK_BYTES = 128L * 1024 * 1024
    private fun copyBounded(input: java.io.InputStream, output: java.io.OutputStream) {
        val buf=ByteArray(32768);var total=0L
        while(true) { val n=input.read(buf); if(n<0) break; total+=n; check(total<=MAX_APK_BYTES){"artifact too large"};output.write(buf,0,n) }
    }

    @Suppress("DEPRECATION")
    internal fun verifyApkBeforeInstall(context: Context, apkFile: File): Pair<Boolean, String> {
        return try {
            val pm=context.packageManager
            val flags=if(Build.VERSION.SDK_INT>=28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
            val candidate=pm.getPackageArchiveInfo(apkFile.absolutePath,flags)
                ?: return false to "APK تالف أو غير قابل للقراءة"
            val installed=pm.getPackageInfo(context.packageName,flags)
            fun code(info:android.content.pm.PackageInfo)=if(Build.VERSION.SDK_INT>=28) info.longVersionCode else info.versionCode.toLong()
            val error=UpdateCompatibility.validate(context.packageName,candidate.packageName,code(installed),code(candidate),
                extractSignerSha256(installed),extractSignerSha256(candidate))
            if(error!=null) false to error
            else true to "تحديث متوافق: ${candidate.versionName} • code=${code(candidate)} • التوقيع مطابق"
        } catch(t:Throwable) { false to "فشل فحص الحزمة: ${t.javaClass.simpleName}" }
    }

    @Suppress("DEPRECATION")
    internal fun extractSignerSha256(info: android.content.pm.PackageInfo): Set<String> {
        val signatures=if(Build.VERSION.SDK_INT>=28) info.signingInfo?.apkContentsSigners else info.signatures
        return signatures.orEmpty().map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    fun launchApkInstaller(activity: Activity, apkFile: File): String {
        val verified=verifyApkBeforeInstall(activity,apkFile)
        if(!verified.first) return verified.second
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            try {
                val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                activity.startActivity(i)
            } catch (_: Throwable) {
            }
            return "فعّل إذن «تثبيت التطبيقات غير المعروفة» لـ JARVIS أولاً ثم اضغط التثبيت مجدداً."
        }
        return try {
            val contentUri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            "تم فتح نافذة التحديث — اضغط «تحديث» لإكمال الترقية ✅"
        } catch (t: Throwable) {
            "تعذر فتح مثبّت أندرويد: ${t.message}"
        }
    }

    private fun ghJsonRequest(method: String, urlStr: String, token: String, body: String? = null): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "JARVIS-OS-SelfDeployer")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        if (body != null) {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val resp = if (stream != null) BufferedReader(InputStreamReader(stream)).use { it.readText() } else ""
        conn.disconnect()
        return code to resp
    }

    private fun downloadArtifactBytes(urlStr: String, token: String): ByteArray? {
        val conn1 = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 45_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "JARVIS-OS-SelfDeployer")
        }
        val code1 = conn1.responseCode
        if (code1 in 300..399) {
            val loc = conn1.getHeaderField("Location")
            conn1.disconnect()
            if (loc.isNullOrBlank() || !loc.startsWith("https://")) return null
            // Second request to signed Azure Blob URL WITHOUT Authorization header
            val conn2 = (URL(loc).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
            }
            val code2 = conn2.responseCode
            val bytes = if (code2 in 200..299) conn2.inputStream.use { input -> ByteArrayOutputStream().apply { copyBounded(input,this) }.toByteArray() } else null
            conn2.disconnect()
            return bytes
        }
        val bytes = if (code1 in 200..299) conn1.inputStream.use { input -> ByteArrayOutputStream().apply { copyBounded(input,this) }.toByteArray() } else null
        conn1.disconnect()
        return bytes
    }

    private fun extractGhError(body: String): String {
        return try {
            val msg = JSONObject(body).optString("message", "").trim()
            if (msg.isNotEmpty()) " — ${msg.take(120)}" else ""
        } catch (_: Throwable) {
            ""
        }
    }
}

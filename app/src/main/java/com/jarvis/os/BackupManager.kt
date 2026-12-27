package com.jarvis.os

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object BackupManager {
    private const val MAGIC = "JRVSBK01"
    private const val PBKDF2_ITERATIONS = 120_000
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val MAX_ARCHIVE_BYTES = 50 * 1024 * 1024
    private const val MAX_DB_UNCOMPRESSED_BYTES = 50 * 1024 * 1024
    private const val MAX_PREFS_UNCOMPRESSED_BYTES = 256 * 1024

    private fun readBounded(stream: InputStream, maxBytes: Int, label: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            require(total <= maxBytes) { "حجم $label يتجاوز الحد الآمن المسموح به." }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun createEncryptedBackup(context: Context, password: String): File {
        require(password.length >= 6) { "كلمة مرور النسخة الاحتياطية يجب أن تكون 6 أحرف على الأقل." }

        val backupDir = File(context.cacheDir, "backups").apply { if (!exists()) mkdirs() }
        val snapFile = File(backupDir, "snapshot.db")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(backupDir, "jarvis-backup-$stamp.jvb")

        try {
            JarvisDb.getInstance(context).vacuumSnapshotTo(snapFile)
            val salt = ByteArray(SALT_LEN).also { SecureRandom().nextBytes(it) }
            val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val keyBytes = skf.generateSecret(PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)).encoded
            val key = SecretKeySpec(keyBytes, "AES")
            keyBytes.fill(0)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))

            outFile.outputStream().use { os ->
                os.write(MAGIC.toByteArray(Charsets.US_ASCII))
                os.write(salt)
                os.write(iv)
                CipherOutputStream(os, cipher).use { cos ->
                    ZipOutputStream(cos).use { zos ->
                        zos.putNextEntry(ZipEntry(JarvisDb.DB_NAME))
                        snapFile.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                        zos.putNextEntry(ZipEntry("prefs_export.json"))
                        zos.write(SecureVault.exportNonSecretPrefsJson(context).toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    }
                }
            }
            return outFile
        } finally {
            snapFile.delete()
        }
    }

    /**
     * Restores a .jvb backup created by createEncryptedBackup().
     * Verifies magic header, decrypts via PBKDF2 + AES-GCM, checks SQLite header,
     * replaces jarvis_os.db atomically, restores non-secret prefs, and resets JarvisDb.
     */
    fun restoreEncryptedBackup(context: Context, inputStream: InputStream, password: String): String {
        require(password.length >= 6) { "أدخل كلمة مرور النسخة الاحتياطية (6 أحرف على الأقل)." }

        val allBytes = inputStream.use { readBounded(it, MAX_ARCHIVE_BYTES, "ملف النسخة الاحتياطية") }
        val magicBytes = MAGIC.toByteArray(Charsets.US_ASCII)
        val headerSize = magicBytes.size + SALT_LEN + IV_LEN
        require(allBytes.size > headerSize + 16) { "ملف النسخة الاحتياطية تالف أو غير مكتمل." }

        val fileMagic = allBytes.copyOfRange(0, magicBytes.size)
        require(fileMagic.contentEquals(magicBytes)) { "صيغة الملف غير صحيحة (ليس ملف .jvb صالحًا)." }

        val salt = allBytes.copyOfRange(magicBytes.size, magicBytes.size + SALT_LEN)
        val iv = allBytes.copyOfRange(magicBytes.size + SALT_LEN, headerSize)
        val ciphertext = allBytes.copyOfRange(headerSize, allBytes.size)

        val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keyBytes = skf.generateSecret(PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)).encoded
        val key = SecretKeySpec(keyBytes, "AES")
        keyBytes.fill(0)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        val plainZip = try {
            cipher.doFinal(ciphertext)
        } catch (_: Throwable) {
            throw IllegalArgumentException("كلمة المرور خاطئة أو الملف تالف.")
        }

        var restoredPrefsJson: String? = null
        var dbBytes: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(plainZip)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name ?: ""
                require(!name.contains("..") && !name.contains("/") && !name.contains("\\")) {
                    "مسار غير آمن داخل ملف النسخة الاحتياطية."
                }
                if (name.endsWith(".db") && dbBytes == null) {
                    dbBytes = readBounded(zis, MAX_DB_UNCOMPRESSED_BYTES, "قاعدة البيانات")
                } else if ((name == "prefs_export.json" || name == "prefs.json") && restoredPrefsJson == null) {
                    restoredPrefsJson = readBounded(zis, MAX_PREFS_UNCOMPRESSED_BYTES, "الإعدادات")
                        .toString(Charsets.UTF_8)
                }
                entry = zis.nextEntry
            }
        }
        val finalDbBytes = dbBytes ?: throw IllegalArgumentException("الأرشيف المفكوك لا يحتوي قاعدة بيانات SQLite.")

        val sqliteHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        require(finalDbBytes.size >= sqliteHeader.size && finalDbBytes.copyOfRange(0, sqliteHeader.size).contentEquals(sqliteHeader)) {
            "الملف المستعاد ليس قاعدة SQLite صالحة."
        }

        val dbFile = context.getDatabasePath(JarvisDb.DB_NAME)
        val walFile = File(dbFile.absolutePath + "-wal")
        val shmFile = File(dbFile.absolutePath + "-shm")
        val tmpFile = File(dbFile.parentFile, JarvisDb.DB_NAME + ".restore.tmp")

        dbFile.parentFile?.mkdirs()
        tmpFile.outputStream().use { it.write(finalDbBytes) }

        try {
            SQLiteDatabase.openDatabase(tmpFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { testDb ->
                val integrity = testDb.rawQuery("PRAGMA integrity_check", null).use { c ->
                    if (c.moveToFirst()) c.getString(0) else ""
                }
                require(integrity.equals("ok", ignoreCase = true)) {
                    "فشل فحص سلامة قاعدة البيانات المستعادة ($integrity)."
                }
                val ver = testDb.rawQuery("PRAGMA user_version", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
                require(ver in 1..JarvisDb.DB_VERSION) {
                    "إصدار قاعدة البيانات ($ver) غير متوافق مع التطبيق الحالي (${JarvisDb.DB_VERSION})."
                }
            }
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        }

        val bakFile = File(dbFile.parentFile, JarvisDb.DB_NAME + ".bak")
        JarvisDb.resetInstance()
        if (dbFile.exists()) {
            try { dbFile.copyTo(bakFile, overwrite = true) } catch (_: Throwable) {}
        }
        if (walFile.exists()) walFile.delete()
        if (shmFile.exists()) shmFile.delete()
        try {
            if (!tmpFile.renameTo(dbFile)) {
                tmpFile.copyTo(dbFile, overwrite = true)
                tmpFile.delete()
            }
            if (bakFile.exists()) bakFile.delete()
        } catch (t: Throwable) {
            if (bakFile.exists()) {
                try { bakFile.copyTo(dbFile, overwrite = true) } catch (_: Throwable) {}
            }
            throw t
        }
        restoredPrefsJson?.let {
            SecureVault.importNonSecretPrefsJson(context, it)
            AiCursorOverlay.syncFromVault(context)
        }

        val db = JarvisDb.getInstance(context)
        db.logAudit("USER", "RESTORE_BACKUP", "jarvis_os.db", "LOCAL", "EXECUTE", "bytes=${finalDbBytes.size}")
        return "تمت استعادة النسخة الاحتياطية بنجاح ✅\nالرسائل غير المتعامل معها: ${db.unhandledCount()} • الذكريات: ${db.memoryCount()}"
    }
}

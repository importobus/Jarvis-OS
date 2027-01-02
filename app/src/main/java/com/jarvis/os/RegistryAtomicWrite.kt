package com.jarvis.os

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** Never delete the old profile before committing its replacement. Fail closed if atomic move is unsupported. */
internal object RegistryAtomicWrite {
    fun write(target: File, content: String): Boolean {
        var tmp: File? = null
        return try {
            val parent = target.absoluteFile.parentFile ?: return false
            if (!parent.isDirectory && !parent.mkdirs()) return false
            if (!parent.isDirectory) return false
            val staged = Files.createTempFile(parent.toPath(), "selector-", ".tmp").toFile()
            tmp = staged
            FileOutputStream(staged).use { it.write(content.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            val parentPath = parent.toPath()
            Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            tmp = null
            runCatching { FileChannel.open(parentPath, StandardOpenOption.READ).use { it.force(true) } }
            true
        } catch (_: Exception) { false }
        finally { tmp?.delete() }
    }
}

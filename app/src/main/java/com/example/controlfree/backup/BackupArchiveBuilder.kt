package com.example.controlfree.backup

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.time.ZonedDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 把应用私有数据打成 zip：
 * - `databases/`（Room 数据库及 -wal/-shm）
 * - `shared_prefs/`（全部设置）
 * - `files/`（用户生成内容）
 *
 * 不包含缓存与备份临时目录。压缩包写入 cacheDir，上传成功后删除。
 */
internal class BackupArchiveBuilder(private val context: Context) {
    private val archiveDir: File
        get() = File(context.cacheDir, ARCHIVE_DIR_NAME).apply { mkdirs() }

    fun create(now: ZonedDateTime): File {
        cleanupStaleArchives()
        val dataDir = context.applicationContext.dataDir
        val fileName = WebDavBackupRules.fileName(now)
        val target = File(archiveDir, fileName)
        val manifest = buildManifest(now)
        ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zip ->
            addTextEntry(zip, MANIFEST_ENTRY, manifest)
            addDirectory(zip, File(dataDir, DATABASES_DIR), DATABASES_DIR)
            addDirectory(zip, File(dataDir, SHARED_PREFS_DIR), SHARED_PREFS_DIR)
            addDirectory(zip, File(dataDir, FILES_DIR), FILES_DIR)
        }
        if (target.length() <= 0L) {
            target.delete()
            throw IOException("backup archive is empty")
        }
        return target
    }

    fun cleanupStaleArchives(nowMillis: Long = System.currentTimeMillis()) {
        val cutoff = nowMillis - ARCHIVE_RETENTION_MILLIS
        archiveDir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                file.delete()
            }
        }
    }

    private fun buildManifest(now: ZonedDateTime): String {
        val versionName = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        } catch (_: Exception) {
            ""
        }
        val versionCode = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            @Suppress("DEPRECATION")
            info.versionCode
        } catch (_: Exception) {
            0
        }
        return buildString(256) {
            append('{')
            appendJsonString("schema", MANIFEST_SCHEMA)
            append(',')
            appendJsonString("created_at", now.toString())
            append(',')
            appendJsonString("app_id", context.packageName)
            append(',')
            appendJsonString("app_version", versionName)
            append(",\"version_code\":")
            append(versionCode)
            append('}')
        }
    }

    private fun addDirectory(zip: ZipOutputStream, directory: File, entryPrefix: String) {
        if (!directory.isDirectory) return
        directory.listFiles()
            ?.sortedBy { it.name }
            ?.forEach { file -> addFile(zip, file, "$entryPrefix/${file.name}") }
    }

    private fun addFile(zip: ZipOutputStream, file: File, entryName: String) {
        if (file.isDirectory) {
            file.listFiles()
                ?.sortedBy { it.name }
                ?.forEach { child -> addFile(zip, child, "$entryName/${child.name}") }
            return
        }
        if (!file.isFile || file.length() > MAX_SINGLE_FILE_BYTES) return
        val entry = ZipEntry(entryName).apply { time = file.lastModified() }
        zip.putNextEntry(entry)
        FileInputStream(file).use { input -> input.copyTo(zip, COPY_BUFFER_BYTES) }
        zip.closeEntry()
    }

    private fun addTextEntry(zip: ZipOutputStream, entryName: String, text: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(text.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun StringBuilder.appendJsonString(name: String, value: String) {
        append('"')
        appendJsonEscaped(name)
        append("\":\"")
        appendJsonEscaped(value)
        append('"')
    }

    private fun StringBuilder.appendJsonEscaped(value: String) {
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (character.code < 0x20) {
                        append("\\u")
                        append(character.code.toString(16).padStart(4, '0'))
                    } else {
                        append(character)
                    }
                }
            }
        }
    }

    private companion object {
        const val ARCHIVE_DIR_NAME = "backup-archives"
        const val MANIFEST_ENTRY = "manifest.json"
        const val MANIFEST_SCHEMA = "controlfree.backup.v1"
        const val DATABASES_DIR = "databases"
        const val SHARED_PREFS_DIR = "shared_prefs"
        const val FILES_DIR = "files"
        const val COPY_BUFFER_BYTES = 64 * 1_024
        const val MAX_SINGLE_FILE_BYTES = 200L * 1024L * 1024L
        const val ARCHIVE_RETENTION_MILLIS = 24L * 60L * 60L * 1_000L
    }
}

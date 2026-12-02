package com.example.controlfree.backup

import android.content.Context
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class BackupRunReport(
    val success: Boolean,
    val retryable: Boolean,
    val message: String
)

/**
 * 构建压缩包并上传到 WebDAV。所有可重试错误只返回 retryable，由 Worker 决定重试；
 * 结果写入偏好，设置页直接展示。
 */
internal class WebDavBackupEngine(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = WebDavBackupPreferences(appContext)
    private val passwordStore = WebDavPasswordStore.getInstance(appContext)
    private val archiveBuilder = BackupArchiveBuilder(appContext)

    suspend fun run(
        now: ZonedDateTime = ZonedDateTime.now(),
        ignoreEnabled: Boolean = false
    ): BackupRunReport {
        val config = preferences.readConfig()
        if (!config.enabled && !ignoreEnabled) {
            return BackupRunReport(success = true, retryable = false, message = "自动备份未启用")
        }
        if (config.baseUrl.isBlank()) {
            return fail("请先填写 WebDAV 服务器地址", retryable = false)
        }
        val webDavPassword = when (val stored = passwordStore.read()) {
            is WebDavPasswordReadResult.Available -> stored.webDavPassword
            WebDavPasswordReadResult.Missing -> {
                // 匿名 DAV（或只靠 IP 白名单）没有密码；只有填了用户名才必须配密码。
                if (config.username.isEmpty()) ""
                else return fail("请先保存 WebDAV 密码", retryable = false)
            }
            WebDavPasswordReadResult.StorageUnavailable ->
                return fail("系统安全存储暂不可用，密码读取失败", retryable = false)
        }

        val attemptedAt = System.currentTimeMillis()
        preferences.recordAttempt(attemptedAt)
        val archive = try {
            withContext(Dispatchers.IO) { archiveBuilder.create(now) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return fail("打包数据失败，请检查存储空间", retryable = false)
        }

        return try {
            when (val result = WebDavClient.upload(config, webDavPassword, archive)) {
                is WebDavUploadResult.Success -> {
                    preferences.recordSuccess(
                        atMillis = System.currentTimeMillis(),
                        fileName = result.fileName,
                        sizeBytes = archive.length(),
                        message = "已上传 " + result.fileName
                    )
                    BackupRunReport(
                        success = true,
                        retryable = false,
                        message = "已上传 " + result.fileName
                    )
                }

                WebDavUploadResult.Unauthorized ->
                    fail(
                        "WebDAV 拒绝登录（HTTP 401/403）：检查用户名和密码；若确认无误，服务器可能只接受 Digest 认证",
                        retryable = false
                    )

                WebDavUploadResult.NetworkUnavailable ->
                    fail("网络不可用或服务器无法连接", retryable = true)

                is WebDavUploadResult.Failed -> fail(
                    message = when (result.statusCode) {
                        0 -> "上传请求失败：地址或远程目录不可用"
                        404, 409 ->
                            "目录不存在且自动创建失败（HTTP ${result.statusCode}），请先在 DAV 里建好目录，或把远程目录留空"
                        301, 302, 307, 308 ->
                            "服务器要求重定向（HTTP ${result.statusCode}），请直接填重定向后的目录"
                        else -> "WebDAV 返回 HTTP ${result.statusCode}"
                    },
                    retryable = result.statusCode == 0 || result.statusCode in 500..599 ||
                        result.statusCode == 507 || result.statusCode == 429
                )
            }
        } finally {
            archive.delete()
        }
    }

    private fun fail(message: String, retryable: Boolean): BackupRunReport {
        preferences.recordFailure(System.currentTimeMillis(), message)
        return BackupRunReport(success = false, retryable = retryable, message = message)
    }
}

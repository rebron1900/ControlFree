package com.example.controlfree.backup

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface WebDavUploadResult {
    data class Success(val fileName: String) : WebDavUploadResult
    data object Unauthorized : WebDavUploadResult
    data object NetworkUnavailable : WebDavUploadResult
    data class Failed(val statusCode: Int) : WebDavUploadResult
}

/**
 * 最小 WebDAV 客户端：按目录逐级 MKCOL，再 PUT 一个备份压缩包。
 * 不跟随重定向，避免凭据被带到意外主机。
 */
internal object WebDavClient {
    private const val CONNECT_TIMEOUT_MILLIS = 15_000
    private const val WRITE_TIMEOUT_MILLIS = 120_000
    private const val READ_TIMEOUT_MILLIS = 15_000
    private const val DEFAULT_BUFFER_BYTES = 64 * 1_024
    private val MKCOL_ACCEPTED = setOf(200, 201, 204, 301, 302, 405, 409)

    suspend fun upload(
        config: WebDavBackupConfig,
        webDavPassword: String,
        file: File
    ): WebDavUploadResult = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() <= 0L) return@withContext WebDavUploadResult.Failed(0)
        val fileName = file.name
        val collectionError = try {
            ensureCollections(config, webDavPassword)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return@withContext WebDavUploadResult.NetworkUnavailable
        } catch (_: RuntimeException) {
            return@withContext WebDavUploadResult.NetworkUnavailable
        }
        if (collectionError != null) {
            return@withContext if (collectionError == HttpURLConnection.HTTP_UNAUTHORIZED ||
                collectionError == HttpURLConnection.HTTP_FORBIDDEN
            ) {
                WebDavUploadResult.Unauthorized
            } else {
                WebDavUploadResult.Failed(collectionError)
            }
        }

        var connection: HttpURLConnection? = null
        try {
            connection = URL(config.targetUrl(fileName)).openConnection() as HttpURLConnection
            connection.requestMethod = "PUT"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = WRITE_TIMEOUT_MILLIS
            connection.useCaches = false
            connection.doInput = true
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/zip")
            authorize(connection, config, webDavPassword)
            connection.setFixedLengthStreamingMode(file.length())
            file.inputStream().use { input ->
                connection.outputStream.use { output -> input.copyTo(output, DEFAULT_BUFFER_BYTES) }
            }
            val statusCode = connection.responseCode
            return@withContext when {
                statusCode in 200..299 -> WebDavUploadResult.Success(fileName)
                statusCode == HttpURLConnection.HTTP_UNAUTHORIZED ||
                    statusCode == HttpURLConnection.HTTP_FORBIDDEN ->
                    WebDavUploadResult.Unauthorized
                else -> WebDavUploadResult.Failed(statusCode)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            WebDavUploadResult.NetworkUnavailable
        } catch (_: RuntimeException) {
            WebDavUploadResult.Failed(0)
        } finally {
            try {
                connection?.errorStream?.close()
            } catch (_: IOException) {
                // 错误正文不参与判断。
            }
            connection?.disconnect()
        }
    }

    /** 返回 null 表示目录已就绪，否则返回失败的状态码。 */
    private fun ensureCollections(
        config: WebDavBackupConfig,
        webDavPassword: String
    ): Int? {
        val segments = WebDavBackupRules.folderSegments(config.remoteDir)
        if (segments.isEmpty()) return null
        var path = ""
        segments.forEach { segment ->
            path += "/" + encodePathSegment(segment)
            val statusCode = mkcol("${config.baseUrl}$path/", config, webDavPassword)
            if (statusCode !in MKCOL_ACCEPTED) return statusCode
        }
        return null
    }

    private fun mkcol(
        url: String,
        config: WebDavBackupConfig,
        webDavPassword: String
    ): Int {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "MKCOL"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.useCaches = false
            authorize(connection, config, webDavPassword)
            connection.responseCode
        } finally {
            try {
                connection?.errorStream?.close()
            } catch (_: IOException) {
                // 忽略错误正文。
            }
            connection?.disconnect()
        }
    }

    private fun authorize(
        connection: HttpURLConnection,
        config: WebDavBackupConfig,
        webDavPassword: String
    ) {
        if (config.username.isEmpty()) return
        val raw = "${config.username}:$webDavPassword".toByteArray(Charsets.UTF_8)
        connection.setRequestProperty(
            "Authorization",
            "Basic " + Base64.getEncoder().encodeToString(raw)
        )
        raw.fill(0)
    }

    internal fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, Charsets.UTF_8.name()).replace("+", "%20")
}

package com.example.controlfree.backup

import android.util.Log
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ProtocolException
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

internal sealed interface WebDavProbeResult {
    data class Reachable(val statusCode: Int) : WebDavProbeResult
    data object Unauthorized : WebDavProbeResult
    data object NetworkUnavailable : WebDavProbeResult
    data class Failed(val statusCode: Int) : WebDavProbeResult
}

/**
 * 最小 WebDAV 客户端。
 *
 * 目录创建是“尽力而为”：不同服务对已存在目录的 MKCOL 会返回 405、409 甚至 403，
 * 这里不能把它们当成登录失败。真正的结论以 PUT 的状态码为准；遇到 404/409 时再
 * 补一次目录创建并重试 PUT。
 */
internal object WebDavClient {
    private const val TAG = "WebDavClient"
    private const val CONNECT_TIMEOUT_MILLIS = 15_000
    private const val WRITE_TIMEOUT_MILLIS = 120_000
    private const val READ_TIMEOUT_MILLIS = 15_000
    private const val DEFAULT_BUFFER_BYTES = 64 * 1_024

    suspend fun upload(
        config: WebDavBackupConfig,
        webDavPassword: String,
        file: File
    ): WebDavUploadResult = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() <= 0L) return@withContext WebDavUploadResult.Failed(0)
        val fileName = file.name
        try {
            ensureCollections(config, webDavPassword)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return@withContext WebDavUploadResult.NetworkUnavailable
        } catch (_: RuntimeException) {
            return@withContext WebDavUploadResult.NetworkUnavailable
        }

        var result = putFile(config, webDavPassword, file)
        if (result is WebDavUploadResult.Failed &&
            (result.statusCode == HttpURLConnection.HTTP_NOT_FOUND ||
                result.statusCode == HttpURLConnection.HTTP_CONFLICT)
        ) {
            // 目录可能刚被创建或服务要求先建父目录；补建一次再重试。
            try {
                ensureCollections(config, webDavPassword)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 重试结果仍以 PUT 为准。
            }
            result = putFile(config, webDavPassword, file)
        }
        result
    }

    /** 用 PROPFIND Depth:0 判断地址是否真的是 WebDAV 目录，并暴露真实状态码。 */
    suspend fun probe(
        config: WebDavBackupConfig,
        webDavPassword: String
    ): WebDavProbeResult = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = config.baseUrl + config.remoteDir
            connection = URL(if (url.endsWith("/")) url else "$url/")
                .openConnection() as HttpURLConnection
            connection.requestMethod = "PROPFIND"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.useCaches = false
            connection.setRequestProperty("Depth", "0")
            authorize(connection, config, webDavPassword)
            val statusCode = connection.responseCode
            Log.i(TAG, "probe status=$statusCode")
            when {
                statusCode == 207 || statusCode in 200..299 ->
                    WebDavProbeResult.Reachable(statusCode)
                statusCode == 405 || statusCode == 501 ->
                    // 服务不支持 PROPFIND，但地址可达。
                    WebDavProbeResult.Reachable(statusCode)
                statusCode == HttpURLConnection.HTTP_UNAUTHORIZED ||
                    statusCode == HttpURLConnection.HTTP_FORBIDDEN ->
                    WebDavProbeResult.Unauthorized
                else -> WebDavProbeResult.Failed(statusCode)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            WebDavProbeResult.NetworkUnavailable
        } catch (_: RuntimeException) {
            WebDavProbeResult.NetworkUnavailable
        } finally {
            closeQuietly(connection)
        }
    }

    private fun putFile(
        config: WebDavBackupConfig,
        webDavPassword: String,
        file: File
    ): WebDavUploadResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(config.targetUrl(file.name)).openConnection() as HttpURLConnection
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
            Log.i(TAG, "put status=$statusCode bytes=${file.length()}")
            when {
                statusCode in 200..299 -> WebDavUploadResult.Success(file.name)
                statusCode == HttpURLConnection.HTTP_UNAUTHORIZED ||
                    statusCode == HttpURLConnection.HTTP_FORBIDDEN ->
                    WebDavUploadResult.Unauthorized
                else -> WebDavUploadResult.Failed(statusCode)
            }
        } catch (_: IOException) {
            WebDavUploadResult.NetworkUnavailable
        } catch (_: RuntimeException) {
            WebDavUploadResult.Failed(0)
        } finally {
            closeQuietly(connection)
        }
    }

    /** 逐级创建远程目录；任何一段失败都只记录，不阻断后续 PUT。 */
    private fun ensureCollections(config: WebDavBackupConfig, webDavPassword: String) {
        val segments = WebDavBackupRules.folderSegments(config.remoteDir)
        if (segments.isEmpty()) return
        var path = ""
        segments.forEach { segment ->
            path += "/" + encodePathSegment(segment)
            val statusCode = mkcol("${config.baseUrl}$path/", config, webDavPassword)
            Log.i(TAG, "mkcol status=$statusCode")
            if (statusCode == 0) return
        }
    }

    private fun mkcol(url: String, config: WebDavBackupConfig, webDavPassword: String): Int {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "MKCOL"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.useCaches = false
            connection.setRequestProperty("Content-Length", "0")
            authorize(connection, config, webDavPassword)
            connection.responseCode
        } catch (_: ProtocolException) {
            // 部分 HttpURLConnection 实现拒绝非标准方法；交给 PUT 的结果判断。
            0
        } catch (_: IOException) {
            0
        } catch (_: RuntimeException) {
            0
        } finally {
            closeQuietly(connection)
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

    private fun closeQuietly(connection: HttpURLConnection?) {
        try {
            connection?.errorStream?.close()
        } catch (_: IOException) {
            // 错误正文不参与业务判断。
        }
        connection?.disconnect()
    }
}

package com.example.controlfree.backup

import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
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
 * MKCOL / PROPFIND 不经过 HttpURLConnection：Android 的 HttpURLConnection 会拒绝
 * 非标准方法（表现为目录永远建不出来，PUT 随后 409）。这里用原始 socket 发送这两个
 * 请求，PUT 仍走 HttpURLConnection。
 *
 * 目录创建是“尽力而为”：不同服务对已存在目录的 MKCOL 会返回 405、409 甚至 403，
 * 真正的结论以 PUT 的状态码为准。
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
        val url = config.baseUrl + config.remoteDir
        val statusCode = try {
            rawRequest(
                url = if (url.endsWith("/")) url else "$url/",
                method = "PROPFIND",
                username = config.username,
                webDavPassword = webDavPassword,
                extraHeaders = mapOf("Depth" to "0")
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return@withContext WebDavProbeResult.NetworkUnavailable
        } catch (_: RuntimeException) {
            return@withContext WebDavProbeResult.NetworkUnavailable
        }
        Log.i(TAG, "probe status=$statusCode")
        when {
            statusCode == null -> WebDavProbeResult.NetworkUnavailable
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

    /** 逐级创建远程目录；失败只记录，不阻断后续 PUT。 */
    private fun ensureCollections(config: WebDavBackupConfig, webDavPassword: String) {
        val segments = WebDavBackupRules.folderSegments(config.remoteDir)
        if (segments.isEmpty()) return
        var path = ""
        segments.forEach { segment ->
            path += "/" + encodePathSegment(segment)
            val statusCode = rawRequest(
                url = "${config.baseUrl}$path/",
                method = "MKCOL",
                username = config.username,
                webDavPassword = webDavPassword
            )
            Log.i(TAG, "mkcol status=$statusCode")
            if (statusCode == null) return
        }
    }

    private fun rawRequest(
        url: String,
        method: String,
        username: String,
        webDavPassword: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): Int? {
        val parsed = URL(url)
        val isHttps = parsed.protocol.equals("https", ignoreCase = true)
        val port = if (parsed.port > 0) parsed.port else if (isHttps) 443 else 80
        var socket: Socket? = null
        try {
            socket = Socket()
            socket.connect(InetSocketAddress(parsed.host, port), CONNECT_TIMEOUT_MILLIS)
            socket.soTimeout = READ_TIMEOUT_MILLIS
            val activeSocket = if (isHttps) {
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(socket, parsed.host, port, true) as SSLSocket
                ssl.sslParameters = ssl.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                ssl.startHandshake()
                ssl
            } else {
                socket
            }
            val path = parsed.path.ifEmpty { "/" } +
                (parsed.query?.let { "?$it" } ?: "")
            val defaultPort = if (isHttps) 443 else 80
            val hostHeader = if (parsed.port > 0 && parsed.port != defaultPort) {
                "${parsed.host}:${parsed.port}"
            } else {
                parsed.host
            }
            val request = buildString(256) {
                append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Accept: */*\r\n")
                append("Content-Length: 0\r\n")
                if (username.isNotEmpty()) {
                    append("Authorization: Basic ")
                    append(
                        Base64.getEncoder().encodeToString(
                            "$username:$webDavPassword".toByteArray(Charsets.UTF_8)
                        )
                    )
                    append("\r\n")
                }
                extraHeaders.forEach { (name, value) ->
                    append(name).append(": ").append(value).append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            val output = activeSocket.getOutputStream()
            output.write(request.toByteArray(Charsets.ISO_8859_1))
            output.flush()
            val reader = BufferedReader(
                InputStreamReader(activeSocket.getInputStream(), Charsets.ISO_8859_1)
            )
            val statusLine = reader.readLine() ?: return null
            return statusLine.split(' ').getOrNull(1)?.toIntOrNull()
        } finally {
            try {
                socket?.close()
            } catch (_: IOException) {
                // 关闭失败不影响结果。
            }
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

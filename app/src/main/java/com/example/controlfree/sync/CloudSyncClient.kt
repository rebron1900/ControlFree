package com.example.controlfree.sync

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 只向接收端 `POST /v1/batches`；不跟随重定向，也不把 token 写进任何日志或异常文本。
 */
internal class CloudSyncClient {
    fun send(endpoint: String, deviceId: String, token: String, body: String): CloudSyncSendResult {
        val payload = body.toByteArray(Charsets.UTF_8)
        var connection: HttpURLConnection? = null
        try {
            connection = URL(endpoint).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.useCaches = false
            connection.doInput = true
            connection.doOutput = true
            connection.setRequestProperty("X-AW-Device", deviceId)
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.setFixedLengthStreamingMode(payload.size)
            connection.outputStream.use { stream -> stream.write(payload) }
            val code = connection.responseCode
            drainBody(if (code in 200..299) connection.inputStream else connection.errorStream)
            return when {
                code in 200..299 -> CloudSyncSendResult.Success
                code == HttpURLConnection.HTTP_UNAUTHORIZED ||
                    code == HttpURLConnection.HTTP_FORBIDDEN -> CloudSyncSendResult.Unauthorized
                code == HTTP_CONFLICT -> CloudSyncSendResult.Conflict
                code == HTTP_REQUEST_TIMEOUT ||
                    code == HTTP_TOO_MANY_REQUESTS ||
                    code in 500..599 -> CloudSyncSendResult.Retryable(code)
                else -> CloudSyncSendResult.Rejected(code)
            }
        } catch (_: IOException) {
            return CloudSyncSendResult.NetworkUnavailable
        } catch (_: RuntimeException) {
            return CloudSyncSendResult.NetworkUnavailable
        } finally {
            try {
                connection?.errorStream?.close()
            } catch (_: Exception) {
                // 错误正文不参与业务判断。
            }
            connection?.disconnect()
            payload.fill(0)
        }
    }

    private fun drainBody(stream: java.io.InputStream?) {
        if (stream == null) return
        try {
            stream.use { input ->
                val buffer = ByteArray(4_096)
                var total = 0
                while (total < MAX_DRAIN_BYTES) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                }
            }
        } catch (_: Exception) {
            // 响应正文只用于让连接正常结束，不参与判断。
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 10_000
        const val READ_TIMEOUT_MILLIS = 30_000
        const val MAX_DRAIN_BYTES = 16_384
        const val HTTP_CONFLICT = 409
        const val HTTP_REQUEST_TIMEOUT = 408
        const val HTTP_TOO_MANY_REQUESTS = 429
    }
}
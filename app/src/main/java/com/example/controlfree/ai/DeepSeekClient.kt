package com.example.controlfree.ai

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal fun interface DeepSeekGateway {
    suspend fun complete(apiKey: String, requestBody: String): DeepSeekCallResult
}

/**
 * 自定义 OpenAI 兼容端点的字段兼容策略。
 *
 * `thinking`、`response_format` 是 DeepSeek 与部分网关的扩展字段，能识别它们的
 * 服务会返回更稳定的结构化输出；不认识的网关则以 400/422 直接拒绝，看起来就像
 * "某些 AI 功能没走这个渠道"。因此首次请求保持原样，只在明确属于字段不兼容的
 * 状态码上重试一次精简请求体。
 */
internal object AiRequestRetryPolicy {
    private val RELAXABLE_STATUS_CODES = setOf(400, 404, 415, 422)

    fun shouldRetryRelaxed(statusCode: Int, preparedBody: String): Boolean =
        statusCode in RELAXABLE_STATUS_CODES &&
            (
                preparedBody.contains("\"response_format\"") ||
                    preparedBody.contains("\"thinking\"")
                )

    fun relax(preparedBody: String): String? {
        val root = try {
            JSONObject(preparedBody)
        } catch (_: JSONException) {
            return null
        }
        var changed = false
        if (root.remove("thinking") != null) changed = true
        if (root.remove("response_format") != null) changed = true
        return if (changed) root.toString() else null
    }

    fun prepare(requestBody: String, service: AiServiceConfig): String {
        val root = JSONObject(requestBody)
        root.put("model", service.model)
        if (service.isCustom) {
            // 自定义端点通常不认识 DeepSeek 的 thinking 字段；即使认识也不应带上，
            // 因为推理 token 会让短回复被挤空。
            root.remove("thinking")
        }
        return root.toString()
    }
}

/** OpenAI 兼容的最小客户端；端点与模型来自设置，不跟随重定向。 */
internal class DeepSeekClient internal constructor(
    private val preferences: AiCompanionPreferences
) : DeepSeekGateway {
    override suspend fun complete(apiKey: String, requestBody: String): DeepSeekCallResult =
        withContext(Dispatchers.IO) {
            val service = AiServiceConfig.load(preferences)
            val preparedBody = try {
                AiRequestRetryPolicy.prepare(requestBody, service)
            } catch (_: JSONException) {
                return@withContext DeepSeekCallResult.InvalidResponse
            }
            if (preparedBody.toByteArray(Charsets.UTF_8).size > MAX_REQUEST_BYTES) {
                return@withContext DeepSeekCallResult.InvalidResponse
            }

            val attempt = post(service, apiKey, preparedBody)
            if (
                attempt.result == null &&
                AiRequestRetryPolicy.shouldRetryRelaxed(attempt.statusCode, preparedBody)
            ) {
                val relaxedBody = AiRequestRetryPolicy.relax(preparedBody)
                if (relaxedBody != null && relaxedBody != preparedBody) {
                    return@withContext resolve(post(service, apiKey, relaxedBody))
                }
            }
            resolve(attempt)
        }

    private fun resolve(attempt: HttpAttempt): DeepSeekCallResult =
        attempt.result ?: when {
            attempt.statusCode == HttpURLConnection.HTTP_UNAUTHORIZED ||
                attempt.statusCode == HttpURLConnection.HTTP_FORBIDDEN ->
                DeepSeekCallResult.InvalidApiKey
            attempt.statusCode == HTTP_TOO_MANY_REQUESTS -> DeepSeekCallResult.RateLimited
            attempt.statusCode in 500..599 -> DeepSeekCallResult.ServiceUnavailable
            else -> DeepSeekCallResult.InvalidResponse
        }

    private fun post(
        service: AiServiceConfig,
        apiKey: String,
        body: String
    ): HttpAttempt {
        var connection: HttpURLConnection? = null
        try {
            connection = URL(service.chatEndpoint).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.useCaches = false
            connection.doInput = true
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            val requestBytes = body.toByteArray(Charsets.UTF_8)
            try {
                connection.setFixedLengthStreamingMode(requestBytes.size)
                connection.outputStream.use { stream -> stream.write(requestBytes) }
            } finally {
                requestBytes.fill(0)
            }

            val statusCode = connection.responseCode
            if (statusCode == HttpURLConnection.HTTP_OK) {
                return HttpAttempt(
                    statusCode = statusCode,
                    result = parseSuccessfulResponse(
                        readBounded(connection.inputStream, MAX_RESPONSE_BYTES)
                    )
                )
            }
            // 错误正文不参与业务判断；读取以免连接复用被脏数据污染。
            try {
                connection.errorStream?.use { stream -> readBounded(stream, MAX_ERROR_BYTES) }
            } catch (_: IOException) {
                // 忽略错误正文。
            }
            return HttpAttempt(statusCode = statusCode)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return HttpAttempt(statusCode = STATUS_NETWORK_UNAVAILABLE, result = DeepSeekCallResult.NetworkUnavailable)
        } catch (_: JSONException) {
            return HttpAttempt(statusCode = STATUS_INVALID_RESPONSE, result = DeepSeekCallResult.InvalidResponse)
        } catch (_: RuntimeException) {
            return HttpAttempt(statusCode = STATUS_INVALID_RESPONSE, result = DeepSeekCallResult.InvalidResponse)
        } finally {
            try {
                connection?.errorStream?.close()
            } catch (_: IOException) {
                // 错误正文不参与业务判断，也不写日志。
            }
            connection?.disconnect()
        }
    }

    private fun parseSuccessfulResponse(responseBody: String): DeepSeekCallResult {
        val root = JSONObject(responseBody)
        val choices = root.optJSONArray("choices") ?: return DeepSeekCallResult.InvalidResponse
        if (choices.length() < 1) return DeepSeekCallResult.InvalidResponse
        val message = choices.optJSONObject(0)?.optJSONObject("message")
            ?: return DeepSeekCallResult.InvalidResponse
        if (!message.has("content") || message.isNull("content")) {
            return DeepSeekCallResult.InvalidResponse
        }
        val rawContent = message.optString("content", "")
        // 客户端还承载严格 JSON 的百科题增强；具体业务在各自协调器中再做窄化校验。
        val safeContent = DeepSeekResponseContentSanitizer.sanitize(rawContent)
        return if (safeContent.isBlank()) {
            DeepSeekCallResult.InvalidResponse
        } else {
            DeepSeekCallResult.Success(safeContent)
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Int): String = input.use { stream ->
        val output = ByteArrayOutputStream(minOf(maxBytes, DEFAULT_BUFFER_BYTES))
        val buffer = ByteArray(DEFAULT_BUFFER_BYTES)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IOException("AI response exceeded limit")
            output.write(buffer, 0, read)
        }
        output.toString(Charsets.UTF_8.name())
    }

    private data class HttpAttempt(
        val statusCode: Int,
        val result: DeepSeekCallResult? = null
    )

    companion object {
        internal const val MODEL_NAME = AiServiceConfig.DEFAULT_MODEL
        // 第三方网关常见 5–10 秒首 token 延迟，4.5 秒会在协调器 8 秒上限之前
        // 先超时，表现为"有些 AI 调用没走这个渠道"；读超时放宽到 15 秒。
        private const val CONNECT_TIMEOUT_MILLIS = 5_000
        private const val READ_TIMEOUT_MILLIS = 15_000
        private const val MAX_REQUEST_BYTES = 16 * 1_024
        private const val MAX_RESPONSE_BYTES = 64 * 1_024
        private const val MAX_ERROR_BYTES = 4 * 1_024
        private const val DEFAULT_BUFFER_BYTES = 4 * 1_024
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val STATUS_NETWORK_UNAVAILABLE = -1
        private const val STATUS_INVALID_RESPONSE = -2

        @Volatile
        private var instance: DeepSeekClient? = null

        fun getInstance(context: android.content.Context): DeepSeekClient =
            instance ?: synchronized(this) {
                instance ?: DeepSeekClient(
                    AiCompanionPreferences.getInstance(context.applicationContext)
                ).also { instance = it }
            }
    }
}

internal object DeepSeekResponseContentSanitizer {
    private const val MAX_CONTENT_CODE_POINTS = 8_192

    fun sanitize(raw: String): String {
        val withoutControls = buildString(raw.length.coerceAtMost(MAX_CONTENT_CODE_POINTS)) {
            raw.forEach { character ->
                when {
                    character == '\n' || character == '\r' || character == '\t' -> append(' ')
                    character.code < 0x20 || character.code == 0x7f -> Unit
                    else -> append(character)
                }
            }
        }.replace(Regex("\\s+"), " ").trim()
        if (withoutControls.codePointCount(0, withoutControls.length) <= MAX_CONTENT_CODE_POINTS) {
            return withoutControls
        }
        val endIndex = withoutControls.offsetByCodePoints(0, MAX_CONTENT_CODE_POINTS)
        return withoutControls.substring(0, endIndex)
    }
}

internal object AiAdviceTextSanitizer {
    private const val MAX_ADVICE_CODE_POINTS = 220

    fun sanitize(raw: String): String {
        val withoutControls = buildString(raw.length.coerceAtMost(512)) {
            raw.forEach { character ->
                when {
                    character == '\n' -> append(' ')
                    character == '\r' || character == '\t' -> append(' ')
                    character.code < 0x20 || character.code == 0x7f -> Unit
                    else -> append(character)
                }
            }
        }
        val plainText = withoutControls
            .replace(Regex("```[A-Za-z0-9_+-]*"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (plainText.codePointCount(0, plainText.length) <= MAX_ADVICE_CODE_POINTS) {
            return plainText
        }
        val endIndex = plainText.offsetByCodePoints(0, MAX_ADVICE_CODE_POINTS)
        return plainText.substring(0, endIndex).trimEnd() + "…"
    }
}

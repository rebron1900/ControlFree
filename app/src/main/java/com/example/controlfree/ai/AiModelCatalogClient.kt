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

internal sealed interface AiModelListResult {
    data class Success(val models: List<String>) : AiModelListResult
    data object InvalidApiKey : AiModelListResult
    data object NetworkUnavailable : AiModelListResult
    data class Failed(val statusCode: Int) : AiModelListResult
    data object InvalidResponse : AiModelListResult
}

/** 读取 OpenAI 兼容 `/models`，兼容 `{"data":[{"id":...}]}` 和 `{"models":[{"name":...}]}`。 */
internal object AiModelCatalogClient {
    suspend fun fetch(baseUrl: String, apiKey: String): AiModelListResult =
        withContext(Dispatchers.IO) {
            val normalized = AiServiceConfig.normalizeBaseUrl(baseUrl)
                ?: return@withContext AiModelListResult.InvalidResponse
            val endpoint = AiServiceConfig(normalized, AiServiceConfig.DEFAULT_MODEL).modelsEndpoint
            var connection: HttpURLConnection? = null
            try {
                connection = URL(endpoint).openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 15_000
                connection.useCaches = false
                connection.setRequestProperty("Authorization", "Bearer $apiKey")
                connection.setRequestProperty("Accept", "application/json")
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> parseModels(
                        readBounded(connection.inputStream, MAX_RESPONSE_BYTES)
                    )
                    HttpURLConnection.HTTP_UNAUTHORIZED,
                    HttpURLConnection.HTTP_FORBIDDEN -> AiModelListResult.InvalidApiKey
                    else -> AiModelListResult.Failed(connection.responseCode)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                AiModelListResult.NetworkUnavailable
            } catch (_: RuntimeException) {
                AiModelListResult.InvalidResponse
            } finally {
                try {
                    connection?.errorStream?.close()
                } catch (_: IOException) {
                    // 错误正文不参与判断。
                }
                connection?.disconnect()
            }
        }

    internal fun parseModels(responseBody: String): AiModelListResult {
        return try {
            val root = JSONObject(responseBody)
            val names = linkedSetOf<String>()
            root.optJSONArray("data")?.let { data ->
                for (index in 0 until data.length()) {
                    val item = data.optJSONObject(index) ?: continue
                    item.optString("id").trim().takeIf(String::isNotEmpty)?.let(names::add)
                }
            }
            root.optJSONArray("models")?.let { models ->
                for (index in 0 until models.length()) {
                    val item = models.optJSONObject(index) ?: continue
                    (item.optString("name").ifBlank { item.optString("model") })
                        .trim()
                        .takeIf(String::isNotEmpty)
                        ?.let(names::add)
                }
            }
            if (names.isEmpty()) {
                AiModelListResult.InvalidResponse
            } else {
                AiModelListResult.Success(names.sorted().take(MAX_MODELS))
            }
        } catch (_: JSONException) {
            AiModelListResult.InvalidResponse
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Int): String = input.use { stream ->
        val output = ByteArrayOutputStream(minOf(maxBytes, 4_096))
        val buffer = ByteArray(4_096)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) throw IOException("model list exceeded limit")
            output.write(buffer, 0, read)
        }
        output.toString(Charsets.UTF_8.name())
    }

    private const val MAX_RESPONSE_BYTES = 256 * 1_024
    private const val MAX_MODELS = 200
}
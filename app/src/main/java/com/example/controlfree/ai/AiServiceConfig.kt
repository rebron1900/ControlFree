package com.example.controlfree.ai

import java.net.URI

/**
 * OpenAI 兼容的云端 AI 服务配置。默认仍是 DeepSeek 官方地址与模型；
 * 自定义端点可以是 OpenAI、DeepSeek 代理、Ollama/LM Studio 等兼容 `/chat/completions`
 * 和 `/models` 的服务。
 */
internal data class AiServiceConfig(
    val baseUrl: String = DEFAULT_BASE_URL,
    val model: String = DEFAULT_MODEL
) {
    val isCustom: Boolean
        get() = baseUrl != DEFAULT_BASE_URL

    val chatEndpoint: String
        get() = when {
            baseUrl.endsWith(CHAT_SUFFIX) -> baseUrl
            baseUrl.endsWith(MODELS_SUFFIX) ->
                baseUrl.removeSuffix(MODELS_SUFFIX) + CHAT_SUFFIX
            else -> "$baseUrl$CHAT_SUFFIX"
        }

    val modelsEndpoint: String
        get() = when {
            baseUrl.endsWith(MODELS_SUFFIX) -> baseUrl
            baseUrl.endsWith(CHAT_SUFFIX) ->
                baseUrl.removeSuffix(CHAT_SUFFIX) + MODELS_SUFFIX
            else -> "$baseUrl$MODELS_SUFFIX"
        }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com"
        const val DEFAULT_MODEL = "deepseek-v4-flash"
        private const val CHAT_SUFFIX = "/chat/completions"
        private const val MODELS_SUFFIX = "/models"
        private const val MAX_BASE_URL_LENGTH = 1_024
        private const val MAX_MODEL_LENGTH = 128

        /** http(s) 根地址；允许带 `/v1` 等路径，拒绝凭据、查询串和片段。 */
        fun normalizeBaseUrl(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_BASE_URL_LENGTH) return null
            val uri = try {
                URI(trimmed)
            } catch (_: Exception) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (uri.host.isNullOrBlank()) return null
            if (uri.userInfo != null || uri.query != null || uri.fragment != null) return null
            if (uri.port !in -1..65_535) return null
            if (uri.path.orEmpty().split('/').any { it == ".." }) return null
            val normalized = buildString {
                append(scheme)
                append("://")
                append(uri.host)
                if (uri.port >= 0) {
                    append(':')
                    append(uri.port)
                }
                append(uri.path.orEmpty().trimEnd('/'))
            }
            return normalized.takeIf { it.length <= MAX_BASE_URL_LENGTH }
        }

        fun normalizeModel(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.length !in 1..MAX_MODEL_LENGTH) return null
            if (trimmed.any { it.code !in 33..126 }) return null
            return trimmed
        }

        fun load(preferences: AiCompanionPreferences): AiServiceConfig {
            val baseUrl = normalizeBaseUrl(preferences.getAiBaseUrl()) ?: DEFAULT_BASE_URL
            val model = normalizeModel(preferences.getAiModel()) ?: DEFAULT_MODEL
            return AiServiceConfig(baseUrl, model)
        }
    }
}
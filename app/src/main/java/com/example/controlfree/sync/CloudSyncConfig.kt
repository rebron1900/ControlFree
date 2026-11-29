package com.example.controlfree.sync

import java.net.URI
import java.security.SecureRandom
import java.util.Base64

/**
 * 单向同步设置：设备只把本机 App 使用会话推到云端，永远不拉取、不回写本地状态。
 *
 * [baseUrl] 是接收端根地址，例如 `https://aw.example.com` 或 `http://192.168.1.20:8443`。
 * [deviceId] 会同时作为 `X-AW-Device` 请求头和桶名后缀，必须与接收端 devices 配置里的键一致。
 */
data class CloudSyncConfig(
    val enabled: Boolean,
    val baseUrl: String,
    val deviceId: String,
    val intervalMinutes: Int,
    val wifiOnly: Boolean
) {
    val batchEndpoint: String
        get() = "$baseUrl$BATCH_PATH"

    companion object {
        const val BATCH_PATH = "/v1/batches"
    }
}

internal object CloudSyncTokens {
    private const val TOKEN_BYTES = 32

    /** 32 字节随机数的 URL-safe Base64，无填充，共 43 个字符。 */
    fun generate(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

internal object CloudSyncConfigRules {
    const val DEFAULT_INTERVAL_MINUTES = 60
    const val MIN_INTERVAL_MINUTES = 15
    const val MAX_INTERVAL_MINUTES = 1_440

    /** 页面展示用；WorkManager 的最小周期也是 15 分钟。 */
    val INTERVAL_OPTIONS = listOf(15, 60, 360, 1_440)

    const val MIN_TOKEN_LENGTH = 32
    private const val MAX_BASE_URL_LENGTH = 2_048
    private const val MAX_DEVICE_ID_LENGTH = 64
    private const val MAX_TOKEN_LENGTH = 512

    private val DEVICE_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9.:-]{2,63}")

    /**
     * 只接受 http/https 根地址；拒绝用户名密码、查询串和片段，避免把 token 发到意外目标。
     * 返回去掉尾部斜杠的规范形式；不合法时返回 null。
     */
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
        val path = uri.path.orEmpty()
        if (path.split('/').any { it == ".." }) return null
        val normalized = buildString {
            append(scheme)
            append("://")
            append(uri.host)
            if (uri.port >= 0) {
                append(':')
                append(uri.port)
            }
            append(path.trimEnd('/'))
        }
        return normalized.takeIf { it.length <= MAX_BASE_URL_LENGTH }
    }

    fun normalizeDeviceId(raw: String): String? =
        raw.trim().takeIf { it.length <= MAX_DEVICE_ID_LENGTH && DEVICE_ID_PATTERN.matches(it) }

    /**
     * 接收端要求明文 token 至少 32 字符；这里同时拒绝空白与控制字符，
     * 因为 token 会原样进入 Authorization 头。
     */
    fun normalizeToken(raw: String): String? =
        raw.trim().takeIf { token ->
            token.length in MIN_TOKEN_LENGTH..MAX_TOKEN_LENGTH &&
                token.all { it.code in 33..126 }
        }

    fun isValidInterval(minutes: Int): Boolean =
        minutes in MIN_INTERVAL_MINUTES..MAX_INTERVAL_MINUTES

    fun intervalLabel(minutes: Int): String = when (minutes) {
        15 -> "15 分钟"
        60 -> "1 小时"
        360 -> "6 小时"
        1_440 -> "24 小时"
        else -> "$minutes 分钟"
    }
}
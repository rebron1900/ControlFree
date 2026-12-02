package com.example.controlfree.backup

import java.net.URI
import java.time.DayOfWeek
import java.time.ZonedDateTime

/** 备份周期：每天或每周固定时间。 */
enum class BackupFrequency(val storedValue: String) {
    DAILY("daily"),
    WEEKLY("weekly");

    companion object {
        fun fromStoredValue(value: String?): BackupFrequency =
            entries.firstOrNull { it.storedValue == value } ?: DAILY
    }
}

/**
 * WebDAV 自动备份设置。密码不在这里，见 [WebDavPasswordStore]。
 *
 * [remoteDir] 是服务器上的目标目录，例如 `/ControlFree/phone`；空表示根目录。
 */
data class WebDavBackupConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val remoteDir: String = DEFAULT_REMOTE_DIR,
    val username: String = "",
    val frequency: BackupFrequency = BackupFrequency.DAILY,
    val weekday: DayOfWeek = DayOfWeek.MONDAY,
    val hour: Int = 3,
    val minute: Int = 0,
    val wifiOnly: Boolean = true
) {
    val serverRoot: String
        get() = "$baseUrl$remoteDir".trimEnd('/')

    fun targetUrl(fileName: String): String = "$serverRoot/$fileName"

    companion object {
        const val DEFAULT_REMOTE_DIR = "/ControlFree"
    }
}

internal object WebDavBackupRules {
    const val MAX_BASE_URL_LENGTH = 2_048
    const val MAX_REMOTE_DIR_LENGTH = 512
    const val MAX_USERNAME_LENGTH = 128
    const val MAX_PASSWORD_LENGTH = 256
    const val MIN_PASSWORD_LENGTH = 1
    const val STALE_AFTER_HOURS = 36

    /** 只接受 http/https 根地址；拒绝凭据、查询串和片段。 */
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

    /**
     * 远程目录统一成 `/a/b` 形式；空字符串表示根目录。拒绝 ..、查询串和控制字符，
     * 允许中文目录名（服务器自行决定是否接受）。
     */
    fun normalizeRemoteDir(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.length > MAX_REMOTE_DIR_LENGTH) return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return null
        if (trimmed.contains('?') || trimmed.contains('#') || trimmed.contains('\\')) return null
        if (trimmed.isEmpty() || trimmed == "/") return ""
        val segments = trimmed.split('/').filter(String::isNotEmpty)
        if (segments.isEmpty()) return ""
        if (segments.any { it == "." || it == ".." }) return null
        return segments.joinToString(separator = "/", prefix = "/")
    }

    fun normalizeUsername(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.length > MAX_USERNAME_LENGTH) return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return null
        return trimmed
    }

    fun normalizePassword(raw: String): String? {
        if (raw.isEmpty() || raw.length > MAX_PASSWORD_LENGTH) return null
        if (raw.any { it.code < 0x20 || it.code == 0x7f }) return null
        return raw
    }

    fun isValidHour(hour: Int): Boolean = hour in 0..23

    fun isValidMinute(minute: Int): Boolean = minute in 0..59

    fun folderSegments(remoteDir: String): List<String> =
        remoteDir.split('/').filter(String::isNotEmpty)

    fun fileName(now: ZonedDateTime): String {
        fun two(value: Int) = value.toString().padStart(2, '0')
        return "controlfree-backup-" +
            now.year +
            two(now.monthValue) +
            two(now.dayOfMonth) +
            "-" +
            two(now.hour) +
            two(now.minute) +
            two(now.second) +
            ".zip"
    }

    /** 下一次应该执行备份的时间；同一天已过点则顺延一个周期。 */
    fun nextRunAt(now: ZonedDateTime, config: WebDavBackupConfig): ZonedDateTime {
        var candidate = now
            .withHour(config.hour)
            .withMinute(config.minute)
            .withSecond(0)
            .withNano(0)
        if (config.frequency == BackupFrequency.DAILY) {
            if (!candidate.isAfter(now)) candidate = candidate.plusDays(1)
            return candidate
        }
        var daysAhead = (config.weekday.value - now.dayOfWeek.value + 7) % 7
        if (daysAhead == 0 && !candidate.isAfter(now)) daysAhead = 7
        return candidate.plusDays(daysAhead.toLong())
    }

    fun frequencyLabel(frequency: BackupFrequency): String = when (frequency) {
        BackupFrequency.DAILY -> "每天"
        BackupFrequency.WEEKLY -> "每周"
    }

    fun weekdayLabel(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }

    fun timeLabel(hour: Int, minute: Int): String =
        hour.toString().padStart(2, '0') + ":" + minute.toString().padStart(2, '0')
}

package com.example.controlfree.backup

import android.content.Context
import android.content.SharedPreferences
import java.time.DayOfWeek

internal data class WebDavBackupStatus(
    val lastAttemptAtMillis: Long = 0L,
    val lastSuccessAtMillis: Long = 0L,
    val lastMessage: String = "",
    val lastFileName: String = "",
    val lastSizeBytes: Long = 0L,
    val lastSucceeded: Boolean = false
)

/** WebDAV 备份的非敏感设置与最近一次结果；密码单独加密保存。 */
internal class WebDavBackupPreferences(context: Context) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun readConfig(): WebDavBackupConfig = synchronized(LOCK) {
        WebDavBackupConfig(
            enabled = preferences.getBoolean(KEY_ENABLED, false),
            baseUrl = preferences.getString(KEY_BASE_URL, "").orEmpty(),
            remoteDir = preferences.getString(KEY_REMOTE_DIR, WebDavBackupConfig.DEFAULT_REMOTE_DIR)
                .orEmpty(),
            username = preferences.getString(KEY_USERNAME, "").orEmpty(),
            frequency = BackupFrequency.fromStoredValue(
                preferences.getString(KEY_FREQUENCY, null)
            ),
            weekday = runCatching {
                DayOfWeek.valueOf(preferences.getString(KEY_WEEKDAY, null).orEmpty())
            }.getOrDefault(DayOfWeek.MONDAY),
            hour = preferences.getInt(KEY_HOUR, 3).takeIf(WebDavBackupRules::isValidHour) ?: 3,
            minute = preferences.getInt(KEY_MINUTE, 0)
                .takeIf(WebDavBackupRules::isValidMinute) ?: 0,
            wifiOnly = preferences.getBoolean(KEY_WIFI_ONLY, true)
        )
    }

    fun saveConfig(config: WebDavBackupConfig): Boolean = synchronized(LOCK) {
        try {
            preferences.edit()
                .putBoolean(KEY_ENABLED, config.enabled)
                .putString(KEY_BASE_URL, config.baseUrl)
                .putString(KEY_REMOTE_DIR, config.remoteDir)
                .putString(KEY_USERNAME, config.username)
                .putString(KEY_FREQUENCY, config.frequency.storedValue)
                .putString(KEY_WEEKDAY, config.weekday.name)
                .putInt(KEY_HOUR, config.hour)
                .putInt(KEY_MINUTE, config.minute)
                .putBoolean(KEY_WIFI_ONLY, config.wifiOnly)
                .commit()
        } catch (_: RuntimeException) {
            false
        }
    }

    fun readStatus(): WebDavBackupStatus = synchronized(LOCK) {
        WebDavBackupStatus(
            lastAttemptAtMillis = preferences.getLong(KEY_LAST_ATTEMPT_AT, 0L),
            lastSuccessAtMillis = preferences.getLong(KEY_LAST_SUCCESS_AT, 0L),
            lastMessage = preferences.getString(KEY_LAST_MESSAGE, "").orEmpty(),
            lastFileName = preferences.getString(KEY_LAST_FILE_NAME, "").orEmpty(),
            lastSizeBytes = preferences.getLong(KEY_LAST_SIZE_BYTES, 0L),
            lastSucceeded = preferences.getBoolean(KEY_LAST_SUCCEEDED, false)
        )
    }

    fun recordAttempt(atMillis: Long) {
        synchronized(LOCK) {
            preferences.edit().putLong(KEY_LAST_ATTEMPT_AT, atMillis).commit()
        }
    }

    fun recordSuccess(
        atMillis: Long,
        fileName: String,
        sizeBytes: Long,
        message: String
    ) {
        synchronized(LOCK) {
            preferences.edit()
                .putLong(KEY_LAST_ATTEMPT_AT, atMillis)
                .putLong(KEY_LAST_SUCCESS_AT, atMillis)
                .putString(KEY_LAST_MESSAGE, message)
                .putString(KEY_LAST_FILE_NAME, fileName)
                .putLong(KEY_LAST_SIZE_BYTES, sizeBytes)
                .putBoolean(KEY_LAST_SUCCEEDED, true)
                .commit()
        }
    }

    fun recordFailure(atMillis: Long, message: String) {
        synchronized(LOCK) {
            preferences.edit()
                .putLong(KEY_LAST_ATTEMPT_AT, atMillis)
                .putString(KEY_LAST_MESSAGE, message)
                .putBoolean(KEY_LAST_SUCCEEDED, false)
                .commit()
        }
    }

    companion object {
        private const val PREFERENCES_NAME = "control_free_webdav_backup"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_REMOTE_DIR = "remote_dir"
        private const val KEY_USERNAME = "username"
        private const val KEY_FREQUENCY = "frequency"
        private const val KEY_WEEKDAY = "weekday"
        private const val KEY_HOUR = "hour"
        private const val KEY_MINUTE = "minute"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_LAST_ATTEMPT_AT = "last_attempt_at"
        private const val KEY_LAST_SUCCESS_AT = "last_success_at"
        private const val KEY_LAST_MESSAGE = "last_message"
        private const val KEY_LAST_FILE_NAME = "last_file_name"
        private const val KEY_LAST_SIZE_BYTES = "last_size_bytes"
        private const val KEY_LAST_SUCCEEDED = "last_succeeded"
        private val LOCK = Any()
    }
}

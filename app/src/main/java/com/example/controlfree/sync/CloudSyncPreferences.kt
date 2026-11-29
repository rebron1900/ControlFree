package com.example.controlfree.sync

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

/**
 * 同步设置与最近一次运行结果。token 不在这里，见 [CloudSyncTokenStore]。
 */
internal class CloudSyncPreferences(context: Context) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun readConfig(): CloudSyncConfig = synchronized(LOCK) {
        CloudSyncConfig(
            enabled = preferences.getBoolean(KEY_ENABLED, false),
            baseUrl = preferences.getString(KEY_BASE_URL, null).orEmpty(),
            deviceId = preferences.getString(KEY_DEVICE_ID, null) ?: createDeviceId().also {
                preferences.edit().putString(KEY_DEVICE_ID, it).commit()
            },
            intervalMinutes = preferences.getInt(
                KEY_INTERVAL_MINUTES,
                CloudSyncConfigRules.DEFAULT_INTERVAL_MINUTES
            ),
            wifiOnly = preferences.getBoolean(KEY_WIFI_ONLY, false)
        )
    }

    /**
     * 保存设置。deviceId 是桶身份的一部分：一旦改变，旧 epoch 的桶元数据无法再复用，
     * 这里必须同时轮换 epoch，否则接收端会以 409 拒绝整批数据。
     */
    fun saveConfig(config: CloudSyncConfig): Boolean = synchronized(LOCK) {
        val previousDeviceId = preferences.getString(KEY_DEVICE_ID, null)
        val editor = preferences.edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_BASE_URL, config.baseUrl)
            .putString(KEY_DEVICE_ID, config.deviceId)
            .putInt(KEY_INTERVAL_MINUTES, config.intervalMinutes)
            .putBoolean(KEY_WIFI_ONLY, config.wifiOnly)
        if (previousDeviceId != null && previousDeviceId != config.deviceId) {
            editor.putString(KEY_EPOCH, UUID.randomUUID().toString())
        }
        editor.commit()
    }

    /** 一次安装内稳定；桶元数据不变就不需要轮换。 */
    fun epoch(): String = synchronized(LOCK) {
        preferences.getString(KEY_EPOCH, null) ?: UUID.randomUUID().toString().also {
            preferences.edit().putString(KEY_EPOCH, it).commit()
        }
    }

    fun recordAttempt(atMillis: Long) {
        preferences.edit()
            .putLong(KEY_LAST_ATTEMPT_AT, atMillis)
            .commit()
    }

    fun recordSuccess(atMillis: Long, eventCount: Int) {
        preferences.edit()
            .putString(KEY_LAST_STATUS, CloudSyncStatus.SUCCESS.name)
            .putString(KEY_LAST_MESSAGE, "已上传 $eventCount 条使用记录")
            .putLong(KEY_LAST_ATTEMPT_AT, atMillis)
            .putLong(KEY_LAST_SUCCESS_AT, atMillis)
            .putInt(KEY_LAST_EVENT_COUNT, eventCount)
            .commit()
    }

    fun recordStatus(status: CloudSyncStatus, message: String, atMillis: Long) {
        preferences.edit()
            .putString(KEY_LAST_STATUS, status.name)
            .putString(KEY_LAST_MESSAGE, message)
            .putLong(KEY_LAST_ATTEMPT_AT, atMillis)
            .commit()
    }

    fun readStatus(): CloudSyncStatusSnapshot = synchronized(LOCK) {
        CloudSyncStatusSnapshot(
            status = CloudSyncStatus.fromName(preferences.getString(KEY_LAST_STATUS, null)),
            message = preferences.getString(KEY_LAST_MESSAGE, null).orEmpty(),
            lastAttemptAtMillis = preferences.getLong(KEY_LAST_ATTEMPT_AT, 0L),
            lastSuccessAtMillis = preferences.getLong(KEY_LAST_SUCCESS_AT, 0L),
            lastEventCount = preferences.getInt(KEY_LAST_EVENT_COUNT, 0)
        )
    }

    private fun createDeviceId(): String =
        "android-" + UUID.randomUUID().toString().replace("-", "").take(8)

    companion object {
        private const val PREFERENCES_NAME = "control_free_cloud_sync"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_EPOCH = "epoch"
        private const val KEY_INTERVAL_MINUTES = "interval_minutes"
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val KEY_LAST_STATUS = "last_status"
        private const val KEY_LAST_MESSAGE = "last_message"
        private const val KEY_LAST_ATTEMPT_AT = "last_attempt_at"
        private const val KEY_LAST_SUCCESS_AT = "last_success_at"
        private const val KEY_LAST_EVENT_COUNT = "last_event_count"
        private val LOCK = Any()
    }
}
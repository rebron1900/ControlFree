package com.example.controlfree.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.controlfree.data.UsageStatsRepository
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class CloudSyncEngine(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = CloudSyncPreferences(appContext)
    private val tokenStore = CloudSyncTokenStore.getInstance(appContext)
    private val client = CloudSyncClient()

    suspend fun run(): CloudSyncRunReport = mutex.withLock {
        withContext(Dispatchers.IO) { runLocked() }
    }

    private fun runLocked(): CloudSyncRunReport {
        val now = System.currentTimeMillis()
        val config = preferences.readConfig()
        if (!config.enabled) {
            return report(CloudSyncStatus.DISABLED, "云同步未启用", now)
        }
        val baseUrl = CloudSyncConfigRules.normalizeBaseUrl(config.baseUrl)
            ?: return report(CloudSyncStatus.INVALID_CONFIG, "云服务地址无效，请填写 http(s) 根地址", now)
        val deviceId = CloudSyncConfigRules.normalizeDeviceId(config.deviceId)
            ?: return report(CloudSyncStatus.INVALID_CONFIG, "设备 ID 只能包含字母、数字和 . _ : -", now)
        val token = when (val result = tokenStore.read()) {
            is CloudSyncTokenReadResult.Available -> result.token
            CloudSyncTokenReadResult.Missing ->
                return report(CloudSyncStatus.NOT_CONFIGURED, "尚未保存接收端 token", now)
            CloudSyncTokenReadResult.StorageUnavailable ->
                return report(CloudSyncStatus.STORAGE_UNAVAILABLE, "token 读取失败，请重新保存", now)
        }
        if (config.wifiOnly && !isUnmeteredNetwork()) {
            return report(CloudSyncStatus.WIFI_ONLY, "已设置为仅在 Wi-Fi 下上传", now)
        }

        val overview = try {
            UsageStatsRepository(appContext).loadOverview(nowMillis = now)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SecurityException) {
            return report(CloudSyncStatus.USAGE_ACCESS_DENIED, "未授予“使用情况访问”权限", now)
        } catch (_: RuntimeException) {
            return report(CloudSyncStatus.USAGE_ACCESS_DENIED, "读取使用记录失败，请检查权限", now)
        }

        val events = try {
            CloudSyncPayloadBuilder.build(overview, now)
        } catch (_: RuntimeException) {
            return report(CloudSyncStatus.INVALID_CONFIG, "使用记录整理失败", now)
        }
        preferences.recordAttempt(now)
        if (events.isEmpty()) {
            preferences.recordSuccess(now, 0)
            return CloudSyncRunReport(CloudSyncStatus.SUCCESS, "没有需要上传的使用记录", 0)
        }

        val effectiveConfig = config.copy(baseUrl = baseUrl, deviceId = deviceId)
        val epoch = preferences.epoch()
        var sent = 0
        CloudSyncPayloadBuilder.chunk(events).forEach { chunk ->
            val batch = CloudSyncBatch(
                epoch = epoch,
                batchId = UUID.randomUUID().toString(),
                bucket = CloudSyncBucket(
                    id = CloudSyncPayloadBuilder.bucketId(deviceId),
                    hostname = deviceId,
                    events = chunk
                )
            )
            when (val result = client.send(
                endpoint = effectiveConfig.batchEndpoint,
                deviceId = deviceId,
                token = token,
                body = CloudSyncJson.encode(batch)
            )) {
                CloudSyncSendResult.Success -> sent += chunk.size
                CloudSyncSendResult.Unauthorized ->
                    return report(CloudSyncStatus.AUTH_FAILED, "接收端拒绝了 token（HTTP 401/403）", now)
                CloudSyncSendResult.Conflict ->
                    return report(
                        CloudSyncStatus.CONFLICT,
                        "接收端报告身份或 revision 冲突，请检查设备 ID 是否与服务器一致",
                        now
                    )
                is CloudSyncSendResult.Rejected ->
                    return report(
                        CloudSyncStatus.SERVER_REJECTED,
                        "接收端拒绝了本次上传（HTTP ${result.statusCode}）",
                        now
                    )
                is CloudSyncSendResult.Retryable ->
                    return report(
                        CloudSyncStatus.SERVER_UNAVAILABLE,
                        "接收端暂时不可用（HTTP ${result.statusCode}）",
                        now
                    )
                CloudSyncSendResult.NetworkUnavailable ->
                    return report(CloudSyncStatus.NETWORK, "网络不可用，稍后自动重试", now)
            }
        }
        preferences.recordSuccess(now, sent)
        return CloudSyncRunReport(CloudSyncStatus.SUCCESS, "已上传 $sent 条使用记录", sent)
    }

    private fun report(status: CloudSyncStatus, message: String, atMillis: Long): CloudSyncRunReport {
        preferences.recordStatus(status, message, atMillis)
        return CloudSyncRunReport(status, message)
    }

    private fun isUnmeteredNetwork(): Boolean {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private companion object {
        val mutex = Mutex()
    }
}
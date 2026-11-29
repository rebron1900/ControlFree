package com.example.controlfree.sync

internal enum class CloudSyncStatus {
    NEVER,
    SUCCESS,
    DISABLED,
    NOT_CONFIGURED,
    INVALID_CONFIG,
    USAGE_ACCESS_DENIED,
    WIFI_ONLY,
    NETWORK,
    AUTH_FAILED,
    CONFLICT,
    SERVER_REJECTED,
    SERVER_UNAVAILABLE,
    STORAGE_UNAVAILABLE;

    companion object {
        fun fromName(value: String?): CloudSyncStatus =
            entries.firstOrNull { it.name == value } ?: NEVER
    }
}

internal data class CloudSyncStatusSnapshot(
    val status: CloudSyncStatus,
    val message: String,
    val lastAttemptAtMillis: Long,
    val lastSuccessAtMillis: Long,
    val lastEventCount: Int
) {
    val hasSucceeded: Boolean
        get() = lastSuccessAtMillis > 0L
}

internal data class CloudSyncEvent(
    val id: Long,
    val startMillis: Long,
    val revision: Long,
    val timestamp: String,
    val durationSeconds: Long,
    val app: String,
    val className: String,
    val packageName: String
)

internal data class CloudSyncBucket(
    val id: String,
    val hostname: String,
    val events: List<CloudSyncEvent>
)

internal data class CloudSyncBatch(
    val epoch: String,
    val batchId: String,
    val bucket: CloudSyncBucket
)

internal sealed interface CloudSyncSendResult {
    data object Success : CloudSyncSendResult
    data object Unauthorized : CloudSyncSendResult
    data object Conflict : CloudSyncSendResult
    data class Rejected(val statusCode: Int) : CloudSyncSendResult
    data class Retryable(val statusCode: Int) : CloudSyncSendResult
    data object NetworkUnavailable : CloudSyncSendResult
}

internal data class CloudSyncRunReport(
    val status: CloudSyncStatus,
    val message: String,
    val eventCount: Int = 0
) {
    val retryable: Boolean
        get() = status == CloudSyncStatus.NETWORK ||
            status == CloudSyncStatus.SERVER_UNAVAILABLE
}
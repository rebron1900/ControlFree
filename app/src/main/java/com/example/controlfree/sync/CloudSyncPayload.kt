package com.example.controlfree.sync

import com.example.controlfree.data.UsageOverview
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 把 ControlFree 的“每 App 每日使用会话”映射成 ActivityWatch 的 window 事件。
 *
 * 接收端按 (device, epoch, bucket, event_id) 幂等保存，所以这里必须让同一段会话在多次
 * 同步里得到相同的 id：
 *  - id = SHA-256(package|start|label) 的低 63 位；App 改名会得到新 id，避免 revision 冲突。
 *  - revision = 1 + 会话整秒时长；会话继续变长时 revision 单调增长，重复上报同一份内容
 *    则是同 revision + 同摘要，接收端直接幂等接受。
 *  - duration 只发整秒，保证 revision 与内容变化保持一致。
 */
internal object CloudSyncPayloadBuilder {
    // 官方的 aw-android 使用 aw-watcher-android_<host> + type=currentwindow；
    // aw-webui 会把这个前缀识别成 Android 时间线，不会要求配套的 AFK 桶。
    const val BUCKET_PREFIX = "aw-watcher-android"
    const val BUCKET_TYPE = "currentwindow"
    const val BUCKET_CLIENT = "controlfree-android"
    const val MAX_EVENTS_PER_BATCH = 1_000
    private const val MAX_LABEL_LENGTH = 200

    fun bucketId(deviceId: String): String = "${BUCKET_PREFIX}_$deviceId"

    fun build(
        overview: UsageOverview,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<CloudSyncEvent> {
        if (nowMillis <= 0L) return emptyList()
        val formatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        val built = ArrayList<CloudSyncEvent>()
        overview.appDetailsByPackage.values.forEach { details ->
            val packageName = details.packageName
            val label = details.label.trim().ifEmpty { packageName }.take(MAX_LABEL_LENGTH)
            details.days.forEach { day ->
                day.sessions.forEach { session ->
                    val start = session.startMillis
                    if (start <= 0L || start >= nowMillis) return@forEach
                    val end = session.endMillis.coerceAtMost(nowMillis)
                    if (end <= start) return@forEach
                    val durationSeconds = (end - start) / 1_000L
                    val id = eventId(packageName, start, label)
                    built += CloudSyncEvent(
                        id = id,
                        startMillis = start,
                        revision = durationSeconds + 1L,
                        timestamp = Instant.ofEpochMilli(start)
                            .atZone(zoneId)
                            .format(formatter),
                        durationSeconds = durationSeconds,
                        app = label,
                        className = packageName,
                        packageName = packageName
                    )
                }
            }
        }
        // 同一会话可能因系统事件窗口重叠被重复生成；按 id 合并，保留 revision 更大（更完整）的那条。
        val unique = LinkedHashMap<Long, CloudSyncEvent>(built.size)
        built.sortedWith(compareBy<CloudSyncEvent> { it.startMillis }.thenBy { it.id })
            .forEach { event ->
                val previous = unique[event.id]
                if (previous == null || event.revision > previous.revision) {
                    unique[event.id] = event
                }
            }
        return unique.values.toList()
    }

    fun chunk(events: List<CloudSyncEvent>): List<List<CloudSyncEvent>> =
        events.chunked(MAX_EVENTS_PER_BATCH)

    internal fun eventId(packageName: String, startMillis: Long, label: String): Long {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$packageName|$startMillis|$label".toByteArray(Charsets.UTF_8))
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (digest[index].toLong() and 0xFFL)
        }
        return (value and Long.MAX_VALUE).takeIf { it != 0L } ?: 1L
    }
}

/**
 * 手写 JSON，避免为一条固定协议引入序列化依赖；转义规则单独可测。
 */
internal object CloudSyncJson {
    fun encode(batch: CloudSyncBatch): String {
        val out = StringBuilder(256 + batch.bucket.events.size * 160)
        out.append("{\"protocol\":1,\"epoch\":\"").append(escape(batch.epoch))
            .append("\",\"batch_id\":\"").append(escape(batch.batchId))
            .append("\",\"buckets\":[{\"id\":\"").append(escape(batch.bucket.id))
            .append("\",\"metadata\":{\"type\":\"")
            .append(CloudSyncPayloadBuilder.BUCKET_TYPE)
            .append("\",\"client\":\"")
            .append(CloudSyncPayloadBuilder.BUCKET_CLIENT)
            .append("\",\"hostname\":\"").append(escape(batch.bucket.hostname))
            .append("\"},\"events\":[")
        batch.bucket.events.forEachIndexed { index, event ->
            if (index > 0) out.append(',')
            out.append("{\"id\":").append(event.id)
                .append(",\"revision\":").append(event.revision)
                .append(",\"event\":{\"timestamp\":\"").append(escape(event.timestamp))
                .append("\",\"duration\":").append(event.durationSeconds)
                .append(",\"data\":{\"app\":\"").append(escape(event.app))
                .append("\",\"package\":\"").append(escape(event.packageName))
                .append("\",\"classname\":\"").append(escape(event.className))
                .append("\"}}}")
        }
        out.append("]}]}")
        return out.toString()
    }

    internal fun escape(value: String): String {
        val out = StringBuilder(value.length + 8)
        value.forEach { character ->
            when (character) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                else -> if (character.code < 0x20) {
                    out.append(String.format(Locale.ROOT, "\\u%04x", character.code))
                } else {
                    out.append(character)
                }
            }
        }
        return out.toString()
    }
}
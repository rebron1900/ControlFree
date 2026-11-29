package com.example.controlfree.sync

import com.example.controlfree.data.AppUsageDayDetails
import com.example.controlfree.data.AppUsageDetails
import com.example.controlfree.data.AppUsageSession
import com.example.controlfree.data.AppUsageSessionDetailCompleteness
import com.example.controlfree.data.UsageOverview
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncPayloadBuilderTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 11, 29)
    private val start = Instant.parse("2026-11-29T02:00:00Z").toEpochMilli()

    @Test
    fun `使用会话被映射为带稳定 id 和秒级 revision 的 window 事件`() {
        val overview = overview(
            listOf(
                AppUsageSession(start, start + 90_000L),
                AppUsageSession(start + 120_000L, start + 121_500L)
            ),
            label = "示例应用"
        )

        val events = CloudSyncPayloadBuilder.build(overview, start + 600_000L, zone)

        assertEquals(2, events.size)
        assertEquals("2026-11-29T10:00:00+08:00", events[0].timestamp)
        assertEquals(90L, events[0].durationSeconds)
        assertEquals(91L, events[0].revision)
        assertEquals("示例应用", events[0].app)
        assertEquals("com.example.app", events[0].packageName)
        assertEquals(1L, events[1].durationSeconds)
        assertEquals(2L, events[1].revision)
        assertEquals(
            CloudSyncPayloadBuilder.eventId("com.example.app", start, "示例应用"),
            events[0].id
        )
    }

    @Test
    fun `同一会话重复出现时保留更完整的版本`() {
        val overview = overview(
            listOf(
                AppUsageSession(start, start + 5_000L),
                AppUsageSession(start, start + 8_000L)
            ),
            label = "示例应用"
        )

        val events = CloudSyncPayloadBuilder.build(overview, start + 600_000L, zone)

        assertEquals(1, events.size)
        assertEquals(8L, events[0].durationSeconds)
        assertEquals(9L, events[0].revision)
    }

    @Test
    fun `零长度、未来和已结束的异常会话被跳过`() {
        val overview = overview(
            listOf(
                AppUsageSession(start, start),
                AppUsageSession(start + 900_000L, start + 960_000L)
            ),
            label = "示例应用"
        )

        val events = CloudSyncPayloadBuilder.build(overview, start + 100_000L, zone)

        assertTrue(events.isEmpty())
    }

    @Test
    fun `App 改名会生成新的稳定 id 而不是复用 revision`() {
        val a = CloudSyncPayloadBuilder.eventId("com.example.app", start, "旧名字")
        val b = CloudSyncPayloadBuilder.eventId("com.example.app", start, "新名字")
        assertFalse(a == b)
        assertEquals(a, CloudSyncPayloadBuilder.eventId("com.example.app", start, "旧名字"))
    }

    @Test
    fun `事件按时间排序并按一千条切批`() {
        val sessions = (0 until 1_001).map { index ->
            AppUsageSession(start + index * 2_000L, start + index * 2_000L + 1_000L)
        }
        val overview = overview(sessions, label = "批量")

        val events = CloudSyncPayloadBuilder.build(overview, start + 3_000_000L, zone)
        val chunks = CloudSyncPayloadBuilder.chunk(events)

        assertEquals(1_001, events.size)
        assertEquals(listOf(1_000, 1), chunks.map { it.size })
        assertTrue(events.zipWithNext().all { (left, right) -> left.startMillis <= right.startMillis })
    }

    @Test
    fun `JSON 包含接收端要求的协议字段并正确转义`() {
        val event = CloudSyncEvent(
            id = 42L,
            startMillis = start,
            revision = 7L,
            timestamp = "2026-11-29T10:00:00+08:00",
            durationSeconds = 6L,
            app = "A\"B",
            className = "A\"B",
            packageName = "com.example.app"
        )
        val batch = CloudSyncBatch(
            epoch = "epoch-1",
            batchId = "batch-1",
            bucket = CloudSyncBucket(
                id = "aw-watcher-android_android-phone",
                hostname = "android-phone",
                events = listOf(event)
            )
        )

        val json = CloudSyncJson.encode(batch)

        assertTrue(json.startsWith("{\"protocol\":1,\"epoch\":\"epoch-1\",\"batch_id\":\"batch-1\""))
        assertTrue(json.contains("\"type\":\"currentwindow\""))
        assertTrue(json.contains("\"client\":\"controlfree-android\""))
        assertTrue(json.contains("\"hostname\":\"android-phone\""))
        assertTrue(json.contains("\"app\":\"A\\\"B\""))
        assertTrue(json.contains("\"classname\":\"A\\\"B\""))
        assertTrue(json.contains("\"package\":\"com.example.app\""))
        assertTrue(json.contains("\"duration\":6"))
        assertTrue(json.endsWith("]}]}"))
    }

    @Test
    fun `控制字符被转义为 JSON 合法形式`() {
        assertEquals("a\\nb\\tc", CloudSyncJson.escape("a\nb\tc"))
        assertEquals("\\u0001", CloudSyncJson.escape("\u0001"))
    }

    @Test
    fun `本机凭证是 43 位 URL-safe 随机串`() {
        val first = CloudSyncTokens.generate()
        val second = CloudSyncTokens.generate()
        assertEquals(43, first.length)
        assertEquals(43, second.length)
        assertTrue(first != second)
        assertTrue(first.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    private fun overview(
        sessions: List<AppUsageSession>,
        label: String
    ): UsageOverview {
        val foreground = sessions.sumOf { it.durationMillis }
        val details = AppUsageDetails(
            packageName = "com.example.app",
            label = label,
            days = listOf(
                AppUsageDayDetails(
                    date = day,
                    foregroundMillis = foreground,
                    sessions = sessions,
                    sessionDetailCompleteness = AppUsageSessionDetailCompleteness.COMPLETE
                )
            )
        )
        return UsageOverview(
            todayApps = emptyList(),
            lastSevenDays = emptyList(),
            appDetailsByPackage = mapOf(details.packageName to details)
        )
    }
}
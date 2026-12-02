package com.example.controlfree.backup

import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebDavBackupRulesTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun `服务器地址只接受 http 或 https 根地址`() {
        assertEquals(
            "https://dav.example.com/remote.php/dav/files/me",
            WebDavBackupRules.normalizeBaseUrl(
                "https://dav.example.com/remote.php/dav/files/me/"
            )
        )
        assertNull(WebDavBackupRules.normalizeBaseUrl("ftp://dav.example.com"))
        assertNull(WebDavBackupRules.normalizeBaseUrl("https://user:pass@dav.example.com"))
        assertNull(WebDavBackupRules.normalizeBaseUrl("https://dav.example.com/?x=1"))
        assertNull(WebDavBackupRules.normalizeBaseUrl(""))
    }

    @Test
    fun `远程目录统一成斜杠开头且拒绝越界`() {
        assertEquals("/ControlFree", WebDavBackupRules.normalizeRemoteDir("ControlFree/"))
        assertEquals("/备份/手机", WebDavBackupRules.normalizeRemoteDir(" //备份//手机/ "))
        assertEquals("", WebDavBackupRules.normalizeRemoteDir("/"))
        assertEquals("", WebDavBackupRules.normalizeRemoteDir(""))
        assertNull(WebDavBackupRules.normalizeRemoteDir("/a/../b"))
        assertNull(WebDavBackupRules.normalizeRemoteDir("/a?b"))
    }

    @Test
    fun `每天备份在当天时刻已过时顺延到明天`() {
        val config = WebDavBackupConfig(
            frequency = BackupFrequency.DAILY,
            hour = 3,
            minute = 0
        )
        val before = ZonedDateTime.of(2026, 12, 2, 2, 30, 0, 0, zone)
        val after = ZonedDateTime.of(2026, 12, 2, 4, 0, 0, 0, zone)

        assertEquals(
            ZonedDateTime.of(2026, 12, 2, 3, 0, 0, 0, zone),
            WebDavBackupRules.nextRunAt(before, config)
        )
        assertEquals(
            ZonedDateTime.of(2026, 12, 3, 3, 0, 0, 0, zone),
            WebDavBackupRules.nextRunAt(after, config)
        )
    }

    @Test
    fun `每周备份按星期几计算下一次`() {
        val config = WebDavBackupConfig(
            frequency = BackupFrequency.WEEKLY,
            weekday = DayOfWeek.FRIDAY,
            hour = 9,
            minute = 30
        )
        val wednesday = ZonedDateTime.of(2026, 12, 2, 10, 0, 0, 0, zone)

        assertEquals(
            ZonedDateTime.of(2026, 12, 4, 9, 30, 0, 0, zone),
            WebDavBackupRules.nextRunAt(wednesday, config)
        )
    }

    @Test
    fun `同一天同一时刻已过则顺延一周`() {
        val config = WebDavBackupConfig(
            frequency = BackupFrequency.WEEKLY,
            weekday = DayOfWeek.WEDNESDAY,
            hour = 9,
            minute = 0
        )
        val wednesdayAfter = ZonedDateTime.of(2026, 12, 2, 10, 0, 0, 0, zone)

        assertEquals(
            ZonedDateTime.of(2026, 12, 9, 9, 0, 0, 0, zone),
            WebDavBackupRules.nextRunAt(wednesdayAfter, config)
        )
    }

    @Test
    fun `文件名含日期时间且以 zip 结尾`() {
        val time = ZonedDateTime.of(2026, 12, 2, 16, 5, 9, 0, zone)
        assertEquals("controlfree-backup-20261202-160509.zip", WebDavBackupRules.fileName(time))
    }

    @Test
    fun `目录分段忽略空段`() {
        assertEquals(
            listOf("备份", "手机"),
            WebDavBackupRules.folderSegments("/备份//手机")
        )
    }

    @Test
    fun `密码不接受空值和控制字符`() {
        assertEquals("p@ss word", WebDavBackupRules.normalizePassword("p@ss word"))
        assertNull(WebDavBackupRules.normalizePassword(""))
        assertNull(WebDavBackupRules.normalizePassword("line\nbreak"))
        assertNull(WebDavBackupRules.normalizePassword("a".repeat(257)))
    }
}

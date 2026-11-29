package com.example.controlfree.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncConfigTest {
    @Test
    fun `HTTPS 与 HTTP 根地址被规范为无尾斜杠`() {
        assertEquals(
            "https://aw.example.com",
            CloudSyncConfigRules.normalizeBaseUrl(" https://aw.example.com/ ")
        )
        assertEquals(
            "http://192.168.1.20:8443",
            CloudSyncConfigRules.normalizeBaseUrl("http://192.168.1.20:8443///")
        )
        assertEquals(
            "https://example.com/awcs",
            CloudSyncConfigRules.normalizeBaseUrl("https://example.com/awcs/")
        )
    }

    @Test
    fun `非 http 地址与带凭据或查询串的地址被拒绝`() {
        assertNull(CloudSyncConfigRules.normalizeBaseUrl("ftp://example.com"))
        assertNull(CloudSyncConfigRules.normalizeBaseUrl("https://user:" + "pwd" + "@example.com"))
        assertNull(CloudSyncConfigRules.normalizeBaseUrl("https://example.com/?token=1"))
        assertNull(CloudSyncConfigRules.normalizeBaseUrl("https://example.com/#frag"))
        assertNull(CloudSyncConfigRules.normalizeBaseUrl("example.com"))
        assertNull(CloudSyncConfigRules.normalizeBaseUrl(""))
    }

    @Test
    fun `设备 ID 只接受接收端可用的字符`() {
        assertEquals("android-phone", CloudSyncConfigRules.normalizeDeviceId(" android-phone "))
        assertNull(CloudSyncConfigRules.normalizeDeviceId("android phone"))
        assertNull(CloudSyncConfigRules.normalizeDeviceId("android_phone"))
        assertNull(CloudSyncConfigRules.normalizeDeviceId("a"))
    }

    @Test
    fun `上传周期允许任意 15 到 1440 分钟`() {
        assertTrue(CloudSyncConfigRules.isValidInterval(15))
        assertTrue(CloudSyncConfigRules.isValidInterval(37))
        assertTrue(CloudSyncConfigRules.isValidInterval(1_440))
        assertTrue(!CloudSyncConfigRules.isValidInterval(14))
        assertTrue(!CloudSyncConfigRules.isValidInterval(1_441))
    }

    
    fun `token 至少 32 个可见字符`() {
        assertEquals("a".repeat(32), CloudSyncConfigRules.normalizeToken("a".repeat(32)))
        assertNull(CloudSyncConfigRules.normalizeToken("a".repeat(31)))
        assertNull(CloudSyncConfigRules.normalizeToken("a".repeat(16) + " " + "b".repeat(16)))
    }
}
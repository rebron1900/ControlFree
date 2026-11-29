package com.example.controlfree.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiServiceConfigTest {
    @Test
    fun `默认 DeepSeek 地址拼出聊天与模型列表端点`() {
        val config = AiServiceConfig()
        assertEquals("https://api.deepseek.com/chat/completions", config.chatEndpoint)
        assertEquals("https://api.deepseek.com/models", config.modelsEndpoint)
        assertTrue(!config.isCustom)
    }

    @Test
    fun `带 v1 的自定义地址保留路径`() {
        val config = AiServiceConfig("http://192.168.1.2:1234/v1", "qwen2.5")
        assertEquals("http://192.168.1.2:1234/v1/chat/completions", config.chatEndpoint)
        assertEquals("http://192.168.1.2:1234/v1/models", config.modelsEndpoint)
        assertTrue(config.isCustom)
    }

    @Test
    fun `完整端点不会重复拼接`() {
        val chat = AiServiceConfig("https://proxy.example.com/v1/chat/completions", "m")
        assertEquals("https://proxy.example.com/v1/chat/completions", chat.chatEndpoint)
        assertEquals("https://proxy.example.com/v1/models", chat.modelsEndpoint)

        val models = AiServiceConfig("https://proxy.example.com/v1/models", "m")
        assertEquals("https://proxy.example.com/v1/models", models.modelsEndpoint)
        assertEquals("https://proxy.example.com/v1/chat/completions", models.chatEndpoint)
    }

    @Test
    fun `拒绝非 http 凭据查询串和空白模型`() {
        assertNull(AiServiceConfig.normalizeBaseUrl("ftp://example.com"))
        assertNull(AiServiceConfig.normalizeBaseUrl("https://user:pass@example.com"))
        assertNull(AiServiceConfig.normalizeBaseUrl("https://example.com/?x=1"))
        assertNull(AiServiceConfig.normalizeModel(""))
        assertNull(AiServiceConfig.normalizeModel("has space"))
        assertEquals("gpt-4o-mini", AiServiceConfig.normalizeModel(" gpt-4o-mini "))
    }
}
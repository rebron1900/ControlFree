package com.example.controlfree.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiRequestRetryPolicyTest {
    @Test
    fun `字段不兼容的 400 与 422 才重试精简请求`() {
        val body = """{"model":"m","response_format":{"type":"json_object"}}"""

        assertTrue(AiRequestRetryPolicy.shouldRetryRelaxed(400, body))
        assertTrue(AiRequestRetryPolicy.shouldRetryRelaxed(422, body))
        assertFalse(AiRequestRetryPolicy.shouldRetryRelaxed(401, body))
        assertFalse(AiRequestRetryPolicy.shouldRetryRelaxed(429, body))
        assertFalse(AiRequestRetryPolicy.shouldRetryRelaxed(500, body))
        assertFalse(
            AiRequestRetryPolicy.shouldRetryRelaxed(
                400,
                """{"model":"m","messages":[]}"""
            )
        )
    }

    @Test
    fun `带 thinking 的请求也按字段不兼容处理`() {
        assertTrue(
            AiRequestRetryPolicy.shouldRetryRelaxed(
                400,
                """{"model":"m","thinking":{"type":"disabled"}}"""
            )
        )
    }
}

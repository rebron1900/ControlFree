package com.example.controlfree.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiApiKeyValidatorTest {
    @Test
    fun `合法密钥允许去除复制产生的首尾空格`() {
        assertEquals("sk-abcdefghijklmnop", AiApiKeyValidator.normalize("  sk-abcdefghijklmnop  "))
        assertEquals("ollama", AiApiKeyValidator.normalize(" ollama "))
    }

    @Test
    fun `拒绝空白与控制字符`() {
        assertNull(AiApiKeyValidator.normalize(""))
        assertNull(AiApiKeyValidator.normalize("abc"))
        assertNull(AiApiKeyValidator.normalize("sk-test-key-1234\r\nInjected"))
        assertNull(AiApiKeyValidator.normalize("has space"))
    }
}

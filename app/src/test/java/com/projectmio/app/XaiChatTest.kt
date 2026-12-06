package com.projectmio.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XaiChatTest {
    @Test fun requestCarriesSystemHistoryAndUserTurn() {
        val req = XaiChat.chatRequest("be kind", listOf(Exchange("hi", "hello")), "how are you", "xai-TESTKEY-not-real")
        assertEquals(XaiChat.URL, req.url)
        assertEquals("Bearer xai-TESTKEY-not-real", req.headers["Authorization"])
        val msgs = JSONObject(req.body).getJSONArray("messages")
        assertEquals(4, msgs.length())
        assertEquals("system", msgs.getJSONObject(0).getString("role"))
        assertEquals("how are you", msgs.getJSONObject(3).getString("content"))
    }

    @Test fun parseReadsTextAndCostsCachedTokensCheaper() {
        val body = """{"model":"grok-4.3","choices":[{"message":{"content":" hey "}}],"usage":{"prompt_tokens":1000,"completion_tokens":100,"prompt_tokens_details":{"cached_tokens":800}}}"""
        val r = XaiChat.parse(body, 12)
        assertEquals("hey", r.text)
        assertEquals(800, r.cachedTokens)
        assertTrue(r.costUsd < XaiChat.costUsd(1000, 100, 0))
    }

    @Test fun keyIsNeverBakedAndSanitizedInErrors() {
        assertEquals("", BuildConfig.XAI_KEY)
        assertEquals("", XaiChat.keyFor("not-a-key"))
        assertFalse(XaiChat.sanitize("Authorization: Bearer abcdefghijkl").contains("abcdefghijkl"))
        assertFalse(XaiChat.sanitize("bad key xai-abcdefghijklmnop").contains("abcdefghijklmnop"))
    }

    @Test fun proxyUrlsAreBuiltFromTheConfiguredBase() {
        assertFalse(ProxyConfig.ready("https://proxy.example.invalid"))
        assertTrue(ProxyConfig.ready("https://proxy.mydomain.test/"))
        assertEquals("https://p.test/v1/chat/completions", ProxyConfig.chatUrl("https://p.test/"))
    }
}

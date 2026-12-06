package com.projectmio.app

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class PlayIntegrityTest {
    @After fun reset() { PlayIntegrity.token = ""; PlayIntegrity.provider = { PlayIntegrity.requestFromPlay(it) } }

    @Test fun headersOmitIntegrityUntilATokenIsSet() {
        PlayIntegrity.token = ""
        val h = ProxyConfig.headers("11111111-2222-3333-4444-555555555555")
        assertEquals("11111111-2222-3333-4444-555555555555", h[ProxyConfig.INSTALL_HEADER])
        assertFalse(h.containsKey(ProxyConfig.INTEGRITY_HEADER))
        PlayIntegrity.token = "  tok-" + "x".repeat(40) + "  "
        val h2 = ProxyConfig.headers("11111111-2222-3333-4444-555555555555")
        assertEquals("tok-" + "x".repeat(40), h2[ProxyConfig.INTEGRITY_HEADER])
        assertEquals("still overridable per call", "explicit", ProxyConfig.headers("11111111-2222-3333-4444-555555555555", "explicit")[ProxyConfig.INTEGRITY_HEADER])
    }

    @Test fun refreshUsesTheProviderAndSurvivesAMissingLibrary() {
        assertFalse("this JVM test does not ship the Play library", PlayIntegrity.libraryPresent())
        assertNull(PlayIntegrity.requestFromPlay("nonce"))
        PlayIntegrity.provider = { n -> "token-for-$n".padEnd(32, 'x') }
        PlayIntegrity.refresh("abc")
        assertEquals("token-for-abc".padEnd(32, 'x'), PlayIntegrity.token)
        PlayIntegrity.provider = { error("boom") }
        PlayIntegrity.refresh("x")
        assertEquals("a throwing provider fails closed (no token, no crash)", "", PlayIntegrity.token)
        PlayIntegrity.provider = { PlayIntegrity.requestFromPlay(it) }
        PlayIntegrity.refresh("n")
        assertEquals("", PlayIntegrity.token)
    }
}

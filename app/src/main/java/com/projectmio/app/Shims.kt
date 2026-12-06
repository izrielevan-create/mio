package com.projectmio.app

/**
 * Small neutral stand-ins for pieces of the full app that are not part of this public source tree
 * (the private persona/prompt layer, reply-tag parsing, and the proxy URL helper).
 */

/** One chat turn: what the user said and what the companion replied. */
data class Exchange(val user: String, val reply: String, val at: Long = System.currentTimeMillis())

/** Placeholder persona base used by the Bond Journal's persona-pin feature. Supply your own persona text. */
object PersonaBase {
    const val DEFAULT_LOCATION = "your city"
    fun base(location: String): String {
        val where = location.trim().ifBlank { DEFAULT_LOCATION }
        return "You are a friendly companion who lives in $where. (Placeholder persona: replace with your own character text.)"
    }
}

/** Minimal reply parsing: the public tree keeps replies as plain text. */
data class ParsedReply(val text: String)
object Tags {
    private val AFFINITY = Regex("""[\[(]\s*(?:affinity|aff|affection)\s*[:=]?\s*([+\-−]?\s*\d{1,3})\s*[\])]""", RegexOption.IGNORE_CASE)
    fun parse(raw: String): ParsedReply = ParsedReply(AFFINITY.replace(raw, "").replace(Regex("""[ \t]{2,}"""), " ").trim())
}

object Kaomoji {
    private val FACE = Regex("""[(（][^()（）\nA-Za-z]{2,24}[)）]""")
    fun count(text: String): Int = FACE.findAll(text).count()
}

/** Where the app talks to your own proxy (server/proxy). The provider key stays on the server. */
object ProxyConfig {
    const val INSTALL_HEADER = "X-Mio-Install"
    const val INTEGRITY_HEADER = PlayIntegrity.HEADER
    fun headers(installId: String, integrity: String = PlayIntegrity.token) = buildMap {
        put(INSTALL_HEADER, installId)
        put("Content-Type", "application/json")
        if (integrity.isNotBlank()) put(INTEGRITY_HEADER, integrity)
    }
    fun ready(proxyUrl: String) = proxyUrl.trim().startsWith("https://") && !proxyUrl.contains("example.invalid")
    fun chatUrl(proxyUrl: String) = proxyUrl.trim().trimEnd('/') + "/v1/chat/completions"
    fun summaryUrl(proxyUrl: String) = proxyUrl.trim().trimEnd('/') + "/v1/journal/summary"
    fun ttsUrl(proxyUrl: String) = proxyUrl.trim().trimEnd('/') + "/v1/tts"
    fun reportUrl(proxyUrl: String, reportUrl: String) = reportUrl.trim().ifBlank { if (proxyUrl.isBlank()) "" else proxyUrl.trim().trimEnd('/') + "/v1/report" }
}

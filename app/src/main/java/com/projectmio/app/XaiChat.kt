package com.projectmio.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class BrainException(message: String) : Exception(message)

/**
 * Direct xAI Chat Completions client (api.x.ai). The key is supplied at runtime by the caller (typed by the user, or held
 * by your own proxy); nothing is baked into the build. The key is never logged and errors are sanitized.
 */
object XaiChat {
    const val URL = "https://api.x.ai/v1/chat/completions"
    const val MODEL = "grok-4.3"
    const val REASONING = "none"
    /** v0.9.4: a history entry with no user text is a message she sent first; the API needs a user turn before her reply. */
    const val TEXTED_FIRST = "(you texted first)"
    const val MAX_TOKENS = 280
    const val INPUT_USD_PER_M = 1.25
    const val OUTPUT_USD_PER_M = 2.50
    const val TAG = "Mio"
    /** docs.x.ai (checked 2026-12-04): grok-4.3 cached input is $0.20 per 1M, billed instead of the $1.25 for the cached part of the prompt. */
    const val CACHED_INPUT_USD_PER_M = 0.20

    fun costUsd(promptTokens: Int, completionTokens: Int, cachedTokens: Int = 0): Double {
        val cached = cachedTokens.coerceIn(0, promptTokens)
        return (promptTokens - cached) / 1_000_000.0 * INPUT_USD_PER_M + cached / 1_000_000.0 * CACHED_INPUT_USD_PER_M + completionTokens / 1_000_000.0 * OUTPUT_USD_PER_M
    }

    fun keyFor(typed: String, baked: String = ""): String {
        val t = typed.trim()
        return when {
            t.isNotBlank() && CloudVoice.looksXaiKey(t) -> t
            CloudVoice.looksXaiKey(baked.trim()) -> baked.trim()
            else -> ""
        }
    }

    fun ready(typed: String, baked: String = "") = keyFor(typed, baked).isNotBlank()

    data class Request(val url: String, val headers: Map<String, String>, val body: String)
    data class Result(val text: String, val model: String, val promptTokens: Int, val completionTokens: Int, val latencyMs: Long, val costUsd: Double, val cachedTokens: Int = 0)

    /** Builds a chat-completions request from a system prompt plus prior turns. Pure; unit-testable. */
    fun chatRequest(system: String, history: List<Exchange>, userText: String, key: String): Request {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
        history.forEach { e ->
            if (e.user.isNotBlank()) messages.put(JSONObject().put("role", "user").put("content", e.user))
            messages.put(JSONObject().put("role", "assistant").put("content", e.reply))
        }
        messages.put(JSONObject().put("role", "user").put("content", userText))
        val body = JSONObject().put("model", MODEL).put("messages", messages).put("max_tokens", MAX_TOKENS)
            .put("reasoning_effort", REASONING).toString()
        return Request(URL, mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"), body)
    }

    fun parse(body: String, latencyMs: Long, modelFallback: String = MODEL): Result {
        val j = JSONObject(body)
        val text = j.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim()
        val usage = j.optJSONObject("usage")
        val pin = usage?.optInt("prompt_tokens", 0) ?: 0
        val cout = usage?.optInt("completion_tokens", 0) ?: 0
        val model = j.optString("model", modelFallback)
        val cached = usage?.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens", 0) ?: 0
        return Result(text, model, pin, cout, latencyMs, costUsd(pin, cout, cached), cached)
    }

    /** No connection / DNS / timeout: the only case where she drops to the Demo brain. */
    fun isNetworkError(t: Throwable): Boolean = t is java.net.UnknownHostException || t is java.net.ConnectException ||
        t is java.net.SocketTimeoutException || t is java.net.NoRouteToHostException || t is javax.net.ssl.SSLException ||
        (t is java.io.IOException && t !is BrainException)

    fun sanitize(s: String) = s.replace(Regex("(?i)bearer\\s+\\S+"), "Bearer …")
        .replace(Regex("xai-[A-Za-z0-9_\\-]{8,}"), "xai-…")
        .take(240)

    /** Network call. Throws on HTTP/parse failure. Never logs the key. */
    fun post(req: Request, connectTimeoutMs: Int = 8_000, readTimeoutMs: Int = 35_000): Result {
        val t0 = System.currentTimeMillis()
        val c = URL(req.url).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = connectTimeoutMs; c.readTimeout = readTimeoutMs
            req.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(req.body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val raw = (if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream))
                ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            // v0.9.1: the proxy's safety filter answers 422 {"error":"blocked"} (older proxies) — that's a soft no, not an error.
            if (code == 422 && raw.contains("blocked")) return Result("(blocked by the proxy safety filter)", MODEL, 0, 0, System.currentTimeMillis() - t0, 0.0)
            if (code !in 200..299) throw BrainException("Grok brain error $code: ${sanitize(raw)}")
            parse(raw, System.currentTimeMillis() - t0)
        } finally { c.disconnect() }
    }
}

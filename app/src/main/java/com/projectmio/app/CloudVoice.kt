package com.projectmio.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * v0.6 optional paid voice: the user's own API key (Settings › Cloud voice). Off by default; nothing is bought or signed
 * up for by the app. Every provider is asked for uncompressed audio so the mouth overlay can follow the real waveform.
 * If a request fails, Voice falls back to the free on-device voice for that line.
 */
object CloudVoice {
    data class Provider(val id: String, val label: String, val defaultVoice: String, val price: String)
    val PROVIDERS = listOf(
        Provider("off", "Off (free on-device voice)", "", ""),
        Provider("xai", "Grok voice (xAI key)", "liora", "pay as you go, \$15 per 1M chars (~\$11-12/mo at 30 min/day)"),
        Provider("proxy", "Companion voice (Liora, via your proxy)", "liora", ""),
        Provider("fal", "Grok voice via fal (fal key)", "liora", "\$0.00083 per second of her voice (~\$1.50/mo at 1 min/day, ~\$45/mo at 30 min/day)"),
        Provider("elevenlabs", "ElevenLabs v3", "", "monthly plan; ~\$99/mo for ~30 min/day"),
        Provider("fish", "Fish Audio (free model)", "", "s2.1-pro-free is \$0 (fair use); paid s2.1-pro \$15 per 1M bytes"),
    )
    fun provider(id: String) = PROVIDERS.firstOrNull { it.id == id } ?: PROVIDERS[0]

    /** Grok TTS voices offered in the picker; Liora is the default. */
    data class GrokVoice(val id: String, val label: String)
    val GROK_VOICES = listOf(
        GrokVoice("liora", "Liora: calm, grounded, luminous (default)"),
        GrokVoice("ara", "Ara: warm and friendly"),
        GrokVoice("carina", "Carina: soft, soothing"),
        GrokVoice("celeste", "Celeste: confident, reassuring"),
    )
    const val DEFAULT_VOICE = "liora"
    const val PRICE_PER_MILLION = 15.0
    fun costUsd(chars: Int) = chars / 1_000_000.0 * PRICE_PER_MILLION

    /** v0.7.1: try direct xAI first, then fal Grok if a fal key exists, then the on-device voice. Pure; unit-tested. */
    /** xAI keys start with "xai-"; a leftover fal key must never be sent to api.x.ai (that 400s). Pure; unit-tested. */
    fun looksXaiKey(key: String) = key.startsWith("xai-")
    fun keyFor(provider: String, activeProvider: String, typedKey: String, xaiBaked: String, falBaked: String): String = when (provider) {
        "xai" -> if (typedKey.isNotBlank() && looksXaiKey(typedKey)) typedKey else xaiBaked
        "fal" -> if (activeProvider == "fal" && typedKey.isNotBlank() && !looksXaiKey(typedKey)) typedKey else falBaked
        else -> if (provider == activeProvider) typedKey else ""
    }

    fun chain(provider: String, hasFalKey: Boolean): List<String> = when (provider) {
        "xai" -> listOf("xai") + if (hasFalKey) listOf("fal") else emptyList()
        "fal" -> listOf("fal")
        else -> listOf(provider)
    }

    /** Mio's *stage directions* → xAI inline speech tags, so she actually laughs/giggles/sighs in the Grok voice. */
    private val XAI_CUES = linkedMapOf("giggl" to "[giggle]", "laugh" to "[laugh]", "chuckl" to "[chuckle]", "sigh" to "[sigh]",
        "exhale" to "[exhale]", "inhale" to "[inhale]", "breath" to "[breath]", "pause" to "[pause]", "tsk" to "[tsk]")
    fun xaiText(raw: String): String = Regex("""\*([^*\n]{1,60})\*""").replace(raw) { m ->
        val d = m.groupValues[1].lowercase()
        XAI_CUES.entries.firstOrNull { d.contains(it.key) }?.value?.let { " $it " } ?: m.value
    }
    /** For the free fallback voice: remove any xAI tags so they are never read aloud. */
    fun stripTags(t: String) = t.replace(Regex("""\[[a-z-]{2,16}]|</?[a-z-]{2,20}>"""), " ").replace(Regex("\\s+"), " ").trim()

    /** Mio's stage directions → each provider's own delivery tags (the text is already cleaned of *asterisks*). */
    fun withTags(provider: String, text: String, whisper: Boolean): String = when {
        !whisper -> text
        provider == "elevenlabs" -> "[whispers] $text"
        provider == "xai" || provider == "proxy" -> "<whisper>$text</whisper>"
        else -> text
    }

    /** Built-in Grok voices also offered by fal (xai/grok-voice). */
    fun isGrok(provider: String) = provider == "xai" || provider == "fal" || provider == "proxy"

    /** v0.7: fal's xai/grok-voice is a speech-to-speech agent; a silent cue plus a "say exactly this" prompt makes it plain TTS. */
    fun falPrompt(text: String, whisper: Boolean) =
        "You are a text-to-speech voice for an anime character named Mio. Ignore the audio. Your entire reply must be exactly the " +
            "following line, spoken verbatim" + (if (whisper) ", in a soft breathy whisper" else ", warmly and naturally") +
            ", with no extra words before or after: " + stripTags(text)
    /** 1.2 s of 16 kHz mono silence as a WAV data URI (fal needs an input clip; ~0.6 s was rejected in testing). */
    val SILENT_CUE: String by lazy {
        val n = 16000 * 12 / 10; val data = n * 2
        val b = java.nio.ByteBuffer.allocate(44 + data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(16000).putInt(32000).putShort(2).putShort(16).put("data".toByteArray()).putInt(data)
        "data:audio/wav;base64," + android.util.Base64.encodeToString(b.array(), android.util.Base64.NO_WRAP)
    }

    data class Request(val url: String, val headers: Map<String, String>, val body: String, val rawPcmRate: Int, val jsonAudioUrl: Boolean = false, val timestamps: Boolean = false)

    /** Pure (unit-tested): the HTTP request for one line. */
    fun request(provider: String, key: String, voice: String, text: String, whisper: Boolean, proxyUrl: String = "", timestamps: Boolean = false): Request? {
        val t = withTags(provider, text, whisper)
        return when (provider) {
            // v0.9.1 store build: same body as xAI, sent to our proxy (it adds the key). [key] is the install id here, not a secret.
            "proxy" -> if (!ProxyConfig.ready(proxyUrl)) null else Request(ProxyConfig.ttsUrl(proxyUrl), ProxyConfig.headers(key),
                JSONObject().put("text", t).put("voice_id", voice.ifBlank { DEFAULT_VOICE }).put("language", "en")
                    .put("output_format", JSONObject().put("codec", "wav").put("sample_rate", 24000)).toString(), 0)
            "elevenlabs" -> Request("https://api.elevenlabs.io/v1/text-to-speech/${voice.ifBlank { provider(provider).defaultVoice }}?output_format=pcm_22050",
                mapOf("xi-api-key" to key, "Content-Type" to "application/json"),
                JSONObject().put("text", t).put("model_id", "eleven_v3").put("voice_settings", JSONObject().put("stability", 0.4)).toString(), 22050)
            // v0.9.9: with_timestamps (no extra price) returns JSON {audio: base64, audio_timestamps: {graph_chars, graph_times}} for the mouth.
            "xai" -> Request("https://api.x.ai/v1/tts", mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json"),
                JSONObject().put("text", t).put("voice_id", voice.ifBlank { DEFAULT_VOICE }).put("language", "en")
                    .put("output_format", JSONObject().put("codec", "wav").put("sample_rate", 24000)).apply { if (timestamps) put("with_timestamps", true) }.toString(), 0, timestamps = timestamps)
            "fish" -> Request("https://api.fish.audio/v1/tts", mapOf("Authorization" to "Bearer $key", "Content-Type" to "application/json", "model" to "s2.1-pro-free"),
                JSONObject().put("text", t).put("format", "wav").apply { if (voice.isNotBlank()) put("reference_id", voice) }.toString(), 0)
            "fal" -> Request("https://fal.run/xai/grok-voice", mapOf("Authorization" to "Key $key", "Content-Type" to "application/json"),
                JSONObject().put("audio_url", cue()).put("voice", voice.ifBlank { DEFAULT_VOICE }).put("prompt", falPrompt(text, whisper)).toString(), 0, jsonAudioUrl = true)
            else -> null
        }
    }
    /** Overridable for JVM unit tests (android.util.Base64 is a stub there). */
    var cue: () -> String = { SILENT_CUE }

    /** Network call (off the main thread). Returns mono float samples, or null on any failure. */
    fun synth(provider: String, key: String, voice: String, text: String, whisper: Boolean, proxyUrl: String = "", timestamps: Boolean = false): LipSync.Wav? {
        if (key.isBlank()) return null
        val r = request(provider, key, voice, text, whisper, proxyUrl, timestamps) ?: return null
        val c = URL(r.url).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8_000; c.readTimeout = 45_000
            r.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.outputStream.use { it.write(r.body.toByteArray()) }
            if (c.responseCode !in 200..299) {
                val err = (c.errorStream ?: c.inputStream)?.use { it.readBytes() }?.toString(Charsets.UTF_8)?.take(240)?.replace(Regex("(?i)bearer\\s+\\S+"), "Bearer …")
                lastError = "Cloud voice error ${c.responseCode}" + (err?.let { ": $it" } ?: "")
                return null
            }
            var bytes = c.inputStream.use { it.readBytes() }
            if (r.jsonAudioUrl) {
                val u = JSONObject(String(bytes)).getJSONObject("audio").getString("url")
                val d = URL(u).openConnection() as HttpURLConnection
                try { d.connectTimeout = 8_000; d.readTimeout = 30_000; bytes = d.inputStream.use { it.readBytes() } } finally { d.disconnect() }
            }
            if (r.timestamps) return parseTimed(bytes)
            if (r.rawPcmRate > 0) pcm16(bytes, r.rawPcmRate) else LipSync.parseWav(bytes)
        } catch (e: Throwable) { lastError = "Cloud voice failed (${e.javaClass.simpleName})"; null } finally { c.disconnect() }
    }

    /** Pure (unit-tested): an xAI with_timestamps response (JSON envelope) → audio plus char timings. A bare WAV (flag ignored) still plays. */
    fun parseTimed(body: ByteArray): LipSync.Wav {
        val j = try { JSONObject(String(body, Charsets.UTF_8)) } catch (_: Exception) { null } ?: return LipSync.parseWav(body)
        val wav = LipSync.parseWav(java.util.Base64.getMimeDecoder().decode(j.getString("audio")))
        return LipSync.Wav(wav.sampleRate, wav.samples, try { TtsTimings.parse(j) } catch (_: Exception) { null })
    }

    @Volatile var lastError: String? = null

    fun pcm16(b: ByteArray, rate: Int): LipSync.Wav {
        val n = b.size / 2
        return LipSync.Wav(rate, FloatArray(n) { ((b[2 * it].toInt() and 0xff) or (b[2 * it + 1].toInt() shl 8)).toShort() / 32768f })
    }
}

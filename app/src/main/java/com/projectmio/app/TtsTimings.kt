package com.projectmio.app

import org.json.JSONObject

/**
 * v0.9.9: real mouth timing for the Grok (xAI) voice. `POST /v1/tts` with `with_timestamps: true` returns JSON:
 * `{"audio":"<base64>","duration":2.4,"audio_timestamps":{"graph_chars":["H","i"," "],"graph_times":[[0.0,0.1],[0.1,0.2],..]}}`
 * (docs.x.ai text-to-speech). Every spoken character has a [start,end] in seconds, so the mouth can follow the actual
 * sounds (open on vowels, shut on b/p/m, rounded on o/u/w) instead of guessing from loudness. On-device voices have no
 * timings and keep the amplitude path. Pure and unit-tested.
 */
object TtsTimings {
    class Timed(val chars: List<String>, val times: List<FloatArray>)

    /** Parse the `audio_timestamps` object of an xAI response; null when missing or malformed (caller falls back to amplitude). */
    fun parse(payload: JSONObject): Timed? {
        val ts = payload.optJSONObject("audio_timestamps") ?: return null
        val c = ts.optJSONArray("graph_chars") ?: return null; val t = ts.optJSONArray("graph_times") ?: return null
        if (c.length() == 0 || c.length() != t.length()) return null
        val chars = List(c.length()) { c.optString(it, "") }
        val times = List(t.length()) { i -> t.optJSONArray(i)?.let { a -> floatArrayOf(a.optDouble(0, 0.0).toFloat(), a.optDouble(1, 0.0).toFloat()) } ?: return null }
        return Timed(chars, times)
    }

    private const val A = 0; private const val IH = 1; private const val OU = 2; private const val EE = 3; private const val OH = 4

    /** Viseme weights [aa, ih, ou, ee, oh] for one spoken character (lowercase), peak value. null = lips closed. */
    fun visemeOf(ch: Char): FloatArray? {
        fun v(i: Int, w: Float, j: Int = -1, w2: Float = 0f) = FloatArray(5).also { it[i] = w; if (j >= 0) it[j] = w2 }
        return when (ch) {
            'a' -> v(A, 0.85f)
            'e' -> v(EE, 0.6f, IH, 0.15f)
            'i', 'y' -> v(IH, 0.35f, EE, 0.45f)
            'o' -> v(OH, 0.7f, A, 0.1f)
            'u' -> v(OU, 0.65f)
            'w' -> v(OU, 0.5f)
            'r' -> v(OU, 0.3f, A, 0.1f)
            'b', 'p', 'm' -> null                                      // lips together
            'f', 'v' -> v(IH, 0.12f)                                   // lip on teeth: barely open
            'l', 't', 'd', 'n', 's', 'z', 'k', 'g', 'c', 'j', 'h', 'q', 'x' -> v(A, 0.14f, IH, 0.04f)
            else -> null
        }
    }

    /** Speech tags like [giggle] or <whisper> sit in graph_chars too; the lips don't move for the tag text itself. */
    private fun taggedOut(chars: List<String>): BooleanArray {
        val out = BooleanArray(chars.size); var depth = 0
        for (i in chars.indices) {
            val c = chars[i]
            if (c == "[" || c == "<") { depth++; out[i] = true }
            else if (c == "]" || c == ">") { out[i] = true; depth = maxOf(0, depth - 1) }
            else out[i] = depth > 0
        }
        return out
    }

    /**
     * Viseme frames every [frameMs] for the audio that was actually played: [leadMs] of the response was trimmed off the
     * front, and the clip is [totalMs] long after trimming. Same frame format as LipSync.analyze, so MouthMix/MouthFlap
     * and the overlay take it unchanged.
     */
    fun frames(t: Timed, leadMs: Int, totalMs: Long, frameMs: Int = 33): List<FloatArray> {
        val n = ((totalMs + frameMs - 1) / frameMs).toInt().coerceAtLeast(1)
        val skip = taggedOut(t.chars)
        val out = List(n) { FloatArray(5) }
        for (k in t.chars.indices) {
            if (skip[k]) continue
            val ch = t.chars[k].lowercase().firstOrNull() ?: continue
            val peak = visemeOf(ch) ?: continue
            val s = t.times[k][0] * 1000f - leadMs; val e = maxOf(t.times[k][1] * 1000f - leadMs, s + 1f)
            val f0 = ((s / frameMs).toInt()).coerceAtLeast(0); val f1 = ((e / frameMs).toInt()).coerceAtMost(n - 1)
            for (f in f0..f1) {
                val mid = (f + 0.5f) * frameMs
                if (mid < s - frameMs * 0.5f || mid > e + frameMs * 0.5f) continue
                val frac = ((mid - s) / (e - s)).coerceIn(0f, 1f)
                // a vowel swells and relaxes instead of sitting at one level (reads as speech, not a loop)
                val env = 0.6f + 0.4f * kotlin.math.sin(Math.PI.toFloat() * frac)
                for (j in 0 until 5) out[f][j] = maxOf(out[f][j], peak[j] * env)
            }
        }
        return out
    }

    fun toJson(t: Timed, leadMs: Int, totalMs: Long): String = LipSync.toJson(frames(t, leadMs, totalMs))
}

package com.projectmio.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns the actual voice audio into mouth shapes, one frame every [frameMs].
 * Shapes are the five VRM visemes [aa, ih, ou, ee, oh].
 *
 * How: loudness (RMS, normalised to this clip) opens the mouth; "brightness" (energy of the sample-to-sample
 * difference vs. the signal) picks the shape: dark sounds -> ou/oh, middle -> aa, bright -> ee/ih.
 * It is a cheap heuristic, not real phoneme recognition, but it follows the real audio so it never drifts from speech.
 */
object LipSync {
    /** [timed]: per-character timings when the voice supplied them (xAI with_timestamps); null for amplitude-driven voices. */
    class Wav(val sampleRate: Int, val samples: FloatArray, val timed: TtsTimings.Timed? = null) {
        val durationMs: Long get() = if (sampleRate == 0) 0 else samples.size * 1000L / sampleRate
    }

    class BadWav(msg: String) : Exception(msg)

    fun parseWav(bytes: ByteArray): Wav {
        if (bytes.size < 44) throw BadWav("too short")
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
        if (tag(0) != "RIFF" || tag(8) != "WAVE") throw BadWav("not a WAV file")
        var pos = 12
        var format = 0; var channels = 0; var rate = 0; var bits = 0
        var dataStart = -1; var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = tag(pos)
            var len = bb.getInt(pos + 4)
            val body = pos + 8
            // streaming / some cloud TTS (xAI) write 0, -1, or 0x7FFFFFFF as the data size.
            // body+len must be computed in Long: 44 + 0x7FFFFFFF overflows Int and used to skip the clamp, then OOM'd.
            val remain = bytes.size - body
            if (len <= 0 || len == Int.MAX_VALUE || body.toLong() + (len.toLong() and 0xffffffffL) > bytes.size.toLong())
                len = remain.coerceAtLeast(0)
            when (id) {
                "fmt " -> {
                    format = bb.getShort(body).toInt() and 0xffff
                    channels = bb.getShort(body + 2).toInt()
                    rate = bb.getInt(body + 4)
                    bits = bb.getShort(body + 14).toInt()
                    if (format == 0xFFFE && len >= 26) format = bb.getShort(body + 24).toInt() and 0xffff
                }
                "data" -> { dataStart = body; dataLen = if (len == 0) bytes.size - body else len }
            }
            if (dataStart >= 0) break
            pos = body + len + (len and 1)
        }
        if (dataStart < 0 || channels <= 0 || rate <= 0) throw BadWav("missing audio data")
        val bytesPer = bits / 8
        if (bytesPer <= 0) throw BadWav("bad sample size")
        val frames = dataLen / (bytesPer * channels)
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            var acc = 0f
            for (c in 0 until channels) {
                val at = dataStart + (i * channels + c) * bytesPer
                acc += when {
                    format == 3 && bits == 32 -> bb.getFloat(at)
                    bits == 16 -> bb.getShort(at) / 32768f
                    bits == 8 -> ((bytes[at].toInt() and 0xff) - 128) / 128f
                    bits == 24 -> ((bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or (bytes[at + 2].toInt() shl 16)) / 8388608f
                    bits == 32 -> bb.getInt(at) / 2147483648f
                    else -> throw BadWav("unsupported $bits-bit audio")
                }
            }
            out[i] = acc / channels
        }
        return Wav(rate, out)
    }

    fun analyze(wav: Wav, frameMs: Int = 33): List<FloatArray> {
        val n = max(1, wav.sampleRate * frameMs / 1000)
        val count = (wav.samples.size + n - 1) / n
        val rms = FloatArray(count)
        val bright = FloatArray(count)
        for (f in 0 until count) {
            val s = f * n; val e = min(wav.samples.size, s + n)
            var sum = 0.0; var dsum = 0.0
            for (i in s until e) {
                val x = wav.samples[i]; sum += x * x
                if (i > 0) { val d = x - wav.samples[i - 1]; dsum += d * d }
            }
            val len = max(1, e - s)
            rms[f] = sqrt(sum / len).toFloat()
            bright[f] = if (sum > 1e-9) sqrt(dsum / sum).toFloat() else 0f
        }
        // Normalise loudness to this clip (90th percentile), so quiet and loud voices both move the mouth fully.
        val sorted = rms.sortedArray()
        val ref = max(1e-4f, sorted[min(sorted.size - 1, (sorted.size * 0.9).toInt())])
        // Brightness scale depends on sample rate: the difference filter is "brighter" at low rates.
        val bScale = wav.sampleRate / 22050f
        return List(count) { f ->
            val level = rms[f] / ref
            val open = smooth((level - 0.12f) / 0.75f)
            val b = bright[f] * bScale
            // memberships over brightness: ou (dark) .. oh .. aa .. ee .. ih (bright / hissy)
            val ou = tri(b, -0.2f, 0.08f, 0.22f)
            val oh = tri(b, 0.1f, 0.25f, 0.42f)
            val aa = tri(b, 0.25f, 0.45f, 0.75f)
            val ee = tri(b, 0.55f, 0.8f, 1.1f)
            val ih = tri(b, 0.9f, 1.3f, 9f)
            val tot = max(1e-3f, ou + oh + aa + ee + ih)
            val hiss = if (b > 1.0f) 0.45f else 1f // fricatives: teeth close, mouth barely opens
            floatArrayOf(
                r2(open * aa / tot * hiss), r2(open * ih / tot * hiss), r2(open * ou / tot),
                r2(open * ee / tot * hiss), r2(open * oh / tot),
            )
        }
    }

    /** Compact JSON for the avatar page: {"frameMs":33,"frames":[[aa,ih,ou,ee,oh],...]} */
    fun toJson(frames: List<FloatArray>, frameMs: Int = 33): String = buildString {
        append("{\"frameMs\":").append(frameMs).append(",\"frames\":[")
        frames.forEachIndexed { i, f ->
            if (i > 0) append(',')
            append('[')
            f.forEachIndexed { j, v -> if (j > 0) append(','); append(fmt(v)) }
            append(']')
        }
        append("]}")
    }

    private fun fmt(v: Float): String = if (v <= 0f) "0" else ((v * 100).toInt() / 100.0).toString().removeSuffix(".0")
    private fun r2(v: Float) = (min(1f, max(0f, v)) * 100).toInt() / 100f
    private fun smooth(x: Float): Float { val t = min(1f, max(0f, x)); return t * t * (3 - 2 * t) }
    private fun tri(x: Float, a: Float, b: Float, c: Float): Float = when {
        x <= a || x >= c -> 0f
        x <= b -> (x - a) / (b - a)
        else -> (c - x) / (c - b)
    }

    /** Peak absolute sample, for tests. */
    fun peak(w: Wav): Float = w.samples.maxOfOrNull { abs(it) } ?: 0f
}

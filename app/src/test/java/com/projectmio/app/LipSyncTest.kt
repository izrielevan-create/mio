package com.projectmio.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class LipSyncTest {
    private fun wav16(samples: FloatArray, rate: Int = 22050, channels: Int = 1, bogusSizes: Boolean = false): ByteArray {
        val data = ByteBuffer.allocate(samples.size * 2 * channels).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { s -> repeat(channels) { data.putShort((s * 32767).toInt().toShort()) } }
        val out = ByteArrayOutputStream()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(if (bogusSizes) 0 else 36 + data.capacity()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate)
            .putInt(rate * 2 * channels).putShort((2 * channels).toShort()).putShort(16)
        h.put("data".toByteArray()).putInt(if (bogusSizes) 0 else data.capacity())
        out.write(h.array()); out.write(data.array())
        return out.toByteArray()
    }

    private fun tone(freq: Double, ms: Int, amp: Float, rate: Int = 22050) =
        FloatArray(rate * ms / 1000) { i -> (amp * sin(2 * PI * freq * i / rate)).toFloat() }

    @Test fun parsesMonoAndStereo() {
        val t = tone(200.0, 500, 0.5f)
        val m = LipSync.parseWav(wav16(t))
        assertEquals(22050, m.sampleRate); assertEquals(t.size, m.samples.size)
        assertEquals(0.5f, LipSync.peak(m), 0.01f)
        val s = LipSync.parseWav(wav16(t, channels = 2))
        assertEquals(t.size, s.samples.size)
    }

    @Test fun toleratesStreamingHeaderWithZeroSizes() {
        val w = LipSync.parseWav(wav16(tone(200.0, 300, 0.4f), bogusSizes = true))
        assertTrue(w.samples.size > 6000)
    }

    @Test fun toleratesXaiMaxIntDataSize() {
        // xAI's WAV header writes 0x7FFFFFFF in the data chunk size (observed Dec 1, 2026).
        val samples = tone(200.0, 400, 0.5f)
        val bytes = wav16(samples)
        java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(40, Int.MAX_VALUE)
        val w = LipSync.parseWav(bytes)
        assertEquals(samples.size, w.samples.size)
        assertEquals(0.5f, LipSync.peak(w), 0.02f)
    }

    @Test(expected = LipSync.BadWav::class) fun rejectsNonWav() { LipSync.parseWav(ByteArray(100) { 7 }) }

    @Test fun silenceKeepsMouthClosedAndSpeechOpensIt() {
        val clip = tone(0.0, 300, 0f) + tone(180.0, 600, 0.6f) + tone(0.0, 300, 0f)
        val frames = LipSync.analyze(LipSync.parseWav(wav16(clip)), 33)
        assertEquals((clip.size + 727) / 728, frames.size) // 22050*33/1000 = 727 samples per frame
        val first = frames[2].sum(); val mid = frames[frames.size / 2].sum(); val last = frames[frames.size - 2].sum()
        assertEquals(0f, first, 0.001f); assertEquals(0f, last, 0.001f)
        assertTrue("mid frame should open the mouth, got $mid", mid > 0.5f)
    }

    @Test fun darkSoundsRoundTheLipsBrightSoundsSpreadThem() {
        val low = LipSync.analyze(LipSync.parseWav(wav16(tone(150.0, 500, 0.6f))))[5]
        val bright = LipSync.analyze(LipSync.parseWav(wav16(tone(2600.0, 500, 0.6f))))[5]
        // [aa, ih, ou, ee, oh]
        assertTrue("low tone should be ou/oh: ${low.toList()}", low[2] + low[4] > low[1] + low[3])
        assertTrue("bright tone should be ee/ih: ${bright.toList()}", bright[1] + bright[3] > bright[2] + bright[4])
    }

    @Test fun noiseIsHissNotWideOpen() {
        val r = Random(1)
        val noise = FloatArray(11025) { (r.nextFloat() - 0.5f) * 0.8f }
        val f = LipSync.analyze(LipSync.parseWav(wav16(noise)))[3]
        assertTrue("hiss should barely open: ${f.toList()}", f.sum() < 0.6f)
    }

    @Test fun jsonIsCompact() {
        val j = LipSync.toJson(listOf(floatArrayOf(0f, 0.5f, 0.123f, 1f, 0f)), 33)
        assertEquals("{\"frameMs\":33,\"frames\":[[0,0.5,0.12,1,0]]}", j)
    }
}

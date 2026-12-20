package com.ailefilmi.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioMathTest {
    private fun sine(rate: Int, hz: Double, frames: Int, amp: Float = 0.5f) = FloatArray(frames * 2) { i ->
        (amp * sin(2 * PI * hz * (i / 2) / rate)).toFloat()
    }

    @Test
    fun resamplerKeepsLengthAndPitch() {
        val inRate = 44_100
        val frames = inRate * 2
        val input = sine(inRate, 1000.0, frames)
        val r = Resampler(inRate)
        val out = ArrayList<Float>()
        var pos = 0
        val rnd = java.util.Random(1)
        while (pos < frames) {
            val n = minOf(frames - pos, 100 + rnd.nextInt(3000))
            out += r.process(input.copyOfRange(pos * 2, (pos + n) * 2), n).toList()
            pos += n
        }
        val outFrames = out.size / 2
        assertEquals(frames * 48_000.0 / inRate, outFrames.toDouble(), 2.0)
        // her çıkış örneği, 48 kHz'de örneklenmiş aynı sinüse yakın olmalı
        var maxErr = 0.0
        for (k in 0 until outFrames - 1) {
            val expected = 0.5 * sin(2 * PI * 1000.0 * k / 48_000.0)
            maxErr = maxOf(maxErr, abs(out[2 * k] - expected))
        }
        assertTrue("en büyük hata $maxErr", maxErr < 0.01)
    }

    @Test
    fun resamplerChunkingDoesNotChangeOutput() {
        val input = sine(32_000, 440.0, 8_000)
        val whole = Resampler(32_000).process(input, 8_000)
        val r = Resampler(32_000)
        val parts = r.process(input.copyOfRange(0, 2 * 3_333), 3_333).toList() +
            r.process(input.copyOfRange(2 * 3_333, 2 * 8_000), 8_000 - 3_333).toList()
        assertEquals(whole.size, parts.size)
        for (i in whole.indices) assertEquals(whole[i], parts[i], 1e-5f)
    }

    @Test
    fun resamplerPassthroughAt48k() {
        val input = sine(48_000, 440.0, 1000)
        assertArrayEquals(input, Resampler(48_000).process(input, 1000), 0f)
    }

    @Test
    fun limiterNeverClipsAndLeavesQuietAudioAlone() {
        val quiet = sine(48_000, 200.0, 4800, 0.3f)
        val copy = quiet.copyOf()
        Limiter().process(quiet, 4800)
        assertArrayEquals(copy, quiet, 1e-6f)

        val loud = sine(48_000, 200.0, 48_000, 2.5f)
        Limiter().process(loud, 48_000)
        assertTrue(loud.all { abs(it) <= 1f })
        assertTrue(loud.maxOf { abs(it) } > 0.8f)
    }

    @Test
    fun channelMappingToStereo() {
        val mono = floatArrayOf(0.1f, 0.2f)
        assertArrayEquals(floatArrayOf(0.1f, 0.1f, 0.2f, 0.2f), AudioMath.toStereo(mono, 2, 1), 0f)
        val six = floatArrayOf(0.1f, 0.2f, 0.4f, 0f, 0f, 0f)
        val st = AudioMath.toStereo(six, 1, 6)
        assertEquals(0.1f + 0.4f * 0.707f, st[0], 1e-5f)
        assertEquals(0.2f + 0.4f * 0.707f, st[1], 1e-5f)
    }

    @Test
    fun pcm16RoundTrip() {
        val f = floatArrayOf(-1f, -0.5f, 0f, 0.25f, 0.9999f, 1.5f)
        val s = AudioMath.floatToPcm16(f, f.size)
        assertEquals(32767.toShort(), s[5])
        val back = AudioMath.pcm16ToFloat(s, s.size)
        for (i in 0 until 5) assertEquals(f[i], back[i], 1e-4f)
    }
}

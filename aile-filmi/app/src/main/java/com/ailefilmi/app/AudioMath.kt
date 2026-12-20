package com.ailefilmi.app

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/** Ses için saf yardımcılar (Android'e bağlı değil; birim testleri var). Örnekler: stereo, iç içe (L,R,L,R…). */
object AudioMath {
    const val RATE = 48_000

    /** Herhangi kanal sayısındaki iç içe örnekleri stereo'ya indirir/çoğaltır. */
    fun toStereo(src: FloatArray, frames: Int, channels: Int, dst: FloatArray = FloatArray(frames * 2)): FloatArray {
        when (channels) {
            1 -> for (i in 0 until frames) {
                dst[2 * i] = src[i]; dst[2 * i + 1] = src[i]
            }
            2 -> System.arraycopy(src, 0, dst, 0, frames * 2)
            else -> for (i in 0 until frames) {
                // L = 0, R = 1, merkez (2) her ikisine -3 dB; diğer kanallar yok sayılır
                val b = i * channels
                val c = if (channels > 2) src[b + 2] * 0.707f else 0f
                dst[2 * i] = src[b] + c
                dst[2 * i + 1] = src[b + 1] + c
            }
        }
        return dst
    }

    fun pcm16ToFloat(src: ShortArray, n: Int, dst: FloatArray = FloatArray(n)): FloatArray {
        for (i in 0 until n) dst[i] = src[i] / 32768f
        return dst
    }

    fun floatToPcm16(src: FloatArray, n: Int, dst: ShortArray = ShortArray(n)): ShortArray {
        for (i in 0 until n) {
            val v = (src[i] * 32767f).coerceIn(-32768f, 32767f)
            dst[i] = v.toInt().toShort()
        }
        return dst
    }
}

/**
 * Akışlı doğrusal yeniden örnekleyici (stereo). Kaynak hızından [AudioMath.RATE]'e çevirir; parçalar
 * arasında süreklilik korunur (son örnek ve kesirli konum saklanır).
 */
class Resampler(private val inRate: Int, private val outRate: Int = AudioMath.RATE) {
    private val step = inRate.toDouble() / outRate
    private var pos = 0.0          // bir sonraki çıkış örneğinin, [prev] dahil giriş dizisindeki konumu
    private var prevL = 0f
    private var prevR = 0f
    private var primed = false

    val passthrough get() = inRate == outRate

    /** [input] stereo iç içe, [frames] çerçeve. Üretilen stereo örnekleri döndürür. */
    fun process(input: FloatArray, frames: Int): FloatArray {
        if (passthrough) return input.copyOf(frames * 2)
        if (frames == 0) return FloatArray(0)
        // Sanal dizi: indeks 0 = önceki parçanın son örneği (prev), k = input[k-1] (k = 1..frames)
        if (!primed) {
            prevL = input[0]; prevR = input[1]; primed = true
            pos = 1.0
        }
        val out = FloatArrayBuilder(((frames + 2) / step).toInt() * 2 + 8)
        while (pos.toInt() + 1 <= frames) {
            val i = pos.toInt()
            val frac = (pos - i).toFloat()
            val l0 = if (i == 0) prevL else input[(i - 1) * 2]
            val r0 = if (i == 0) prevR else input[(i - 1) * 2 + 1]
            val l1 = input[i * 2]
            val r1 = input[i * 2 + 1]
            out.add(l0 + (l1 - l0) * frac)
            out.add(r0 + (r1 - r0) * frac)
            pos += step
        }
        prevL = input[(frames - 1) * 2]
        prevR = input[(frames - 1) * 2 + 1]
        pos -= frames
        return out.build()
    }
}

class FloatArrayBuilder(cap: Int) {
    private var a = FloatArray(max(16, cap))
    private var n = 0
    fun add(v: Float) {
        if (n == a.size) a = a.copyOf(a.size * 2)
        a[n++] = v
    }
    fun build(): FloatArray = a.copyOf(n)
}

/**
 * Tepe sınırlayıcı: anlık atak, yumuşak bırakma; ardından yumuşak kırpma. Çıkış hiçbir zaman ±1'i
 * aşmaz; [ceiling] altındaki seslere dokunulmaz.
 */
class Limiter(private val ceiling: Float = 0.89f, releaseMs: Float = 120f, rate: Int = AudioMath.RATE) {
    private val release = exp(-1.0 / (releaseMs / 1000.0 * rate)).toFloat()
    private var env = 0f

    fun process(buf: FloatArray, frames: Int) {
        for (i in 0 until frames) {
            val l = buf[2 * i]
            val r = buf[2 * i + 1]
            val peak = max(abs(l), abs(r))
            env = if (peak > env) peak else env * release + peak * (1 - release)
            val g = if (env > ceiling) ceiling / env else 1f
            buf[2 * i] = softClip(l * g)
            buf[2 * i + 1] = softClip(r * g)
        }
    }

    companion object {
        private const val KNEE = 0.9f

        fun softClip(x: Float): Float {
            val a = abs(x)
            if (a <= KNEE) return x
            val y = KNEE + (1 - KNEE) * tanh(((a - KNEE) / (1 - KNEE)).toDouble()).toFloat()
            return if (x < 0) -min(y, 1f) else min(y, 1f)
        }
    }
}

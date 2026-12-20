package com.ailefilmi.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.GLES20
import android.os.Build
import android.os.SystemClock

class EncoderFailure(msg: String, cause: Throwable? = null) : RuntimeException(msg, cause)

/**
 * Bir kodlayıcı denemesi. Profil/seviye verilmezse kodlayıcı kendi varsayılanını seçer — en uyumlu yol.
 * (Hata veren eski yol "High profil + Seviye 6 + en yüksek çalışma hızı" istiyordu.)
 */
data class EncoderConfig(
    val codecName: String,
    val mime: String,
    val w: Int,
    val h: Int,
    val bitrate: Int,
    val profile: Int = -1,
    val level: Int = -1,
    val hardware: Boolean = true,
) {
    val label: String
        get() = buildString {
            append(codecName).append(' ').append(if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265" else "H.264")
            append(' ').append(w).append('x').append(h).append(' ').append(bitrate / 1_000_000).append(" Mbps")
            if (profile >= 0) append(" profil=").append(profile)
            if (level >= 0) append(" seviye=").append(level)
            if (!hardware) append(" (yazılım)")
        }

    fun format(): MediaFormat = MediaFormat.createVideoFormat(mime, w, h).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        setInteger(MediaFormat.KEY_FRAME_RATE, Encoders.FPS)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        if (profile >= 0) setInteger(MediaFormat.KEY_PROFILE, profile)
        if (level >= 0) setInteger(MediaFormat.KEY_LEVEL, level)
    }
}

object Encoders {
    const val FPS = 30

    private fun all(): List<MediaCodecInfo> = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }

    private fun supports(info: MediaCodecInfo, mime: String, w: Int, h: Int): Boolean = try {
        info.supportedTypes.any { it.equals(mime, true) } &&
            info.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(w, h) == true
    } catch (_: Exception) {
        false
    }

    private fun bitrate(info: MediaCodecInfo, mime: String, wanted: Int): Int = try {
        info.getCapabilitiesForType(mime).videoCapabilities.bitrateRange.clamp(wanted)
    } catch (_: Exception) {
        wanted
    }

    private fun hasProfile(info: MediaCodecInfo, mime: String, profile: Int, level: Int): Boolean = try {
        info.getCapabilitiesForType(mime).profileLevels.any { it.profile == profile && it.level >= level }
    } catch (_: Exception) {
        false
    }

    private fun isHw(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
        else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")

    /** Denenecek yapılandırmalar, en iyiden en güvenliye. 4K istenip olmazsa 1080p'ye iner. */
    fun candidates(w: Int, h: Int): List<EncoderConfig> {
        val infos = all()
        val avc = MediaFormat.MIMETYPE_VIDEO_AVC
        val hevc = MediaFormat.MIMETYPE_VIDEO_HEVC
        val out = ArrayList<EncoderConfig>()
        fun add(mime: String, cw: Int, ch: Int, br: Int, hw: Boolean, profile: Int = -1, level: Int = -1) {
            for (i in infos) {
                if (isHw(i) != hw || !supports(i, mime, cw, ch)) continue
                if (profile >= 0 && !hasProfile(i, mime, profile, level)) continue
                out += EncoderConfig(i.name, mime, cw, ch, bitrate(i, mime, br), profile, level, hw)
            }
        }
        // Kısa kenara göre (dikey ve kare biçimler de aynı kurallarla)
        val short = minOf(w, h)
        fun scaled(target: Int): Pair<Int, Int> {
            if (short <= target) return w to h
            val k = target.toFloat() / short
            return ((w * k).toInt() and 1.inv()) to ((h * k).toInt() and 1.inv())
        }
        if (short >= 2160) {
            add(hevc, w, h, 40_000_000, true)
            add(avc, w, h, 48_000_000, true)
        }
        val (fw, fh) = scaled(1080)
        add(avc, fw, fh, 16_000_000, true)
        add(avc, fw, fh, 12_000_000, true, CodecProfileLevel.AVCProfileBaseline, CodecProfileLevel.AVCLevel41)
        add(hevc, fw, fh, 12_000_000, true)
        add(avc, fw, fh, 10_000_000, false)
        val (lw, lh) = scaled(720)
        add(avc, lw, lh, 8_000_000, true)
        add(avc, lw, lh, 5_000_000, false)
        return out.distinct()
    }

    /**
     * Kısa bir deneme kodlaması: kodlayıcı açılır, birkaç renkli kare çizilir ve çıktı beklenir.
     * Başarılıysa null, değilse hata açıklaması döner.
     */
    fun probe(cfg: EncoderConfig): String? {
        var codec: MediaCodec? = null
        var egl: EglCore? = null
        var surface: android.view.Surface? = null
        try {
            codec = MediaCodec.createByCodecName(cfg.codecName)
            codec.configure(cfg.format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            egl = EglCore()
            val es = egl.windowSurface(surface)
            egl.makeCurrent(es)
            val info = MediaCodec.BufferInfo()
            var got = 0
            for (i in 0 until 8) {
                GLES20.glViewport(0, 0, cfg.w, cfg.h)
                GLES20.glClearColor(i / 8f, 0.3f, 0.6f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                egl.presentationTime(es, i * 1_000_000_000L / FPS)
                egl.swap(es)
                got += drain(codec, info, 0)
            }
            codec.signalEndOfInputStream()
            val end = SystemClock.uptimeMillis() + 4_000
            var eos = false
            while (!eos && SystemClock.uptimeMillis() < end) {
                val oi = codec.dequeueOutputBuffer(info, 20_000)
                if (oi >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) got++
                    eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(oi, false)
                }
            }
            egl.releaseSurface(es)
            return if (got > 0) null else "kodlayıcı çıktı üretmedi"
        } catch (e: Throwable) {
            return "${e.javaClass.simpleName}: ${e.message}"
        } finally {
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            surface?.release()
            try {
                egl?.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, timeoutUs: Long): Int {
        var n = 0
        while (true) {
            val oi = codec.dequeueOutputBuffer(info, timeoutUs)
            if (oi < 0) {
                if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) return n
                continue
            }
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) n++
            codec.releaseOutputBuffer(oi, false)
        }
    }

    /** Hata raporu için cihazdaki video kodlayıcılarının listesi. */
    fun describe(): String = buildString {
        for (i in all()) {
            val types = i.supportedTypes.filter { it.startsWith("video/") }
            if (types.isEmpty()) continue
            append(i.name).append(if (isHw(i)) " [donanım] " else " [yazılım] ").append(types.joinToString(","))
            append('\n')
        }
    }
}

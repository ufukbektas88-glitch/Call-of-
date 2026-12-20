package com.ailefilmi.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/** Bir ses dosyasını [startUs]'den itibaren 48 kHz stereo float olarak akıtır; bitince sessizlik verir. */
class PcmStream(ctx: Context, uri: Uri?, path: String?, private val startUs: Long) {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var outputDone = false
    private var rate = 0
    private var channels = 0
    private var float = false
    private var resampler: Resampler? = null
    private var queue = FloatArray(48_000)
    private var qStart = 0
    private var qEnd = 0

    init {
        try {
            if (path != null) extractor.setDataSource(path) else extractor.setDataSource(ctx, uri!!, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            if (track == null) {
                outputDone = true
            } else {
                val fmt = extractor.getTrackFormat(track)
                extractor.selectTrack(track)
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
                c.configure(fmt, null, null, 0)
                c.start()
                codec = c
            }
        } catch (e: Exception) {
            // Çözülemeyen ses sessizlik olarak geçer; film yine de çıkar.
            outputDone = true
            release()
        }
    }

    /** [frames] stereo çerçeveyi [dst]'ye (off'tan itibaren) yazar. */
    fun read(frames: Int, dst: FloatArray, off: Int) {
        val need = frames * 2
        while (qEnd - qStart < need && !outputDone) pump()
        val have = min(need, qEnd - qStart)
        System.arraycopy(queue, qStart, dst, off, have)
        qStart += have
        if (have < need) java.util.Arrays.fill(dst, off + have, off + need, 0f)
    }

    private fun pump() {
        val c = codec ?: run { outputDone = true; return }
        try {
            if (!inputDone) {
                val ii = c.dequeueInputBuffer(5_000)
                if (ii >= 0) {
                    val buf = c.getInputBuffer(ii)!!
                    val n = extractor.readSampleData(buf, 0)
                    if (n < 0) {
                        c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        c.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val oi = c.dequeueOutputBuffer(info, 5_000)
            when {
                oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> readFormat(c.outputFormat)
                oi >= 0 -> {
                    if (rate == 0) readFormat(c.outputFormat)
                    if (info.size > 0) consume(c.getOutputBuffer(oi)!!, info.offset, info.size, info.presentationTimeUs)
                    c.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        } catch (e: Exception) {
            outputDone = true
        }
    }

    private fun readFormat(f: MediaFormat) {
        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
        resampler = Resampler(rate)
    }

    private fun consume(buf: ByteBuffer, offset: Int, size: Int, pts: Long) {
        buf.limit(offset + size)
        buf.position(offset)
        val b = buf.slice().order(ByteOrder.nativeOrder())
        val samples = if (float) size / 4 else size / 2
        var frames = samples / channels
        val raw = FloatArray(samples)
        if (float) b.asFloatBuffer().get(raw, 0, samples)
        else {
            val s = ShortArray(samples)
            b.asShortBuffer().get(s, 0, samples)
            AudioMath.pcm16ToFloat(s, samples, raw)
        }
        var skip = 0
        if (pts < startUs) {
            skip = ((startUs - pts) * rate / 1_000_000L).toInt()
            if (skip >= frames) return
        }
        var stereo = AudioMath.toStereo(raw, frames, channels)
        if (skip > 0) {
            stereo = stereo.copyOfRange(skip * 2, frames * 2)
            frames -= skip
        }
        val out = resampler!!.process(stereo, frames)
        push(out)
    }

    private fun push(a: FloatArray) {
        val live = qEnd - qStart
        if (qEnd + a.size > queue.size) {
            val need = live + a.size
            val dst = if (need > queue.size) FloatArray(max(queue.size * 2, need)) else queue
            System.arraycopy(queue, qStart, dst, 0, live)
            queue = dst
            qStart = 0
            qEnd = live
        }
        System.arraycopy(a, 0, queue, qEnd, a.size)
        qEnd += a.size
    }

    fun release() {
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
        extractor.release()
    }
}

/** Kodlanmış ses: biçim + örneklerin tutulduğu geçici dosya. */
class EncodedTrack(val format: MediaFormat, val file: File, val samples: List<Sample>) {
    class Sample(val offset: Long, val size: Int, val ptsUs: Long, val flags: Int)
}

/** AAC-LC 48 kHz stereo kodlayıcı; çıktıyı dosyaya yazar. */
class AacWriter(private val out: File, bitrate: Int = 192_000) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    private val raf = RandomAccessFile(out, "rw").apply { setLength(0) }
    private val samples = ArrayList<EncodedTrack.Sample>()
    private var format: MediaFormat? = null
    private var framesIn = 0L
    private var bytes = ByteArray(0)

    init {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AudioMath.RATE, 2)
        f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        f.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun write(stereo: FloatArray, frames: Int) {
        val pcm = AudioMath.floatToPcm16(stereo, frames * 2)
        var pos = 0
        while (pos < pcm.size) {
            val ii = codec.dequeueInputBuffer(10_000)
            if (ii >= 0) {
                val buf = codec.getInputBuffer(ii)!!
                buf.clear()
                val n = min(buf.remaining() / 2, pcm.size - pos) and 1.inv()
                buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, pos, n)
                val pts = framesIn * 1_000_000L / AudioMath.RATE
                codec.queueInputBuffer(ii, 0, n * 2, pts, 0)
                pos += n
                framesIn += n / 2
            }
            drain(false)
        }
    }

    fun finish(): EncodedTrack {
        while (true) {
            val ii = codec.dequeueInputBuffer(10_000)
            if (ii >= 0) {
                codec.queueInputBuffer(ii, 0, 0, framesIn * 1_000_000L / AudioMath.RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(false)
        }
        drain(true)
        codec.stop()
        codec.release()
        raf.close()
        return EncodedTrack(format ?: throw IllegalStateException("AAC biçimi gelmedi"), out, samples)
    }

    private fun drain(untilEos: Boolean) {
        var idle = 0
        while (true) {
            val oi = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = codec.outputFormat
                oi >= 0 -> {
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val b = codec.getOutputBuffer(oi)!!
                        b.limit(info.offset + info.size)
                        b.position(info.offset)
                        if (bytes.size < info.size) bytes = ByteArray(info.size)
                        b.get(bytes, 0, info.size)
                        samples += EncodedTrack.Sample(raf.filePointer, info.size, info.presentationTimeUs, info.flags)
                        raf.write(bytes, 0, info.size)
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (eos) return
                }
                else -> {
                    if (!untilEos) return
                    if (++idle > 300) return
                }
            }
        }
    }
}

/**
 * Filmin tüm sesini tek geçişte karıştırır: müzik dilimleri (ruh hâli rampaları + kısılma) ve
 * videoların kendi sesleri; ardından sınırlayıcı ve AAC.
 */
class AudioMixer(private val ctx: Context) {
    private abstract class Src(val startFrame: Long, val endFrame: Long) {
        lateinit var stream: PcmStream
        abstract fun open(): PcmStream
        abstract fun gain(t: Long): Float
    }

    fun render(
        tl: Timeline,
        musicFile: (Mood?) -> Pair<Uri?, String?>?,
        videoUri: (Shot) -> Uri?,
        hasAudio: (Shot) -> Boolean,
        out: File,
        cancelled: () -> Boolean,
        progress: (Float) -> Unit,
    ): EncodedTrack {
        val srcs = ArrayList<Src>()
        for (seg in tl.music) {
            val file = musicFile(seg.mood) ?: continue
            srcs += object : Src(frame(seg.filmStartUs), frame(seg.filmEndUs)) {
                override fun open() = PcmStream(ctx, file.first, file.second, seg.trackStartUs)
                override fun gain(t: Long) = seg.gain(t) * tl.duck(t) * MUSIC_LEVEL
            }
        }
        for (s in tl.shots) {
            if (s.item.kind != ShotKind.VIDEO || !hasAudio(s)) continue
            val uri = videoUri(s) ?: continue
            srcs += object : Src(frame(s.visStartUs), frame(s.visEndUs)) {
                override fun open() = PcmStream(ctx, uri, null, s.srcStartUs)
                override fun gain(t: Long) = tl.videoGain(s, t) * VIDEO_LEVEL
            }
        }
        srcs.sortBy { it.startFrame }

        val total = frame(tl.totalUs)
        val writer = AacWriter(out)
        val limiter = Limiter()
        val active = ArrayList<Src>()
        var nextSrc = 0
        val mix = FloatArray(BLOCK * 2)
        val tmp = FloatArray(BLOCK * 2)
        try {
            var f0 = 0L
            while (f0 < total) {
                if (cancelled()) throw InterruptedException()
                val n = min(BLOCK.toLong(), total - f0).toInt()
                java.util.Arrays.fill(mix, 0, n * 2, 0f)
                while (nextSrc < srcs.size && srcs[nextSrc].startFrame < f0 + n) {
                    val s = srcs[nextSrc++]
                    s.stream = s.open()
                    active += s
                }
                val it = active.iterator()
                while (it.hasNext()) {
                    val s = it.next()
                    val a = max(f0, s.startFrame)
                    val b = min(f0 + n, s.endFrame)
                    if (b > a) {
                        val len = (b - a).toInt()
                        s.stream.read(len, tmp, 0)
                        addWithGain(s, a, len, tmp, mix, ((a - f0) * 2).toInt())
                    }
                    if (s.endFrame <= f0 + n) {
                        s.stream.release()
                        it.remove()
                    }
                }
                limiter.process(mix, n)
                writer.write(mix, n)
                f0 += n
                if ((f0 / BLOCK) % 64 == 0L) progress(f0.toFloat() / total)
            }
            return writer.finish()
        } finally {
            active.forEach { it.stream.release() }
        }
    }

    /** Kazancı her [STEP] çerçevede hesaplayıp arada doğrusal geçiş yapar (tıkırtısız rampalar). */
    private fun addWithGain(s: Src, startFrame: Long, len: Int, src: FloatArray, dst: FloatArray, dstOff: Int) {
        var k = 0
        var g0 = s.gain(us(startFrame))
        while (k < len) {
            val m = min(STEP, len - k)
            val g1 = s.gain(us(startFrame + k + m))
            for (j in 0 until m) {
                val g = g0 + (g1 - g0) * (j.toFloat() / m)
                val i = (k + j) * 2
                dst[dstOff + i] += src[i] * g
                dst[dstOff + i + 1] += src[i + 1] * g
            }
            g0 = g1
            k += m
        }
    }

    companion object {
        const val BLOCK = 2048
        const val STEP = 64
        const val MUSIC_LEVEL = 0.92f
        const val VIDEO_LEVEL = 1.0f

        fun frame(us: Long): Long = us * AudioMath.RATE / 1_000_000L
        fun us(frame: Long): Long = frame * 1_000_000L / AudioMath.RATE
    }
}

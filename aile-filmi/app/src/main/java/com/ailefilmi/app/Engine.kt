package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.GLES20
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Ekrana yazı katmanı: [bmp] karenin [x0,y0]-[x1,y1] bölgesine (0..1, y aşağı) yerleşir. */
class TextLayer(val bmp: Bitmap, val x0: Float, val y0: Float, val x1: Float, val y1: Float)

/** Yazının görünme animasyonu (film zamanı, µs). */
data class TextAnim(
    val startUs: Long,
    val fadeInUs: Long,
    val endUs: Long,
    val fadeOutUs: Long,
    /** Girişte aşağıdan yukarı kayma miktarı (kare yüksekliği oranı). */
    val rise: Float = 0.015f,
    /** Girişte başlangıç ölçeği (1 = yok). */
    val scaleFrom: Float = 1f,
) {
    fun alpha(t: Long) = Ramp.up(t, startUs, startUs + fadeInUs) * Ramp.down(t, endUs - fadeOutUs, endUs)
    fun progress(t: Long) = Ramp.up(t, startUs, startUs + (fadeInUs * 1.6).toLong())
}

/** Bir çekimin malzemesi. Bitmap'ler arka planda hazırlanır. */
class ShotMedia(
    /** Fotoğraf karesi ya da kart arka planı (w×h JPEG). Videolarda null. */
    val frame: File? = null,
    val video: Uri? = null,
    val focusX: Float = 0.5f,
    val focusY: Float = 0.45f,
    val fullBleed: Boolean = true,
    val layers: List<Pair<() -> TextLayer?, TextAnim>> = emptyList(),
    /** Video açılamazsa yerine gösterilecek hazır kare. */
    val still: (() -> File?)? = null,
)

/**
 * Kendi video motorumuz: her kareyi OpenGL ile çizer (Ken Burns, geçişler, renk, yazılar), doğrudan
 * MediaCodec kodlayıcısına verir ve hazır AAC sesle birlikte MP4'e yazar.
 */
class Engine(
    private val ctx: Context,
    private val w: Int,
    private val h: Int,
    private val tl: Timeline,
    private val media: List<ShotMedia>,
    private val look: Look,
    private val letterbox: Boolean,
    private val audio: EncodedTrack?,
) {
    private class Res(
        var tex: Int = 0,
        var motion: Motion = Motion.STILL,
        val layers: ArrayList<Triple<Int, TextLayer, TextAnim>> = ArrayList(),
        var video: VideoSource? = null,
        var videoFailed: Boolean = false,
        var media: ShotMedia,
    )

    private class Prepared(val frame: Bitmap?, val layers: List<Pair<TextLayer, TextAnim>>)

    private val loaded = HashMap<Int, Res>()
    private val prefetch = HashMap<Int, Future<Prepared>>()
    private val pool = Executors.newSingleThreadExecutor()
    private lateinit var signal: FrameSignal

    private lateinit var shot: Program
    private lateinit var text: Program
    private lateinit var copy: Program
    private lateinit var blur: Program
    private lateinit var video: Program
    private lateinit var composite: Program
    private lateinit var fboA: Fbo
    private lateinit var fboB: Fbo
    private lateinit var small1: Fbo
    private lateinit var small2: Fbo

    /**
     * Filmi [out] dosyasına üretir. Kodlayıcı kaynaklı sorunlarda [EncoderFailure] fırlatır (çağıran bir
     * sonraki yapılandırmayı dener).
     */
    fun run(cfg: EncoderConfig, out: File, cancelled: () -> Boolean, progress: (Float) -> Unit) {
        val codec = try {
            MediaCodec.createByCodecName(cfg.codecName)
        } catch (e: Exception) {
            throw EncoderFailure("Kodlayıcı oluşturulamadı: ${e.message}", e)
        }
        var egl: EglCore? = null
        var muxer: MediaMuxer? = null
        var inputSurface: android.view.Surface? = null
        signal = FrameSignal()
        try {
            try {
                codec.configure(cfg.format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                inputSurface = codec.createInputSurface()
                codec.start()
            } catch (e: Exception) {
                throw EncoderFailure("Kodlayıcı başlatılamadı: ${e.javaClass.simpleName}: ${e.message}", e)
            }
            egl = EglCore()
            val es = egl.windowSurface(inputSurface)
            egl.makeCurrent(es)
            setupGl()

            out.delete()
            muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val mux = Mux(muxer, audio)
            val info = MediaCodec.BufferInfo()
            val frames = ceil(tl.totalUs * Encoders.FPS / 1_000_000.0).toLong()
            for (i in 0 until frames) {
                if (cancelled()) throw InterruptedException()
                val t = i * 1_000_000L / Encoders.FPS
                encoderStep { mux.drain(codec, info, false) }
                drawFrame(t, i)
                egl.presentationTime(es, t * 1000)
                egl.swap(es)
                if (i % 15 == 0L) progress(i.toFloat() / frames)
            }
            encoderStep {
                codec.signalEndOfInputStream()
                mux.drain(codec, info, true)
            }
            mux.finish()
            muxer.stop()
        } finally {
            loaded.values.forEach { releaseRes(it) }
            loaded.clear()
            prefetch.values.forEach { f -> f.cancel(true) }
            prefetch.clear()
            pool.shutdownNow()
            try {
                releaseGl()
            } catch (_: Throwable) {
            }
            try {
                egl?.release()
            } catch (_: Throwable) {
            }
            try {
                codec.stop()
            } catch (_: Throwable) {
            }
            try {
                codec.release()
            } catch (_: Throwable) {
            }
            inputSurface?.release()
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            signal.release()
        }
    }

    private inline fun encoderStep(block: () -> Unit) {
        try {
            block()
        } catch (e: MediaCodec.CodecException) {
            throw EncoderFailure("Kodlayıcı hatası: ${e.diagnosticInfo} ${e.message}", e)
        } catch (e: IllegalStateException) {
            throw EncoderFailure("Kodlayıcı durumu bozuldu: ${e.message}", e)
        }
    }

    // ------------------------------------------------------------------ GL kurulum

    private fun setupGl() {
        shot = Program(Shaders.VERTEX, Shaders.SHOT, "çekim")
        text = Program(Shaders.VERTEX, Shaders.TEXT, "yazı")
        copy = Program(Shaders.VERTEX, Shaders.COPY, "kopya")
        blur = Program(Shaders.VERTEX, Shaders.BLUR, "bulanıklık")
        video = Program(Shaders.VERTEX, Shaders.VIDEO, "video")
        composite = Program(Shaders.VERTEX, Shaders.COMPOSITE, "birleştirme")
        fboA = Fbo(w, h)
        fboB = Fbo(w, h)
        small1 = Fbo(max(16, w / 8), max(9, h / 8))
        small2 = Fbo(max(16, w / 8), max(9, h / 8))
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        Gl.check("kurulum")
    }

    private fun releaseGl() {
        if (!::composite.isInitialized) return
        listOf(shot, text, copy, blur, video, composite).forEach { it.release() }
        listOf(fboA, fboB, small1, small2).forEach { it.release() }
    }

    // ------------------------------------------------------------------ kare

    private fun drawFrame(t: Long, frameIndex: Long) {
        val (a, b, p) = tl.at(t)
        // artık görünmeyen çekimleri bırak
        val keepFrom = a.index
        loaded.keys.filter { it < keepFrom }.forEach { releaseRes(loaded.remove(it)!!) }
        for (k in a.index..min(tl.shots.size - 1, a.index + 2)) schedule(k)

        renderShot(a, fboA, t)
        if (b != null) renderShot(b, fboB, t)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, w, h)
        composite.use()
        composite.tex("uA", 0, fboA.tex)
        composite.tex("uB", 1, if (b != null) fboB.tex else fboA.tex)
        composite.set("uMode", (b?.transition ?: Transition.NONE).ordinal.toFloat())
        composite.set("uT", p)
        composite.set("uAspect", w.toFloat() / h)
        val fm = if (b != null) media.getOrNull(b.index) else null
        composite.set("uFocus", fm?.focusX ?: 0.5f, fm?.focusY ?: 0.5f)
        composite.set("uSeed", (b?.index ?: 0).toFloat())
        composite.set("uGrade", look.ordinal.toFloat())
        val fade = Ramp.up(t, 0, FADE_IN_US) * Ramp.down(t, tl.totalUs - FADE_OUT_US, tl.totalUs)
        composite.set("uFade", fade)
        composite.set("uBar", if (letterbox) ((1f - (w / 2.39f) / h) / 2f).coerceAtLeast(0f) else -1f)
        composite.set("uTime", frameIndex.toFloat() / Encoders.FPS)
        composite.set("uRes", w.toFloat(), h.toFloat())
        Gl.drawQuad(composite)
        Gl.check("birleştirme")
    }

    private fun renderShot(s: Shot, fbo: Fbo, t: Long) {
        val r = ensure(s)
        fbo.bind()
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val u = if (s.visUs > 0) ((t - s.visStartUs).toFloat() / s.visUs).coerceIn(0f, 1f) else 0f
        val v = r.video
        if (v != null) {
            drawVideo(r, v, s, t, fbo)
        } else if (r.tex != 0) {
            val m = r.motion.at(u)
            shot.use()
            shot.tex("uTex", 0, r.tex)
            shot.set("uCenter", m[1], m[2])
            shot.set("uScale", m[0])
            Gl.drawQuad(shot)
        }
        if (r.layers.isNotEmpty()) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            text.use()
            for ((tex, layer, anim) in r.layers) {
                val alpha = anim.alpha(t)
                if (alpha < 0.004f) continue
                val pr = anim.progress(t)
                text.tex("uTex", 0, tex)
                text.set("uRect", layer.x0, layer.y0, layer.x1, layer.y1)
                text.set("uOffset", 0f, anim.rise * (1f - pr))
                text.set("uAlpha", alpha)
                text.set("uScale", anim.scaleFrom + (1f - anim.scaleFrom) * pr)
                Gl.drawQuad(text)
            }
            GLES20.glDisable(GLES20.GL_BLEND)
        }
    }

    private fun drawVideo(r: Res, v: VideoSource, s: Shot, t: Long, target: Fbo) {
        try {
            v.frameAt(s.srcStartUs + max(0L, t - s.visStartUs))
        } catch (e: Exception) {
            // Çözücü bozuldu: hazır kareye geç
            fallbackToStill(r)
            target.bind()
            if (r.tex != 0) {
                shot.use(); shot.tex("uTex", 0, r.tex); shot.set("uCenter", 0.5f, 0.5f); shot.set("uScale", 1f)
                Gl.drawQuad(shot)
            }
            return
        }
        if (!v.hasFrame) return
        val ar = v.displayW.toFloat() / v.displayH
        val fr = w.toFloat() / h
        if (abs(ar - fr) < 0.04f) {
            drawOes(v, 0f, 0f, 1f, 1f, 1f, 1f)
            return
        }
        // Bulanık doldurma arka planı: küçük FBO'ya doldur, iki kez bulanıklaştır, büyüt
        small1.bind()
        if (ar > fr) drawOes(v, 0f, 0f, 1f, 1f, fr / ar, 1f) else drawOes(v, 0f, 0f, 1f, 1f, 1f, ar / fr)
        blur.use()
        repeat(2) {
            small2.bind()
            blur.tex("uTex", 0, small1.tex)
            blur.set("uStep", 1f / small1.w, 0f)
            Gl.drawQuad(blur)
            small1.bind()
            blur.tex("uTex", 0, small2.tex)
            blur.set("uStep", 0f, 1f / small1.h)
            Gl.drawQuad(blur)
        }
        target.bind()
        copy.use()
        copy.tex("uTex", 0, small1.tex)
        copy.set("uDim", 0.5f)
        Gl.drawQuad(copy)
        // Biçim çok farklıysa (yatay video dikey filmde) biraz yakınlaş: içerik büyük görünsün
        val zoom = if (fr < 1.2f) 1.5f else 1.25f
        if (ar > fr) {
            val car = max(fr, ar / zoom)
            val hh = fr / car
            drawOes(v, 0f, 0.5f - hh / 2, 1f, 0.5f + hh / 2, car / ar, 1f)
        } else {
            val car = minOf(fr, ar * zoom)
            val ww = car / fr
            drawOes(v, 0.5f - ww / 2, 0f, 0.5f + ww / 2, 1f, 1f, ar / car)
        }
    }

    private fun drawOes(v: VideoSource, x0: Float, y0: Float, x1: Float, y1: Float, cx: Float, cy: Float) {
        video.use()
        video.tex("uTex", 0, v.tex, android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        video.setMat("uST", v.matrix)
        video.set("uRect", x0, y0, x1, y1)
        video.set("uCrop", cx, cy)
        video.set("uRot", v.rotation.toFloat())
        Gl.drawQuad(video)
    }

    // ------------------------------------------------------------------ malzeme

    private fun schedule(i: Int) {
        if (loaded.containsKey(i) || prefetch.containsKey(i)) return
        val m = media.getOrNull(i) ?: return
        prefetch[i] = pool.submit<Prepared> {
            val bmp = m.frame?.let { decode(it) }
            val layers = m.layers.mapNotNull { (make, anim) -> make()?.let { it to anim } }
            Prepared(bmp, layers)
        }
    }

    private fun decode(f: File): Bitmap? =
        BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })

    private fun ensure(s: Shot): Res {
        loaded[s.index]?.let { return it }
        schedule(s.index)
        val prepared = try {
            prefetch.remove(s.index)!!.get()
        } catch (e: Exception) {
            Prepared(null, emptyList())
        }
        val m = media[s.index]
        val r = Res(media = m)
        if (prepared.frame != null) {
            r.tex = Gl.upload(prepared.frame)
            prepared.frame.recycle()
        }
        r.motion = Motion.forShot(s.item.kind, s.index, s.visUs, m.focusX, m.focusY, m.fullBleed)
        for ((layer, anim) in prepared.layers) {
            val tex = Gl.upload(layer.bmp)
            layer.bmp.recycle()
            r.layers += Triple(tex, layer, anim)
        }
        if (m.video != null) {
            try {
                r.video = VideoSource(ctx, m.video, s.srcStartUs, signal)
            } catch (e: Exception) {
                fallbackToStill(r)
            }
        }
        loaded[s.index] = r
        return r
    }

    private fun fallbackToStill(r: Res) {
        r.video?.let {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        r.video = null
        r.videoFailed = true
        if (r.tex == 0) {
            val f = try {
                r.media.still?.invoke()
            } catch (_: Exception) {
                null
            }
            val bmp = f?.let { decode(it) }
            if (bmp != null) {
                r.tex = Gl.upload(bmp)
                bmp.recycle()
            }
        }
    }

    private fun releaseRes(r: Res) {
        Gl.deleteTexture(r.tex)
        r.layers.forEach { Gl.deleteTexture(it.first) }
        try {
            r.video?.release()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ MP4 yazımı

    /** Video örneklerini yazar; her video örneğinden önce o ana kadarki ses örneklerini araya katar. */
    private class Mux(private val muxer: MediaMuxer, private val audio: EncodedTrack?) {
        private var videoTrack = -1
        private var audioTrack = -1
        private var started = false
        private var audioIdx = 0
        private val raf = audio?.let { RandomAccessFile(it.file, "r") }
        private var abuf = ByteBuffer.allocate(8192)
        private val ainfo = MediaCodec.BufferInfo()
        private var idle = 0

        fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, untilEos: Boolean) {
            idle = 0
            while (true) {
                val oi = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
                when {
                    oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (started) throw EncoderFailure("Kodlayıcı biçimi iki kez değişti")
                        videoTrack = muxer.addTrack(codec.outputFormat)
                        if (audio != null) audioTrack = muxer.addTrack(audio.format)
                        muxer.start()
                        started = true
                    }
                    oi >= 0 -> {
                        val buf = codec.getOutputBuffer(oi)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0) {
                            if (!started) throw EncoderFailure("Kodlayıcı biçim bildirmeden veri verdi")
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            writeAudioUntil(info.presentationTimeUs)
                            muxer.writeSampleData(videoTrack, buf, info)
                        }
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(oi, false)
                        if (eos) return
                    }
                    oi == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!untilEos) return
                        if (++idle > 500) throw EncoderFailure("Kodlayıcı bitiş sinyali vermedi")
                    }
                }
            }
        }

        private fun writeAudioUntil(us: Long) {
            val a = audio ?: return
            while (audioIdx < a.samples.size && a.samples[audioIdx].ptsUs <= us) {
                val s = a.samples[audioIdx++]
                if (abuf.capacity() < s.size) abuf = ByteBuffer.allocate(s.size * 2)
                abuf.clear()
                raf!!.seek(s.offset)
                raf.readFully(abuf.array(), 0, s.size)
                abuf.limit(s.size)
                ainfo.set(0, s.size, s.ptsUs, s.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                muxer.writeSampleData(audioTrack, abuf, ainfo)
            }
        }

        fun finish() {
            if (!started) throw EncoderFailure("Kodlayıcı hiç çıktı vermedi")
            writeAudioUntil(Long.MAX_VALUE)
            raf?.close()
        }
    }

    companion object {
        const val FADE_IN_US = 1_000_000L
        const val FADE_OUT_US = 2_500_000L
    }
}

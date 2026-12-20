package com.ailefilmi.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface

/** SurfaceTexture'a gelen kareleri bekletmek için ortak dinleyici iş parçacığı. */
class FrameSignal {
    private val thread = HandlerThread("kare-sinyali").apply { start() }
    val handler = Handler(thread.looper)
    private val lock = Object()
    private var ready = false

    val listener = SurfaceTexture.OnFrameAvailableListener {
        synchronized(lock) {
            ready = true
            lock.notifyAll()
        }
    }

    fun reset() = synchronized(lock) { ready = false }

    /** Kare gelirse true; [timeoutMs] içinde gelmezse false. */
    fun await(timeoutMs: Long): Boolean = synchronized(lock) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!ready) {
            val left = end - SystemClock.uptimeMillis()
            if (left <= 0) return false
            lock.wait(left)
        }
        ready = false
        true
    }

    fun release() = thread.quitSafely()
}

/**
 * Bir videoyu GL dokusuna kare kare çözer. [frameAt] istenen kaynak zamanındaki (≤) en son kareyi
 * dokuya getirir; video bitince son karede kalır. GL bağlamı geçerli iş parçacığında kullanılmalı.
 */
class VideoSource(ctx: Context, uri: Uri, startUs: Long, private val signal: FrameSignal) {
    val tex = Gl.externalTexture()
    private val st = SurfaceTexture(tex)
    private val surface: Surface
    val matrix = FloatArray(16)
    /** Saat yönünde dönüş ve döndürülmüş (gösterim) boyutları. */
    val rotation: Int
    val displayW: Int
    val displayH: Int

    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var pending = -1
    private var pendingPts = 0L
    private var inputDone = false
    private var outputDone = false
    var hasFrame = false
        private set

    init {
        st.setOnFrameAvailableListener(signal.listener, signal.handler)
        surface = Surface(st)
        try {
            extractor.setDataSource(ctx, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IllegalStateException("Videoda görüntü izi yok")
            val fmt = extractor.getTrackFormat(track)
            var rot = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.getInteger(MediaFormat.KEY_ROTATION) else -1
            if (rot < 0) rot = retrieverRotation(ctx, uri)
            rotation = ((rot % 360) + 360) % 360
            fmt.setInteger(MediaFormat.KEY_ROTATION, 0)
            val w = fmt.getInteger(MediaFormat.KEY_WIDTH)
            val h = fmt.getInteger(MediaFormat.KEY_HEIGHT)
            if (rotation == 90 || rotation == 270) {
                displayW = h; displayH = w
            } else {
                displayW = w; displayH = h
            }
            extractor.selectTrack(track)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(fmt, surface, null, 0)
                codec.start()
            } catch (e: Exception) {
                codec.release()
                throw e
            }
        } catch (e: Exception) {
            extractor.release()
            surface.release()
            st.release()
            Gl.deleteTexture(tex)
            throw e
        }
    }

    /** Kaynak zamanı [us] için kareyi hazırlar. */
    fun frameAt(us: Long) {
        val deadline = SystemClock.uptimeMillis() + 4_000
        while (true) {
            if (pending < 0 && !next(deadline)) return
            if (pendingPts > us && hasFrame) return
            val cur = pending
            pending = -1
            if (!hasFrame && pendingPts > us) {
                render(cur)
                return
            }
            val more = next(deadline)
            if (!more || pendingPts > us) {
                render(cur)
                return
            }
            codec.releaseOutputBuffer(cur, false)
        }
    }

    private fun render(index: Int) {
        signal.reset()
        codec.releaseOutputBuffer(index, true)
        if (signal.await(2_500)) {
            st.updateTexImage()
            st.getTransformMatrix(matrix)
            hasFrame = true
        }
    }

    /** Bir sonraki çıkış tamponunu [pending]'e alır; video bittiyse false. */
    private fun next(deadline: Long): Boolean {
        while (SystemClock.uptimeMillis() < deadline) {
            if (outputDone) return false
            if (!inputDone) {
                val ii = codec.dequeueInputBuffer(2_000)
                if (ii >= 0) {
                    val buf = codec.getInputBuffer(ii)!!
                    val n = extractor.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(ii, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 5_000)
            if (oi >= 0) {
                val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (eos) outputDone = true
                if (info.size > 0 || !eos) {
                    pending = oi
                    pendingPts = info.presentationTimeUs
                    return true
                }
                codec.releaseOutputBuffer(oi, false)
                return false
            }
        }
        outputDone = true
        return false
    }

    fun release() {
        try {
            if (pending >= 0) codec.releaseOutputBuffer(pending, false)
        } catch (_: Exception) {
        }
        try {
            codec.stop()
        } catch (_: Exception) {
        }
        codec.release()
        extractor.release()
        surface.release()
        st.release()
        Gl.deleteTexture(tex)
    }

    companion object {
        fun retrieverRotation(ctx: Context, uri: Uri): Int {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(ctx, uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } catch (_: Exception) {
                0
            } finally {
                r.release()
            }
        }

        /** Videonun ses izi var mı? */
        fun hasAudio(ctx: Context, uri: Uri): Boolean {
            val ex = MediaExtractor()
            return try {
                ex.setDataSource(ctx, uri, null)
                (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            } catch (_: Exception) {
                false
            } finally {
                ex.release()
            }
        }
    }
}

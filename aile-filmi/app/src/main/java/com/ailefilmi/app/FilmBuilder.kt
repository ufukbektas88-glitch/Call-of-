package com.ailefilmi.app

import android.graphics.Matrix
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min

/** Zaman damgalı bir bölüm başlangıcı (YouTube bölüm listesi için). */
data class Mark(val title: String, val startMs: Long)

class Film(val composition: Composition, val marks: List<Mark>, val totalMs: Long)

/** Kurgunun girdileri: işlenmiş kare dosyaları + kartlar. */
class FilmSpec(
    val settings: Settings,
    val chapters: List<Chapter>,
    /** Fotoğraf uri → 16:9 işlenmiş kare. Videolar burada yer almaz. */
    val frames: Map<String, File>,
    val intro: File,
    val chapterCards: List<File>,
    val outro: File,
)

@UnstableApi
class FilmBuilder(private val width: Int, private val height: Int) {

    fun build(spec: FilmSpec, musicSegs: List<Selector.Seg>, musicFiles: Map<Mood, File>, ownMusic: Uri?): Film {
        val s = spec.settings
        val photoMs = s.photoSec * 1000L
        val maxVideoMs = s.maxVideoSec * 1000L
        val items = ArrayList<EditedMediaItem>()
        val marks = ArrayList<Mark>()
        var t = 0L
        fun add(item: EditedMediaItem, ms: Long) {
            items += item
            t += ms
        }

        marks += Mark("Giriş", 0L)
        add(imageItem(spec.intro, Config.INTRO_MS, null), Config.INTRO_MS)
        var n = 0
        spec.chapters.forEachIndexed { ci, ch ->
            if (ci > 0) marks += Mark(ch.title, t) else marks += Mark(ch.title, Config.INTRO_MS)
            add(imageItem(spec.chapterCards[ci], Config.TITLE_MS, null), Config.TITLE_MS)
            ch.clips.forEach { clip ->
                if (clip.isVideo) {
                    val (item, ms) = videoItem(clip, maxVideoMs)
                    add(item, ms)
                } else {
                    val f = spec.frames[clip.uri] ?: return@forEach
                    add(imageItem(f, photoMs, KenBurns(photoMs * 1000, zoomIn = n % 2 == 0)), photoMs)
                    n++
                }
            }
        }
        add(imageItem(spec.outro, Config.OUTRO_MS, null), Config.OUTRO_MS)

        val sequences = arrayListOf(EditedMediaItemSequence(items))
        when {
            s.music == MusicMode.AUTO && musicSegs.isNotEmpty() ->
                sequences += EditedMediaItemSequence(musicSegs.map { musicItem(it, musicFiles.getValue(it.mood)) })
            s.music == MusicMode.OWN && ownMusic != null ->
                sequences += EditedMediaItemSequence(listOf(ownMusicItem(ownMusic)), /* isLooping= */ true)
        }
        val composition = Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(true)
            .build()
        return Film(composition, marks, t)
    }

    private fun imageItem(f: File, ms: Long, kb: KenBurns?): EditedMediaItem {
        val us = ms * 1000
        val effects = listOfNotNull<androidx.media3.common.Effect>(kb, fit(), Fade(us))
        return EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(f)))
            .setDurationUs(us)
            .setFrameRate(30)
            .setRemoveAudio(true)
            .setEffects(Effects(emptyList(), effects))
            .build()
    }

    /** Video: en çok [maxMs] sn; uzunsa başlangıçtan biraz sonrasından kırpılır. Dönüş: (kalem, süre ms). */
    private fun videoItem(clip: Clip, maxMs: Long): Pair<EditedMediaItem, Long> {
        val start = if (clip.durationMs > maxMs) min(2000L, clip.durationMs - maxMs) else 0L
        val len = min(clip.durationMs - start, maxMs)
        val mi = MediaItem.Builder()
            .setUri(clip.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).setEndPositionMs(start + len).build(),
            )
            .build()
        val item = EditedMediaItem.Builder(mi)
            .setEffects(Effects(emptyList(), listOf(fit(), Fade(len * 1000))))
            .build()
        return item to len
    }

    private fun musicItem(seg: Selector.Seg, file: File): EditedMediaItem {
        val mi = MediaItem.Builder()
            .setUri(Uri.fromFile(file))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(seg.startMs).setEndPositionMs(seg.endMs).build(),
            )
            .build()
        // Videolu kısımlarda konuşma/ortam sesi bastırılmasın diye müzik kısılır.
        val gain = if (seg.duck) DUCK_GAIN else 1f
        return EditedMediaItem.Builder(mi)
            .setRemoveVideo(true)
            .setEffects(Effects(listOf(FadeAudio(seg.lengthMs, 1200, 1500, gain)), emptyList()))
            .build()
    }

    private fun ownMusicItem(uri: Uri): EditedMediaItem {
        val mixer = ChannelMixingAudioProcessor()
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(1, 2).scaleBy(0.5f))
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(0.5f))
        return EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setRemoveVideo(true)
            .setEffects(Effects(listOf(mixer), emptyList()))
            .build()
    }

    private fun fit() = Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)

    companion object {
        const val DUCK_GAIN = 0.5f
    }
}

/** Efektlere verilen zaman damgası kalem başına mı kurgu boyunca mı geldiği bilinmediği için ilk kare sıfır sayılır. */
private abstract class ItemClock {
    private var t0 = -1L
    fun rel(presentationTimeUs: Long): Long {
        if (t0 < 0) t0 = presentationTimeUs
        return presentationTimeUs - t0
    }
}

/** Yavaş yaklaşma/uzaklaşma. */
@UnstableApi
private class KenBurns(private val totalUs: Long, private val zoomIn: Boolean) : ItemClock(), MatrixTransformation {
    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val p = (rel(presentationTimeUs).toFloat() / totalUs).coerceIn(0f, 1f)
        val s = 1f + 0.06f * (if (zoomIn) p else 1f - p)
        return Matrix().apply { postScale(s, s) }
    }
}

/** Her kalemin başında ve sonunda siyaha kararma. */
@UnstableApi
private class Fade(private val totalUs: Long) : ItemClock(), RgbMatrix {
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
        val t = rel(presentationTimeUs)
        val fade = Config.FADE_MS * 1000f
        val f = minOf(t / fade, (totalUs - t) / fade).coerceIn(0f, 1f)
        return floatArrayOf(
            f, 0f, 0f, 0f,
            0f, f, 0f, 0f,
            0f, 0f, f, 0f,
            0f, 0f, 0f, 1f,
        )
    }
}

/** Müzik diliminin başında/sonunda ses yumuşatma ve sabit kazanç (16-bit PCM). */
@UnstableApi
class FadeAudio(private val totalMs: Long, private val inMs: Long, private val outMs: Long, private val gain: Float) :
    BaseAudioProcessor() {
    private var frame = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val ch = inputAudioFormat.channelCount
        val sr = inputAudioFormat.sampleRate
        val total = totalMs * sr / 1000
        val inF = (inMs * sr / 1000).coerceAtLeast(1)
        val outF = (outMs * sr / 1000).coerceAtLeast(1)
        val frames = inputBuffer.remaining() / (2 * ch)
        val out = replaceOutputBuffer(frames * 2 * ch)
        repeat(frames) {
            val g = gain * minOf(1f, frame.toFloat() / inF, (total - frame).toFloat() / outF).coerceAtLeast(0f)
            repeat(ch) { out.putShort((inputBuffer.short * g).toInt().coerceIn(-32768, 32767).toShort()) }
            frame++
        }
        out.flip()
    }

    override fun onFlush() {
        frame = 0
    }
}

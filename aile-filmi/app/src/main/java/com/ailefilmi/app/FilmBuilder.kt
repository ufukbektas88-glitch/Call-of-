package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.media3.common.MediaItem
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
import java.io.FileOutputStream

/** Zaman damgalı bir bölüm başlangıcı (YouTube bölüm listesi için). */
data class Mark(val title: String, val startMs: Long)

class Film(val composition: Composition, val marks: List<Mark>, val totalMs: Long)

@UnstableApi
class FilmBuilder(private val ctx: Context, private val width: Int, private val height: Int) {

    fun build(title: String, chapters: List<Chapter>, music: Uri?): Film {
        val items = ArrayList<EditedMediaItem>()
        val marks = ArrayList<Mark>()
        var t = 0L

        fun add(item: EditedMediaItem, ms: Long) {
            items += item
            t += ms
        }

        marks += Mark("Giriş", 0L)
        val years = chapters.mapNotNull { c -> c.clips.firstOrNull { it.timeMs >= 0 }?.timeMs }
        val sub = if (years.isNotEmpty()) Chapters.title(years.min(), years.max()) else ""
        add(card("kapak", title, sub), Config.TITLE_MS)

        var n = 0
        chapters.forEachIndexed { ci, ch ->
            marks += Mark(ch.title, t)
            add(card("bolum$ci", ch.title, "Bölüm ${ci + 1}"), Config.TITLE_MS)
            ch.clips.forEach { clip ->
                add(if (clip.isVideo) videoItem(clip) else photoItem(clip, n), if (clip.isVideo) clip.durationMs else Config.PHOTO_MS)
                n++
            }
        }
        add(card("son", "Devam edecek…", ""), Config.TITLE_MS)

        val sequences = arrayListOf(EditedMediaItemSequence(items))
        if (music != null) sequences += EditedMediaItemSequence(listOf(musicItem(music)), /* isLooping= */ true)

        val composition = Composition.Builder(sequences)
            .experimentalSetForceAudioTrack(true)
            .build()
        return Film(composition, marks, t)
    }

    private fun photoItem(clip: Clip, index: Int): EditedMediaItem {
        val us = Config.PHOTO_MS * 1000
        return EditedMediaItem.Builder(MediaItem.fromUri(clip.uri))
            .setDurationUs(us)
            .setFrameRate(30)
            .setRemoveAudio(true)
            .setEffects(Effects(emptyList(), listOf(KenBurns(us, zoomIn = index % 2 == 0), fit(), Fade(us))))
            .build()
    }

    private fun videoItem(clip: Clip): EditedMediaItem {
        val us = clip.durationMs * 1000
        return EditedMediaItem.Builder(MediaItem.fromUri(clip.uri))
            .setEffects(Effects(emptyList(), listOf(fit(), Fade(us))))
            .build()
    }

    private fun musicItem(uri: Uri): EditedMediaItem {
        // Müzik, videoların kendi sesini bastırmasın diye kısılır.
        val mixer = ChannelMixingAudioProcessor()
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(1, 2).scaleBy(0.4f))
        mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(0.4f))
        return EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setRemoveVideo(true)
            .setEffects(Effects(listOf(mixer), emptyList()))
            .build()
    }

    private fun fit() = Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)

    /** Başlık kartı: siyah zemin, ortalanmış yazı. */
    private fun card(name: String, line1: String, line2: String): EditedMediaItem {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(18, 14, 11))
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(247, 240, 226)
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        }
        var size = height * 0.10f
        p.textSize = size
        while (p.measureText(line1) > width * 0.86f && size > 12f) {
            size *= 0.92f
            p.textSize = size
        }
        c.drawText(line1, width / 2f, height * 0.50f, p)
        if (line2.isNotEmpty()) {
            p.textSize = height * 0.045f
            p.color = Color.rgb(200, 184, 150)
            c.drawText(line2, width / 2f, height * 0.50f + height * 0.09f, p)
        }
        val f = File(ctx.cacheDir, "kart_$name.png")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        val us = Config.TITLE_MS * 1000
        return EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(f)))
            .setDurationUs(us)
            .setFrameRate(30)
            .setRemoveAudio(true)
            .setEffects(Effects(emptyList(), listOf(fit(), Fade(us))))
            .build()
    }
}

/**
 * Efektlere verilen zaman damgası kalem başına mı yoksa kurgu boyunca mı geliyor
 * bilinmediği için ilk karenin zamanı sıfır sayılır.
 */
private abstract class ItemClock {
    private var t0 = -1L
    fun rel(presentationTimeUs: Long): Long {
        if (t0 < 0) t0 = presentationTimeUs
        return presentationTimeUs - t0
    }
}

@UnstableApi
private class KenBurns(private val totalUs: Long, private val zoomIn: Boolean) : ItemClock(), MatrixTransformation {
    override fun getMatrix(presentationTimeUs: Long): Matrix {
        val p = (rel(presentationTimeUs).toFloat() / totalUs).coerceIn(0f, 1f)
        val s = 1f + 0.08f * (if (zoomIn) p else 1f - p)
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

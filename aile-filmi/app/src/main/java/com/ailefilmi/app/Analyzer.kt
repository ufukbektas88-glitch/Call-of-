package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Seçilen dosyadan tarih, süre, netlik ve parmak izi çıkarır. Okunamazsa null. */
class Analyzer(private val ctx: Context) {

    fun analyze(uri: Uri, isVideo: Boolean): Clip? = try {
        if (isVideo) analyzeVideo(uri) else analyzePhoto(uri)
    } catch (e: Exception) {
        null
    }

    private fun analyzePhoto(uri: Uri): Clip? {
        val bmp = Bitmaps.decode(ctx, uri, 160) ?: return null
        val small = Bitmap.createScaledBitmap(bmp, 128, (128f * bmp.height / bmp.width).toInt().coerceAtLeast(3), true)
        val gray = IntArray(small.width * small.height)
        val px = IntArray(gray.size)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        for (i in px.indices) gray[i] = luma(px[i])
        val sharp = ImageStats.laplacianVariance(gray, small.width, small.height)

        val tiny = Bitmap.createScaledBitmap(bmp, 8, 8, true)
        val tp = IntArray(64)
        tiny.getPixels(tp, 0, 8, 0, 0, 8, 8)
        val hash = ImageStats.averageHash(IntArray(64) { luma(tp[it]) })

        return Clip(uri.toString(), false, photoTime(uri), sharpness = sharp, hash = hash)
    }

    private fun analyzeVideo(uri: Uri): Clip? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            val date = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            val t = parseVideoDate(date).takeIf { it >= 0 } ?: queryTaken(uri)
            return Clip(uri.toString(), true, t, durationMs = dur)
        } finally {
            r.release()
        }
    }

    private fun photoTime(uri: Uri): Long {
        ctx.contentResolver.openInputStream(uri)?.use { s ->
            val exif = ExifInterface(s)
            val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            if (raw != null) {
                val t = try {
                    SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)?.time ?: -1L
                } catch (e: Exception) {
                    -1L
                }
                if (t >= 0) return t
            }
        }
        return queryTaken(uri)
    }

    private fun queryTaken(uri: Uri): Long = try {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { v -> v > 0 } else null
        } ?: -1L
    } catch (e: Exception) {
        -1L
    }

    private fun parseVideoDate(s: String?): Long {
        if (s.isNullOrBlank()) return -1L
        return try {
            val f = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            f.parse(s.substringBefore('.').removeSuffix("Z"))?.time ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    private fun luma(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)).toInt()
}

object Bitmaps {
    /** Uzun kenarı en az [minSide] piksel olacak şekilde, EXIF yönüne göre döndürerek açar. */
    fun decode(ctx: Context, uri: Uri, minSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= minSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val orientation = ctx.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
}

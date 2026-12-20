package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.sqrt

/**
 * İki aşamalı çözümleme. [cheap]: küçük resimden netlik, parmak izi, pozlama (tüm arşiv için hızlı).
 * [deep]: ML Kit ile etiket + yüz/gülümseme/göz (yalnızca ön elemeyi geçen adaylar için).
 * Tüm modeller cihazdadır; hiçbir görüntü dışarı gönderilmez.
 */
class Analyzer(private val ctx: Context) {
    private val labeler = ThreadLocal.withInitial {
        ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.5f).build())
    }
    private val detector = ThreadLocal.withInitial {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.06f)
                .build(),
        )
    }

    fun thumbnail(a: Asset, side: Int = 512): Bitmap? = thumbnail(a.uri, side)

    fun thumbnail(uri: android.net.Uri, side: Int = 512): Bitmap? = try {
        ctx.contentResolver.loadThumbnail(uri, Size(side, side), null)
    } catch (e: Exception) {
        try {
            Bitmaps.decode(ctx, uri, side)
        } catch (e2: Exception) {
            null
        }
    }

    /** Fotoğraf: hızlı ölçümler. Okunamazsa null. */
    fun cheap(a: Asset): Clip? {
        val bmp = thumbnail(a) ?: return null
        try {
            val w = 128
            val h = (w.toFloat() * bmp.height / bmp.width).toInt().coerceAtLeast(3)
            val small = Bitmap.createScaledBitmap(bmp, w, h, true)
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)
            val gray = IntArray(px.size) { luma(px[it]) }
            val mean = gray.average()
            val sd = sqrt(gray.sumOf { (it - mean) * (it - mean) } / gray.size)
            val sharp = ImageStats.laplacianVariance(gray, w, h)
            val tiny = Bitmap.createScaledBitmap(bmp, 8, 8, true)
            val tp = IntArray(64)
            tiny.getPixels(tp, 0, 8, 0, 0, 8, 8)
            val hash = ImageStats.averageHash(IntArray(64) { luma(tp[it]) })
            val sw = if (a.width > 0) a.width else bmp.width
            val sh = if (a.height > 0) a.height else bmp.height
            return Clip(
                uri = a.uri.toString(), isVideo = false, timeMs = photoTime(a),
                width = sw, height = sh, sharpness = sharp, hash = hash,
                brightness = mean.toFloat(), contrast = sd.toFloat(),
            )
        } finally {
            bmp.recycle()
        }
    }

    fun video(a: Asset): Clip = Clip(
        uri = a.uri.toString(), isVideo = true, timeMs = if (a.takenMs >= 0) a.takenMs else a.modifiedMs,
        durationMs = a.durationMs, width = a.width, height = a.height,
    )

    /** ML Kit: etiketler → kategori/çöp, yüzler → sayı/boyut/gülümseme/göz. */
    fun deep(c: Clip): Clip {
        val bmp = thumbnail(android.net.Uri.parse(c.uri), 640) ?: return c
        try {
            val img = InputImage.fromBitmap(bmp, 0)
            val labels = Tasks.await(labeler.get()!!.process(img)).associate { it.text.lowercase() to it.confidence }
            val faces = Tasks.await(detector.get()!!.process(img))
            var area = 0f
            var fx = 0.5f
            var fy = 0.4f
            var smile = 0f
            var eyes = 0f
            var counted = 0
            var eyesCounted = 0
            val frame = (bmp.width * bmp.height).toFloat()
            for (f in faces) {
                val b = f.boundingBox
                val a = b.width() * b.height() / frame
                if (a > area) {
                    area = a
                    fx = (b.centerX().toFloat() / bmp.width).coerceIn(0f, 1f)
                    fy = (b.centerY().toFloat() / bmp.height).coerceIn(0f, 1f)
                }
                f.smilingProbability?.let { smile += it; counted++ }
                val l = f.leftEyeOpenProbability
                val r = f.rightEyeOpenProbability
                if (l != null && r != null) {
                    eyes += minOf(l, r)
                    eyesCounted++
                }
            }
            return c.copy(
                faces = faces.size,
                smile = if (counted > 0) smile / counted else 0f,
                eyesOpen = if (eyesCounted > 0) eyes / eyesCounted else 0f,
                faceArea = area, faceX = fx, faceY = fy,
                category = Categories.categorize(labels, faces.size, area),
                junk = Categories.isJunk(labels),
            )
        } catch (e: Exception) {
            return c
        } finally {
            bmp.recycle()
        }
    }

    fun close() {
        // ThreadLocal istemcileri iş parçacıkları bitince toplanır; açıkça kapatılacak paylaşılan kaynak yok.
    }

    private fun photoTime(a: Asset): Long {
        if (a.takenMs >= 0) return a.takenMs
        try {
            ctx.contentResolver.openInputStream(a.uri)?.use { s ->
                val exif = ExifInterface(s)
                val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                if (raw != null) {
                    val t = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)?.time ?: -1L
                    if (t > 0) return t
                }
            }
        } catch (e: Exception) {
            // EXIF yok ya da bozuk: dosya tarihine düş.
        }
        return if (a.modifiedMs > 0) a.modifiedMs else -1L
    }

    private fun luma(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)).toInt()
}

object Bitmaps {
    /** Uzun kenarı en az [minSide] piksel olacak şekilde, EXIF yönüne göre döndürerek açar. */
    fun decode(ctx: Context, uri: android.net.Uri, minSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= minSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val orientation = try {
            ctx.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
}

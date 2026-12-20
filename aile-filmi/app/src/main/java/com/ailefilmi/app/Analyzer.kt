package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.sqrt

/**
 * Çözümleme. [photo]: tek küçük resimden netlik, parmak izi, pozlama, ML Kit etiketleri, yüzler
 * (gülümseme/göz/nokta) ve her yüzün kimlik imzası. [video]: birkaç örnek karede yüzler ve imzalar.
 * Tüm modeller cihazdadır; hiçbir görüntü dışarı gönderilmez. Sonuçlar [AnalysisCache]'te saklanır.
 */
class Analyzer(private val ctx: Context) {
    private val labeler = ThreadLocal.withInitial {
        ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.5f).build())
    }
    private val detector = ThreadLocal.withInitial {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.05f)
                .build(),
        )
    }
    val faceNet: FaceNet? by lazy { FaceNet.get(ctx) }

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

    /** Fotoğraf: tam çözümleme. Okunamazsa null. Bulanık/karanlık karelerde ML adımı atlanır. */
    fun photo(a: Asset): Clip? {
        val bmp = thumbnail(a, 640) ?: return null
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
            val base = Clip(
                uri = a.uri.toString(), isVideo = false, timeMs = photoTime(a),
                width = sw, height = sh, sharpness = sharp, hash = hash,
                brightness = mean.toFloat(), contrast = sd.toFloat(),
            )
            if (unusable(base)) return base
            return deep(base, bmp, a.uri)
        } finally {
            bmp.recycle()
        }
    }

    /** Video: örnek karelerde yüzler ve imzalar; ortadaki karede etiketler. */
    fun video(a: Asset): Clip {
        val c = Clip(
            uri = a.uri.toString(), isVideo = true, timeMs = Dates.resolve(a.takenMs, a.modifiedMs, a.name),
            durationMs = a.durationMs, width = a.width, height = a.height,
        )
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, a.uri)
            val dur = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: a.durationMs) * 1000
            if (dur <= 0) return c
            val n = (dur / 2_500_000L).toInt().coerceIn(3, 8)
            val samples = ArrayList<VideoSample>()
            var labels: Map<String, Float> = emptyMap()
            for (k in 0 until n) {
                val t = (dur * (k + 0.5) / n).toLong()
                val f = r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640) ?: continue
                try {
                    val img = InputImage.fromBitmap(f, 0)
                    if (k == n / 2) labels = try {
                        Tasks.await(labeler.get()!!.process(img)).associate { it.text.lowercase() to it.confidence }
                    } catch (e: Exception) {
                        emptyMap()
                    }
                    val faces = faces(f, null)
                    samples += VideoSample(t, faces, sharpness(f).toFloat())
                } finally {
                    f.recycle()
                }
            }
            val all = samples.flatMap { it.faces }
            return c.copy(
                samples = samples, faces = samples.maxOfOrNull { it.faces.size } ?: 0,
                smile = all.map { it.smile }.average().toFloat().takeIf { !it.isNaN() } ?: 0f,
                faceArea = all.maxOfOrNull { it.area } ?: 0f,
                category = Categories.categorize(labels, all.size, all.maxOfOrNull { it.area } ?: 0f),
                tags = Tags.of(labels),
            )
        } catch (e: Exception) {
            return c
        } finally {
            try {
                r.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun unusable(c: Clip) = c.sharpness < Config.BLUR_MIN || c.brightness < 22f || (c.brightness > 245f && c.contrast < 12f)

    /** ML Kit: etiketler → kategori/çöp/konu bitleri, yüzler → imza + gülümseme/göz. */
    private fun deep(c: Clip, bmp: Bitmap, uri: android.net.Uri): Clip {
        try {
            val img = InputImage.fromBitmap(bmp, 0)
            val labels = Tasks.await(labeler.get()!!.process(img)).associate { it.text.lowercase() to it.confidence }
            val faces = faces(bmp, uri)
            return withFaces(c, faces).copy(
                category = Categories.categorize(labels, faces.size, faces.maxOfOrNull { it.area } ?: 0f),
                junk = Categories.isJunk(labels),
                tags = Tags.of(labels),
            )
        } catch (e: Exception) {
            return c
        }
    }

    /**
     * Yüzleri bulur ve imzalarını çıkarır. Küçük yüzler için ([uri] verilmişse) görüntü bir kez daha
     * yüksek çözünürlükte açılır; imza kalitesi yüz boyutuyla artar.
     */
    private fun faces(bmp: Bitmap, uri: android.net.Uri?): List<Face> {
        val found = Tasks.await(detector.get()!!.process(InputImage.fromBitmap(bmp, 0)))
        if (found.isEmpty()) return emptyList()
        val net = faceNet
        var hi: Bitmap? = null
        var hiTried = false
        val out = ArrayList<Face>(found.size)
        try {
            for (f in found) {
                val b = f.boundingBox
                val pts = HashMap<Align.Point, Pair<Float, Float>>()
                // Sol/sağ, görüntüdeki x konumuna göre (ayna selfie'lerde de doğru eşleşsin)
                val e1 = f.getLandmark(FaceLandmark.LEFT_EYE)?.position
                val e2 = f.getLandmark(FaceLandmark.RIGHT_EYE)?.position
                if (e1 != null && e2 != null) {
                    val (l, r) = if (e1.x <= e2.x) e1 to e2 else e2 to e1
                    pts[Align.Point.EYE_L] = l.x to l.y
                    pts[Align.Point.EYE_R] = r.x to r.y
                }
                f.getLandmark(FaceLandmark.NOSE_BASE)?.position?.let { pts[Align.Point.NOSE_BASE] = it.x to it.y }
                val m1 = f.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
                val m2 = f.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
                if (m1 != null && m2 != null) {
                    val (l, r) = if (m1.x <= m2.x) m1 to m2 else m2 to m1
                    pts[Align.Point.MOUTH_L] = l.x to l.y
                    pts[Align.Point.MOUTH_R] = r.x to r.y
                }
                var emb: FloatArray? = null
                var px = b.width().toFloat()
                if (net != null && b.width() >= 22) {
                    var src = bmp
                    var k = 1f
                    if (b.width() < 100 && uri != null) {
                        if (!hiTried) {
                            hiTried = true
                            hi = try {
                                Bitmaps.decode(ctx, uri, 1600)
                            } catch (e: Exception) {
                                null
                            }
                        }
                        hi?.let { h -> if (h.width > bmp.width) { src = h; k = h.width.toFloat() / bmp.width } }
                    }
                    val scaled = pts.mapValues { (_, p) -> p.first * k to p.second * k }
                    val t = Align.toChip(scaled)
                    if (t != null) {
                        val chip = FaceNet.chip(src, t)
                        try {
                            emb = net.embed(chip)
                        } finally {
                            chip.recycle()
                        }
                        px = b.width() * k
                    }
                }
                out += Face(
                    x = b.left.toFloat() / bmp.width, y = b.top.toFloat() / bmp.height,
                    w = b.width().toFloat() / bmp.width, h = b.height().toFloat() / bmp.height,
                    smile = f.smilingProbability ?: 0f,
                    eyes = minOf(f.leftEyeOpenProbability ?: 0.5f, f.rightEyeOpenProbability ?: 0.5f),
                    px = px, emb = emb,
                )
            }
        } finally {
            hi?.recycle()
        }
        return out
    }

    private fun sharpness(bmp: Bitmap): Double {
        val w = 128
        val h = (w.toFloat() * bmp.height / bmp.width).toInt().coerceAtLeast(3)
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        return ImageStats.laplacianVariance(IntArray(px.size) { luma(px[it]) }, w, h)
    }

    fun close() {
        // ThreadLocal istemcileri iş parçacıkları bitince toplanır; açıkça kapatılacak paylaşılan kaynak yok.
    }

    private fun photoTime(a: Asset): Long {
        if (a.takenMs >= 0) return Dates.resolve(a.takenMs, a.modifiedMs, a.name)
        try {
            ctx.contentResolver.openInputStream(a.uri)?.use { s ->
                val exif = ExifInterface(s)
                val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                if (raw != null) {
                    val t = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)?.time ?: -1L
                    if (t > 0) return Dates.resolve(t, a.modifiedMs, a.name)
                }
            }
        } catch (e: Exception) {
            // EXIF yok ya da bozuk: dosya tarihine düş.
        }
        return Dates.resolve(-1, a.modifiedMs, a.name)
    }

    private fun luma(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)).toInt()

    companion object {
        /** Yüz listesinden kare özet alanları (sayı, gülümseme, göz, en büyük yüzün yeri). */
        fun withFaces(c: Clip, faces: List<Face>): Clip {
            if (faces.isEmpty()) return c.copy(faceList = faces, faces = 0)
            val big = faces.maxByOrNull { it.area }!!
            return c.copy(
                faceList = faces, faces = faces.size,
                smile = faces.map { it.smile }.average().toFloat(),
                eyesOpen = faces.map { it.eyes }.average().toFloat(),
                faceArea = big.area,
                faceX = (big.x + big.w / 2).coerceIn(0f, 1f), faceY = (big.y + big.h / 2).coerceIn(0f, 1f),
            )
        }
    }
}

object Bitmaps {
    /** Fotoğrafı açar; video ise kolaj başlangıcından (ya da ortasından) bir kare alır. */
    fun forClip(ctx: Context, c: Clip, minSide: Int): Bitmap? {
        if (!c.isVideo) return decode(ctx, android.net.Uri.parse(c.uri), minSide)
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, android.net.Uri.parse(c.uri))
            val t = if (c.startUs >= 0) c.startUs + 1_500_000L else c.durationMs * 500L
            r.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, minSide * 2, minSide * 2)
        } catch (e: Exception) {
            null
        } finally {
            try {
                r.release()
            } catch (_: Exception) {
            }
        }
    }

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

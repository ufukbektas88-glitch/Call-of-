package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Yüz imzası (128 boyut). Model: dlib'in yüz tanıma ResNet'i (face-api.js ağırlıkları, MIT/CC0),
 * TFLite'a çevrildi (tools/facenet/convert.py). Aynı kişinin imzaları arasındaki Öklid uzaklığı
 * genellikle < 0.5, farklı kişilerde > 0.6'dır. Tamamen cihazda çalışır.
 */
class FaceNet private constructor(private val model: MappedByteBuffer) {
    private val interp = ThreadLocal.withInitial {
        Interpreter(model, Interpreter.Options().setNumThreads(2))
    }
    private val input = ThreadLocal.withInitial {
        ByteBuffer.allocateDirect(4 * Align.CHIP * Align.CHIP * 3).order(ByteOrder.nativeOrder())
    }

    /** [chip]: 150×150 hizalanmış yüz. */
    fun embed(chip: Bitmap): FloatArray {
        val n = Align.CHIP
        val px = IntArray(n * n)
        chip.getPixels(px, 0, n, 0, 0, n, n)
        val buf = input.get()!!
        buf.rewind()
        for (p in px) {
            buf.putFloat(((p shr 16) and 0xff).toFloat())
            buf.putFloat(((p shr 8) and 0xff).toFloat())
            buf.putFloat((p and 0xff).toFloat())
        }
        buf.rewind()
        val out = Array(1) { FloatArray(128) }
        interp.get()!!.run(buf, out)
        return out[0]
    }

    companion object {
        @Volatile private var shared: FaceNet? = null
        @Volatile var loadError: String? = null
            private set

        /** Model açılamazsa null (uygulama yüz tanımasız devam eder). */
        fun get(ctx: Context): FaceNet? {
            shared?.let { return it }
            synchronized(this) {
                shared?.let { return it }
                return try {
                    val fd = ctx.assets.openFd("models/facenet.tflite")
                    val map = FileInputStream(fd.fileDescriptor).channel.use {
                        it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                    }
                    val net = FaceNet(map)
                    // ilk çağrıda hata varsa hemen görülsün
                    val probe = Bitmap.createBitmap(Align.CHIP, Align.CHIP, Bitmap.Config.ARGB_8888)
                    net.embed(probe)
                    probe.recycle()
                    shared = net
                    net
                } catch (e: Throwable) {
                    loadError = "${e.javaClass.simpleName}: ${e.message}"
                    null
                }
            }
        }

        /**
         * [src] içinden hizalanmış 150×150 çip. [t]: kaynak → çip dönüşümü ([Align.toChip]).
         * Büyük küçültmelerde örtüşme olmasın diye kaynak önce yarıya yarıya küçültülür.
         */
        fun chip(src: Bitmap, t: FloatArray): Bitmap {
            val s = Align.scale(t)
            var f = 1f
            // ilgili bölgeyi kırp (çipin kaynaktaki sınırları + pay), sonra gerekiyorsa küçült
            val inv = Align.invert(t)
            val corners = listOf(0f to 0f, Align.CHIP.toFloat() to 0f, 0f to Align.CHIP.toFloat(), Align.CHIP.toFloat() to Align.CHIP.toFloat())
                .map { Align.apply(inv, it.first, it.second) }
            val x0 = corners.minOf { it.first }.toInt().coerceIn(0, src.width - 1)
            val y0 = corners.minOf { it.second }.toInt().coerceIn(0, src.height - 1)
            val x1 = (corners.maxOf { it.first }.toInt() + 2).coerceIn(x0 + 1, src.width)
            val y1 = (corners.maxOf { it.second }.toInt() + 2).coerceIn(y0 + 1, src.height)
            var crop = Bitmap.createBitmap(src, x0, y0, x1 - x0, y1 - y0)
            var owned = crop !== src
            while (s / f < 0.5f && crop.width > 64 && crop.height > 64) {
                val half = Bitmap.createScaledBitmap(crop, crop.width / 2, crop.height / 2, true)
                if (owned) crop.recycle()
                crop = half
                owned = true
                f *= 0.5f
            }
            val img = crop
            // çip ← kaynak(kırpılmış, f ölçekli): önce kaynağa dön (1/f), kırpma ofsetini ekle, sonra t
            val m = Matrix()
            m.setValues(floatArrayOf(t[0], -t[1], t[2], t[1], t[0], t[3], 0f, 0f, 1f))
            m.preTranslate(x0.toFloat(), y0.toFloat())
            m.preScale(1f / f, 1f / f)
            val out = Bitmap.createBitmap(Align.CHIP, Align.CHIP, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawColor(android.graphics.Color.BLACK)
            c.drawBitmap(img, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            if (owned) img.recycle()
            return out
        }
    }
}

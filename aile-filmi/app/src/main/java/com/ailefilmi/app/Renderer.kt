package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Her fotoğrafı ve kartı film çözünürlüğünde (w×h, 16:9) tek bir kareye işler:
 * yatay fotoğraf yüze odaklı doldurulur; dikey/kare fotoğraf bulanık arka plan üstüne sığdırılır.
 */
class Renderer(private val ctx: Context, private val w: Int, private val h: Int, private val dir: File) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    init {
        dir.mkdirs()
    }

    // ------------------------------------------------------------------ fotoğraf

    fun photo(clip: Clip, index: Int, caption: String?): File? {
        val src = Bitmaps.decode(ctx, Uri.parse(clip.uri), max(w, h)) ?: return null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(out)
            val r = src.width.toFloat() / src.height
            if (r in COVER_MIN..COVER_MAX) {
                drawCover(c, src, clip.faceX, clip.faceY)
            } else {
                val bg = blurredBackdrop(src)
                c.drawBitmap(bg, 0f, 0f, null)
                bg.recycle()
                c.drawColor(Color.argb(70, 0, 0, 0))
                drawFit(c, src, if (r < 1f) 0.94f else 1f)
            }
            if (caption != null) drawCaption(c, caption)
            return save(out, "f_$index.jpg")
        } finally {
            src.recycle()
            out.recycle()
        }
    }

    // ------------------------------------------------------------------ kartlar

    /** Bölüm kartı: en iyi kareden bulanık+karartılmış arka plan, ortada başlık. */
    fun chapterCard(name: String, title: String, subtitle: String, bg: Clip?): File {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(out)
            val src = bg?.let { Bitmaps.decode(ctx, Uri.parse(it.uri), max(w, h) / 2) }
            if (src != null) {
                val b = blurredBackdrop(src, strong = true)
                c.drawBitmap(b, 0f, 0f, null)
                b.recycle()
                src.recycle()
                c.drawColor(Color.argb(150, 8, 6, 4))
            } else {
                c.drawColor(Color.rgb(18, 14, 11))
            }
            vignette(c)
            val p = textPaint(Color.rgb(250, 244, 232), h * 0.095f, Typeface.create(Typeface.SERIF, Typeface.NORMAL))
            fit(p, title, w * 0.84f)
            val cy = h * 0.5f
            c.drawText(title, w / 2f, cy, p)
            paint.color = Color.argb(210, 214, 184, 120)
            c.drawRect(w / 2f - w * 0.05f, cy - p.textSize * 1.05f, w / 2f + w * 0.05f, cy - p.textSize * 1.05f + max(2f, h * 0.004f), paint)
            if (subtitle.isNotEmpty()) {
                val s = textPaint(Color.rgb(214, 200, 170), h * 0.042f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL))
                s.letterSpacing = 0.12f
                c.drawText(subtitle.uppercase(java.util.Locale("tr")), w / 2f, cy + h * 0.085f, s)
            }
            return save(out, "k_$name.jpg")
        } finally {
            out.recycle()
        }
    }

    /** Açılış/kapak: en iyi fotoğraf keskin, alt kısımda koyu geçiş ve başlık. [bitmap] kapak JPEG'i için de kullanılır. */
    fun cover(title: String, subtitle: String, bg: Clip?): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val src = bg?.let { Bitmaps.decode(ctx, Uri.parse(it.uri), max(w, h)) }
        if (src != null) {
            drawCover(c, src, bg.faceX, bg.faceY)
            src.recycle()
        } else {
            c.drawColor(Color.rgb(18, 14, 11))
        }
        paint.shader = LinearGradient(0f, h * 0.35f, 0f, h.toFloat(), Color.TRANSPARENT, Color.argb(235, 8, 6, 4), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        val p = textPaint(Color.WHITE, h * 0.115f, Typeface.create(Typeface.SERIF, Typeface.BOLD), Paint.Align.LEFT)
        fit(p, title, w * 0.86f)
        c.drawText(title, w * 0.07f, h * 0.86f, p)
        if (subtitle.isNotEmpty()) {
            val s = textPaint(Color.rgb(226, 208, 168), h * 0.045f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL), Paint.Align.LEFT)
            s.letterSpacing = 0.12f
            c.drawText(subtitle.uppercase(java.util.Locale("tr")), w * 0.07f, h * 0.93f, s)
        }
        return out
    }

    fun coverCard(name: String, title: String, subtitle: String, bg: Clip?): File {
        val bmp = cover(title, subtitle, bg)
        try {
            return save(bmp, "k_$name.jpg")
        } finally {
            bmp.recycle()
        }
    }

    fun plainCard(name: String, line1: String, line2: String = ""): File {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(out)
            c.drawColor(Color.rgb(18, 14, 11))
            vignette(c)
            val p = textPaint(Color.rgb(250, 244, 232), h * 0.085f, Typeface.create(Typeface.SERIF, Typeface.ITALIC))
            fit(p, line1, w * 0.84f)
            c.drawText(line1, w / 2f, h * 0.5f, p)
            if (line2.isNotEmpty()) {
                val s = textPaint(Color.rgb(214, 200, 170), h * 0.04f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL))
                c.drawText(line2, w / 2f, h * 0.5f + h * 0.08f, s)
            }
            return save(out, "k_$name.jpg")
        } finally {
            out.recycle()
        }
    }

    // ------------------------------------------------------------------ çizim yardımcıları

    /** Kaynağı hedefi dolduracak şekilde ölçekler; yüz merkezi ([fx],[fy]) kırpılan bölgede kalır. */
    private fun drawCover(c: Canvas, src: Bitmap, fx: Float, fy: Float) {
        val s = max(w.toFloat() / src.width, h.toFloat() / src.height)
        val vw = w / s
        val vh = h / s
        val left = (fx * src.width - vw / 2).coerceIn(0f, max(0f, src.width - vw))
        val top = (fy * src.height - vh / 2).coerceIn(0f, max(0f, src.height - vh))
        c.drawBitmap(src, Rect(left.toInt(), top.toInt(), (left + vw).toInt(), (top + vh).toInt()), Rect(0, 0, w, h), paint)
    }

    /** Kaynağı kırpmadan ortalayıp sığdırır; arkasına yumuşak gölge çizer. */
    private fun drawFit(c: Canvas, src: Bitmap, heightFraction: Float) {
        val s = min(w.toFloat() / src.width, h * heightFraction / src.height)
        val dw = src.width * s
        val dh = src.height * s
        val dst = RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 6 downTo 1) {
            sp.color = Color.argb(14, 0, 0, 0)
            val g = i * h * 0.006f
            c.drawRoundRect(RectF(dst.left - g, dst.top - g, dst.right + g, dst.bottom + g + g * 0.4f), g, g, sp)
        }
        c.drawBitmap(src, null, dst, paint)
    }

    private fun drawCaption(c: Canvas, text: String) {
        paint.shader = LinearGradient(0f, h * 0.78f, 0f, h.toFloat(), Color.TRANSPARENT, Color.argb(150, 0, 0, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.78f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        val p = textPaint(Color.argb(235, 255, 255, 255), h * 0.04f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL), Paint.Align.LEFT)
        p.letterSpacing = 0.06f
        p.setShadowLayer(h * 0.006f, 0f, h * 0.002f, Color.argb(200, 0, 0, 0))
        c.drawText(text, w * 0.045f, h * 0.945f, p)
    }

    private fun vignette(c: Canvas) {
        paint.shader = RadialGradient(
            w / 2f, h / 2f, max(w, h) * 0.75f, intArrayOf(Color.TRANSPARENT, Color.argb(140, 0, 0, 0)),
            floatArrayOf(0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
    }

    /** Hedef boyutta bulanık arka plan: küçük ölçekte kutu bulanıklığı + yumuşak büyütme. */
    private fun blurredBackdrop(src: Bitmap, strong: Boolean = false): Bitmap {
        val sw = max(24, w / 16)
        val sh = max(14, h / 16)
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val sc = Canvas(small)
        val s = max(sw.toFloat() / src.width, sh.toFloat() / src.height)
        val vw = sw / s
        val vh = sh / s
        val l = (src.width - vw) / 2
        val t = (src.height - vh) / 2
        sc.drawBitmap(src, Rect(l.toInt(), t.toInt(), (l + vw).toInt(), (t + vh).toInt()), Rect(0, 0, sw, sh), paint)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        repeat(if (strong) 4 else 3) { boxBlur(px, sw, sh, if (strong) 4 else 3) }
        small.setPixels(px, 0, sw, 0, 0, sw, sh)
        val mid = Bitmap.createScaledBitmap(small, sw * 4, sh * 4, true)
        val big = Bitmap.createScaledBitmap(mid, w, h, true)
        small.recycle()
        if (mid !== big) mid.recycle()
        return big
    }

    private fun boxBlur(px: IntArray, w: Int, h: Int, r: Int) {
        val tmp = IntArray(px.size)
        for (pass in 0..1) {
            val horizontal = pass == 0
            val outer = if (horizontal) h else w
            val inner = if (horizontal) w else h
            for (o in 0 until outer) {
                for (i in 0 until inner) {
                    var a = 0; var rr = 0; var g = 0; var b = 0; var n = 0
                    for (k in -r..r) {
                        val j = (i + k).coerceIn(0, inner - 1)
                        val p = if (horizontal) px[o * w + j] else px[j * w + o]
                        a += p ushr 24; rr += (p shr 16) and 0xff; g += (p shr 8) and 0xff; b += p and 0xff; n++
                    }
                    val v = ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
                    if (horizontal) tmp[o * w + i] = v else tmp[i * w + o] = v
                }
            }
            System.arraycopy(tmp, 0, px, 0, px.size)
        }
    }

    private fun textPaint(color: Int, size: Float, tf: Typeface, align: Paint.Align = Paint.Align.CENTER) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = tf
            textAlign = align
        }

    private fun fit(p: Paint, text: String, maxWidth: Float) {
        while (p.measureText(text) > maxWidth && p.textSize > 12f) p.textSize *= 0.93f
    }

    private fun save(bmp: Bitmap, name: String): File {
        val f = File(dir, name)
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return f
    }

    companion object {
        /** Bu en-boy oranı aralığındaki fotoğraflar 16:9'a doldurulur; dışındakiler bulanık arka plana sığdırılır. */
        const val COVER_MIN = 1.45f
        const val COVER_MAX = 2.2f
    }
}

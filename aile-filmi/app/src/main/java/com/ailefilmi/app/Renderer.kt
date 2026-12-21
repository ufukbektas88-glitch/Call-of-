package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
class Renderer(private val ctx: Context, private val w: Int, private val h: Int, private val dir: File, private val style: TitleStyle = TitleStyle.CLASSIC) {
    /** Stilin başlık yazı tipi. */
    private fun titleFace(bold: Boolean = true): Typeface {
        val base = Typeface.create(style.family, Typeface.NORMAL)
        val st = when {
            style.style == Typeface.ITALIC -> Typeface.ITALIC
            bold && style.style == Typeface.BOLD -> Typeface.BOLD
            else -> Typeface.NORMAL
        }
        return Typeface.create(base, st)
    }
    private fun accent(alpha: Int = 220) = Color.argb(alpha, Color.red(style.accent), Color.green(style.accent), Color.blue(style.accent))
    private fun t(text: String) = if (style.upper) text.uppercase(java.util.Locale("tr")) else text

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    /** Yazı ölçüsü birimi: kısa kenar (dikey/kare biçimlerde de yazılar orantılı kalsın). */
    private val u = min(w, h) * (if (h > w) 1.15f else 1f)
    private val aspect = w.toFloat() / h
    /** Bu en-boy oranı aralığındaki fotoğraflar kareyi doldurur; dışındakiler bulanık arka plana sığdırılır. */
    private val coverMin = aspect / 1.22f
    private val coverMax = aspect * (if (aspect < 1.2f) 1.4f else 1.24f)

    init {
        dir.mkdirs()
    }

    // ------------------------------------------------------------------ fotoğraf

    /** İşlenmiş kare ve kare içindeki odak noktası (Ken Burns yakınlaşması buraya doğru). */
    class Frame(val file: File, val focusX: Float, val focusY: Float, val fullBleed: Boolean)

    fun photo(clip: Clip, index: Int): Frame? {
        val src = Bitmaps.decode(ctx, Uri.parse(clip.uri), max(w, h)) ?: return null
        try {
            return compose(src, "f_$index.jpg", clip.faceX, clip.faceY, clip.faces > 0)
        } finally {
            src.recycle()
        }
    }

    /** Herhangi bir bitmap'ten (ör. açılamayan videonun karesi) film karesi. */
    fun still(src: Bitmap, name: String): Frame = compose(src, name, 0.5f, 0.45f, false)

    private fun compose(src: Bitmap, name: String, fx: Float, fy: Float, hasFace: Boolean): Frame {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(out)
            val r = src.width.toFloat() / src.height
            val focus: FloatArray
            val full: Boolean
            if (r in coverMin..coverMax) {
                focus = drawCover(c, src, fx, fy)
                full = true
            } else {
                val bg = blurredBackdrop(src)
                c.drawBitmap(bg, 0f, 0f, null)
                bg.recycle()
                c.drawColor(Color.argb(70, 0, 0, 0))
                val dst = drawFit(c, src, if (r < 1f) 0.94f else 1f)
                focus = floatArrayOf(
                    (dst.left + fx * dst.width()) / w,
                    (dst.top + fy * dst.height()) / h,
                )
                full = false
            }
            if (!hasFace) {
                focus[0] = 0.5f; focus[1] = 0.45f
            }
            return Frame(save(out, name), focus[0], focus[1], full)
        } finally {
            out.recycle()
        }
    }

    // ------------------------------------------------------------------ arka planlar (yazısız)

    /** Bölüm kartı arka planı: bölümün en iyi karesi, bulanık ve karartılmış. */
    fun chapterBackground(name: String, bg: Clip?): File {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(out)
            val src = bg?.let { Bitmaps.forClip(ctx, it, max(w, h) / 2) }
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
            return save(out, "k_$name.jpg")
        } finally {
            out.recycle()
        }
    }

    /** Açılış arka planı: en iyi fotoğraf keskin, alt kısmı koyu geçişli. */
    fun introBackground(bg: Clip?): File {
        val bmp = cover("", "", bg)
        try {
            return save(bmp, "k_intro.jpg")
        } finally {
            bmp.recycle()
        }
    }

    fun outroBackground(): File {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(out)
            paint.shader = RadialGradient(w / 2f, h * 0.45f, max(w, h) * 0.6f, Color.rgb(46, 34, 26), Color.rgb(10, 8, 6), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null
            vignette(c)
            return save(out, "k_outro.jpg")
        } finally {
            out.recycle()
        }
    }

    // ------------------------------------------------------------------ yazı katmanları

    private fun layer(x0: Float, y0: Float, x1: Float, y1: Float, draw: (Canvas, Int, Int) -> Unit): TextLayer {
        val lw = ((x1 - x0) * w).toInt().coerceAtLeast(2)
        val lh = ((y1 - y0) * h).toInt().coerceAtLeast(2)
        val bmp = Bitmap.createBitmap(lw, lh, Bitmap.Config.ARGB_8888)
        draw(Canvas(bmp), lw, lh)
        return TextLayer(bmp, x0, y0, x1, y1)
    }

    /** Alt köşede tarih yazısı (altında yumuşak koyu geçişle). */
    fun captionLayer(text: String): TextLayer = layer(0f, 0.78f, 1f, 1f) { c, lw, lh ->
        val p0 = Paint()
        p0.shader = LinearGradient(0f, 0f, 0f, lh.toFloat(), Color.TRANSPARENT, Color.argb(150, 0, 0, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, lw.toFloat(), lh.toFloat(), p0)
        val p = textPaint(Color.argb(240, 255, 255, 255), u * 0.04f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL), Paint.Align.LEFT)
        p.letterSpacing = 0.06f
        p.setShadowLayer(u * 0.006f, 0f, u * 0.002f, Color.argb(200, 0, 0, 0))
        // ince altın çizgi + metin
        val x = w * 0.045f
        val base = lh - u * 0.055f
        val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent() }
        c.drawRect(x, base - p.textSize * 1.25f, x + w * 0.03f, base - p.textSize * 1.25f + max(2f, u * 0.003f), lp)
        c.drawText(text, x, base, p)
    }

    /** Bölüm başlığı (yıl kartında dev yıl rakamı). */
    fun titleLayer(title: String, subtitle: String, yearCard: Boolean): TextLayer = layer(0f, 0.2f, 1f, 0.8f) { c, lw, lh ->
        val cy = lh * 0.5f
        val tf = titleFace(bold = yearCard || style != TitleStyle.CLASSIC)
        val p = textPaint(Color.rgb(250, 244, 232), u * (if (yearCard) 0.2f else 0.095f), tf)
        p.letterSpacing = if (yearCard) 0.08f else style.spacing
        val title = t(title)
        p.setShadowLayer(u * 0.01f, 0f, u * 0.004f, Color.argb(160, 0, 0, 0))
        fit(p, title, lw * 0.84f)
        val baseY = cy + p.textSize * 0.32f
        c.drawText(title, lw / 2f, baseY, p)
        val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent() }
        val lineY = baseY - p.textSize * 1.08f
        c.drawRect(lw / 2f - w * 0.05f, lineY, lw / 2f + w * 0.05f, lineY + max(2f, u * 0.004f), lp)
        if (subtitle.isNotEmpty()) {
            val s = textPaint(accent(235), u * 0.04f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL))
            s.letterSpacing = 0.16f
            s.setShadowLayer(u * 0.006f, 0f, u * 0.002f, Color.argb(160, 0, 0, 0))
            fit(s, subtitle.uppercase(java.util.Locale("tr")), lw * 0.84f)
            c.drawText(subtitle.uppercase(java.util.Locale("tr")), lw / 2f, baseY + u * (if (yearCard) 0.1f else 0.085f), s)
        }
    }

    /** Açılış başlığı: sol altta büyük başlık ve tarih aralığı. */
    fun coverTitleLayer(title0: String, subtitle: String): TextLayer = layer(0f, 0.6f, 1f, 1f) { c, lw, lh ->
        val title = t(title0)
        val p = textPaint(Color.WHITE, u * 0.115f, titleFace(), Paint.Align.LEFT)
        p.letterSpacing = style.spacing
        p.setShadowLayer(u * 0.01f, 0f, u * 0.004f, Color.argb(170, 0, 0, 0))
        fit(p, title, w * 0.86f)
        c.drawText(title, w * 0.07f, lh - u * 0.14f, p)
        if (subtitle.isNotEmpty()) {
            val s = textPaint(accent(240), u * 0.045f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL), Paint.Align.LEFT)
            s.letterSpacing = 0.14f
            c.drawText(subtitle.uppercase(java.util.Locale("tr")), w * 0.07f, lh - u * 0.07f, s)
        }
    }

    /** Kapanış: ortada iki satır, altta küçük künye. */
    fun outroLayer(line1: String, line2: String): TextLayer = layer(0f, 0.3f, 1f, 0.7f) { c, lw, lh ->
        val p = textPaint(Color.rgb(250, 244, 232), u * 0.085f, if (style == TitleStyle.CLASSIC) Typeface.create(Typeface.SERIF, Typeface.ITALIC) else titleFace(false))
        fit(p, line1, lw * 0.84f)
        c.drawText(line1, lw / 2f, lh * 0.5f, p)
        if (line2.isNotEmpty()) {
            val s = textPaint(Color.rgb(214, 200, 170), u * 0.038f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL))
            s.letterSpacing = 0.1f
            fit(s, line2, lw * 0.84f)
            c.drawText(line2, lw / 2f, lh * 0.5f + u * 0.085f, s)
        }
    }

    fun creditsLayer(text: String): TextLayer = layer(0f, 0.86f, 1f, 0.97f) { c, lw, lh ->
        val s = textPaint(Color.argb(170, 214, 200, 170), u * 0.026f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL))
        s.letterSpacing = 0.12f
        fit(s, text, lw * 0.9f)
        c.drawText(text, lw / 2f, lh * 0.6f, s)
    }

    /** Yedek (basit) kodlama yolu için: katmanları kareye işler. Katman bitmap'leri serbest bırakılır. */
    fun bake(frame: File, layers: List<TextLayer>, name: String): File {
        val src = BitmapFactory.decodeFile(frame.absolutePath) ?: return frame
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        src.recycle()
        try {
            val c = Canvas(out)
            for (l in layers) {
                c.drawBitmap(l.bmp, null, RectF(l.x0 * w, l.y0 * h, l.x1 * w, l.y1 * h), paint)
                l.bmp.recycle()
            }
            return save(out, name)
        } finally {
            out.recycle()
        }
    }

    // ------------------------------------------------------------------ eski kartlar (YouTube kapağı)

    /** Kapak/açılış: en iyi fotoğraf keskin, alt kısımda koyu geçiş ve başlık. */
    fun cover(title: String, subtitle: String, bg: Clip?): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val src = bg?.let { Bitmaps.forClip(ctx, it, max(w, h)) }
        if (src != null) {
            drawCover(c, src, bg.faceX, bg.faceY)
            src.recycle()
        } else {
            c.drawColor(Color.rgb(18, 14, 11))
        }
        paint.shader = LinearGradient(0f, h * 0.35f, 0f, h.toFloat(), Color.TRANSPARENT, Color.argb(235, 8, 6, 4), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        if (title.isNotEmpty()) {
            val p = textPaint(Color.WHITE, u * 0.115f, titleFace(), Paint.Align.LEFT)
            p.letterSpacing = style.spacing
            fit(p, t(title), w * 0.86f)
            c.drawText(t(title), w * 0.07f, h - u * 0.14f, p)
        }
        if (subtitle.isNotEmpty()) {
            val s = textPaint(accent(240), u * 0.045f, Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL), Paint.Align.LEFT)
            s.letterSpacing = 0.12f
            fit(s, subtitle, w * 0.86f)
            c.drawText(subtitle.uppercase(java.util.Locale("tr")), w * 0.07f, h - u * 0.07f, s)
        }
        return out
    }

    // ------------------------------------------------------------------ çizim yardımcıları

    /** Kaynağı hedefi dolduracak şekilde ölçekler; yüz merkezi ([fx],[fy]) kırpılan bölgede kalır. */
    private fun drawCover(c: Canvas, src: Bitmap, fx: Float, fy: Float): FloatArray {
        val s = max(w.toFloat() / src.width, h.toFloat() / src.height)
        val vw = w / s
        val vh = h / s
        val left = (fx * src.width - vw / 2).coerceIn(0f, max(0f, src.width - vw))
        val top = (fy * src.height - vh / 2).coerceIn(0f, max(0f, src.height - vh))
        c.drawBitmap(src, Rect(left.toInt(), top.toInt(), (left + vw).toInt(), (top + vh).toInt()), Rect(0, 0, w, h), paint)
        return floatArrayOf(((fx * src.width - left) / vw).coerceIn(0f, 1f), ((fy * src.height - top) / vh).coerceIn(0f, 1f))
    }

    /** Kaynağı kırpmadan ortalayıp sığdırır; arkasına yumuşak gölge çizer. */
    private fun drawFit(c: Canvas, src: Bitmap, heightFraction: Float): RectF {
        val s = min(w.toFloat() / src.width, h * heightFraction / src.height)
        val dw = src.width * s
        val dh = src.height * s
        val dst = RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 6 downTo 1) {
            sp.color = Color.argb(14, 0, 0, 0)
            val g = i * u * 0.006f
            c.drawRoundRect(RectF(dst.left - g, dst.top - g, dst.right + g, dst.bottom + g + g * 0.4f), g, g, sp)
        }
        c.drawBitmap(src, null, dst, paint)
        return dst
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

}

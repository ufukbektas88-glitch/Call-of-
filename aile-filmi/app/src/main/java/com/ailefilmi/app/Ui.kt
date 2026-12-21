package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/** Koyu, Canva benzeri tasarım dili: renkler, köşeler, çipler, kartlar. */
object Ui {
    val BG = Color.rgb(15, 15, 18)
    val SURFACE = Color.rgb(27, 27, 33)
    val SURFACE2 = Color.rgb(38, 38, 46)
    val LINE = Color.rgb(52, 52, 62)
    val TEXT = Color.rgb(244, 244, 246)
    val MUTED = Color.rgb(154, 154, 166)
    val VIOLET = Color.rgb(124, 77, 255)
    val TEAL = Color.rgb(0, 196, 204)
    val PINK = Color.rgb(255, 92, 141)
    val WARN = Color.rgb(255, 184, 76)
    val OK = Color.rgb(64, 214, 140)

    fun gradient(radius: Float, vararg colors: Int = intArrayOf(VIOLET, TEAL)) = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
        cornerRadius = radius
    }

    fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = LINE) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    fun ovalGradient() = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(VIOLET, PINK, TEAL)).apply {
        shape = GradientDrawable.OVAL
    }

    fun clipRound(v: View, radius: Float) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        v.clipToOutline = true
    }

    fun clipOval(v: View) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        v.clipToOutline = true
    }

    /** Filtre önizlemeleri: shader'daki görünümlerin yaklaşık karşılığı. */
    fun lookFilter(look: Look): ColorMatrixColorFilter? {
        val m = ColorMatrix()
        fun contrast(c: Float) = ColorMatrix(floatArrayOf(
            c, 0f, 0f, 0f, 128f * (1 - c),
            0f, c, 0f, 0f, 128f * (1 - c),
            0f, 0f, c, 0f, 128f * (1 - c),
            0f, 0f, 0f, 1f, 0f,
        ))
        fun scale(r: Float, g: Float, b: Float, lift: Float = 0f) = ColorMatrix(floatArrayOf(
            r, 0f, 0f, 0f, lift,
            0f, g, 0f, 0f, lift,
            0f, 0f, b, 0f, lift * 0.6f,
            0f, 0f, 0f, 1f, 0f,
        ))
        when (look) {
            Look.NATURAL -> return null
            Look.CINEMATIC -> {
                m.setSaturation(1.07f); m.postConcat(contrast(1.08f)); m.postConcat(scale(1.03f, 1f, 0.94f))
            }
            Look.VIVID -> {
                m.setSaturation(1.35f); m.postConcat(contrast(1.12f))
            }
            Look.VINTAGE -> {
                m.setSaturation(0.72f); m.postConcat(contrast(0.88f)); m.postConcat(scale(1.06f, 1f, 0.84f, 16f))
            }
            Look.MONO -> {
                m.setSaturation(0f); m.postConcat(contrast(1.15f))
            }
            Look.WARM -> {
                m.setSaturation(1.12f); m.postConcat(scale(1.08f, 1.01f, 0.84f, 6f))
            }
            Look.COOL -> {
                m.postConcat(contrast(1.05f)); m.postConcat(scale(0.92f, 1f, 1.1f))
            }
            Look.PASTEL -> {
                m.setSaturation(0.85f); m.postConcat(contrast(0.8f)); m.postConcat(scale(1f, 1f, 1f, 30f))
            }
            Look.DRAMA -> {
                m.setSaturation(0.8f); m.postConcat(contrast(1.35f))
            }
            Look.FILM -> {
                m.setSaturation(0.95f); m.postConcat(contrast(1.12f)); m.postConcat(scale(1.05f, 1.01f, 0.9f, 4f))
            }
        }
        return ColorMatrixColorFilter(m)
    }
}

/** Arka planda küçük resim yükleyici (bellek önbellekli). ImageView'in etiketi yanlış resmi önler. */
class Thumbs(private val ctx: Context) {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 10).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())

    fun clip(iv: ImageView, c: Clip?, size: Int) {
        if (c == null) {
            iv.tag = null
            iv.setImageDrawable(null)
            return
        }
        load(iv, "c:${c.uri}:$size") { Bitmaps.forClip(ctx, c, size)?.let { square(it, size) } }
    }

    /** Dosyadan; [circle] ise yuvarlak kırpılır (donanım kırpması olmayan çizimde de yuvarlak kalsın). */
    fun file(iv: ImageView, f: File?, circle: Boolean = false) {
        if (f == null) {
            iv.tag = null
            iv.setImageDrawable(null)
            return
        }
        load(iv, "f:${f.absolutePath}:$circle") {
            BitmapFactory.decodeFile(f.absolutePath)?.let { if (circle) circle(it) else it }
        }
    }

    private fun circle(b: Bitmap): Bitmap {
        val n = minOf(b.width, b.height)
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        p.shader = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply {
            setLocalMatrix(android.graphics.Matrix().apply { setTranslate(-(b.width - n) / 2f, -(b.height - n) / 2f) })
        }
        c.drawCircle(n / 2f, n / 2f, n / 2f, p)
        b.recycle()
        return out
    }

    private fun load(iv: ImageView, key: String, make: () -> Bitmap?) {
        iv.tag = key
        cache.get(key)?.let {
            iv.setImageBitmap(it)
            return
        }
        iv.setImageDrawable(null)
        pool.execute {
            val b = try {
                make()
            } catch (e: Throwable) {
                null
            } ?: return@execute
            cache.put(key, b)
            main.post { if (iv.tag == key) iv.setImageBitmap(b) }
        }
    }

    /** Büyük fotoğrafı kart boyutuna küçült (bellek). */
    private fun square(b: Bitmap, size: Int): Bitmap {
        val k = size.toFloat() / minOf(b.width, b.height)
        if (k >= 1f) return b
        val s = Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
        if (s !== b) b.recycle()
        return s
    }

    fun close() {
        pool.shutdownNow()
        cache.evictAll()
    }
}

/** Filtre önizlemesi için örnek sahne (arşivden kare yokken): gün batımı, güneş, iki siluet. */
fun sampleScene(size: Int): Bitmap {
    val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(b)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    p.shader = android.graphics.LinearGradient(0f, 0f, 0f, size * 0.7f, Color.rgb(90, 140, 220), Color.rgb(255, 180, 120), android.graphics.Shader.TileMode.CLAMP)
    c.drawRect(0f, 0f, size.toFloat(), size * 0.7f, p)
    p.shader = null
    p.color = Color.rgb(255, 236, 190); c.drawCircle(size * 0.68f, size * 0.42f, size * 0.12f, p)
    p.color = Color.rgb(60, 110, 120); c.drawRect(0f, size * 0.7f, size.toFloat(), size.toFloat(), p)
    p.color = Color.rgb(200, 70, 80); c.drawRoundRect(size * 0.2f, size * 0.52f, size * 0.36f, size * 0.95f, 20f, 20f, p)
    p.color = Color.rgb(240, 200, 170); c.drawCircle(size * 0.28f, size * 0.45f, size * 0.075f, p)
    p.color = Color.rgb(250, 200, 60); c.drawRoundRect(size * 0.4f, size * 0.62f, size * 0.52f, size * 0.95f, 16f, 16f, p)
    p.color = Color.rgb(240, 200, 170); c.drawCircle(size * 0.46f, size * 0.56f, size * 0.055f, p)
    return b
}

/** Yuvarlak yüz: seçiliyse renkli halka ve onay rozeti. */
class Avatar(ctx: Context, sizePx: Int) : FrameLayout(ctx) {
    val image = ImageView(ctx)
    private val ring = View(ctx)
    private val badge = TextView(ctx)
    private val ringW = (sizePx * 0.05f).toInt().coerceAtLeast(3)

    init {
        addView(ring, LayoutParams(sizePx, sizePx))
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        image.background = Ui.oval(Ui.SURFACE2)
        Ui.clipOval(image)
        val inner = sizePx - ringW * 4
        addView(image, LayoutParams(inner, inner).apply { gravity = Gravity.CENTER })
        badge.text = "✓"
        badge.setTextColor(Color.WHITE)
        badge.textSize = 11f
        badge.typeface = Typeface.DEFAULT_BOLD
        badge.gravity = Gravity.CENTER
        badge.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Ui.VIOLET); setStroke(ringW, Ui.BG) }
        val bs = (sizePx * 0.32f).toInt()
        addView(badge, LayoutParams(bs, bs).apply { gravity = Gravity.BOTTOM or Gravity.END })
    }

    fun setSelectedLook(on: Boolean) {
        ring.background = if (on) Ui.ovalGradient() else Ui.oval(Ui.SURFACE2)
        badge.visibility = if (on) View.VISIBLE else View.GONE
        image.alpha = if (on) 1f else 0.6f
    }
}

/** Seçilebilir hap (çip). */
fun chip(ctx: Context, label: String, on: Boolean, dp: (Int) -> Int, onClick: () -> Unit): TextView = TextView(ctx).apply {
    text = label
    textSize = 13.5f
    setTextColor(if (on) Color.WHITE else Ui.MUTED)
    typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    setPadding(dp(14), dp(8), dp(14), dp(8))
    background = if (on) Ui.gradient(dp(18).toFloat()) else Ui.rounded(Ui.SURFACE2, dp(18).toFloat())
    setOnClickListener { onClick() }
    layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8); bottomMargin = dp(8) }
}

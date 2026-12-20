package com.ailefilmi.app

import kotlin.math.sqrt

/**
 * Yüz hizalama (saf Kotlin). Yüz imzası ağı dlib'in 150×150 "yüz çipleri" ile eğitildi: gözler,
 * burun tabanı ve ağız köşeleri sabit konumlara gelecek şekilde döndürülmüş/ölçeklenmiş kare.
 * Burada ML Kit noktalarından aynı yerleşimi veren benzerlik dönüşümü (döndürme + ölçek + öteleme)
 * en küçük kareler ile bulunur.
 */
object Align {
    const val CHIP = 150

    /** dlib ortalama yüz şeklinden (68 nokta) türetilmiş 5 nokta, 0.25 kenar payıyla çip piksellerinde. */
    enum class Point(val mx: Float, val my: Float) {
        /** Görüntüde soldaki göz (kişinin sağ gözü) — merkez. */
        EYE_L(0.225492f, 0.215990f),
        EYE_R(0.754761f, 0.215990f),
        NOSE_BASE(0.490127f, 0.628106f),
        MOUTH_L(0.254149f, 0.780233f),
        MOUTH_R(0.726104f, 0.780233f),
        ;

        val x get() = (mx + PAD) / (1 + 2 * PAD) * CHIP
        val y get() = (my + PAD) / (1 + 2 * PAD) * CHIP
    }

    private const val PAD = 0.25f

    /**
     * Kaynak noktalardan ([src]: x0,y0,x1,y1…) şablon noktalarına ([dst]) benzerlik dönüşümü.
     * Dönüş: [a, b, tx, ty]; x' = a·x − b·y + tx, y' = b·x + a·y + ty. En az 2 nokta gerekir.
     */
    fun similarity(src: FloatArray, dst: FloatArray): FloatArray {
        require(src.size == dst.size && src.size >= 4 && src.size % 2 == 0)
        val n = src.size / 2
        var msx = 0.0; var msy = 0.0; var mdx = 0.0; var mdy = 0.0
        for (i in 0 until n) {
            msx += src[2 * i]; msy += src[2 * i + 1]; mdx += dst[2 * i]; mdy += dst[2 * i + 1]
        }
        msx /= n; msy /= n; mdx /= n; mdy /= n
        var norm = 0.0
        var c = 0.0
        var s = 0.0
        for (i in 0 until n) {
            val ax = src[2 * i] - msx
            val ay = src[2 * i + 1] - msy
            val bx = dst[2 * i] - mdx
            val by = dst[2 * i + 1] - mdy
            norm += ax * ax + ay * ay
            c += ax * bx + ay * by
            s += ax * by - ay * bx
        }
        require(norm > 1e-9) { "noktalar çakışık" }
        val a = c / norm
        val b = s / norm
        val tx = mdx - (a * msx - b * msy)
        val ty = mdy - (b * msx + a * msy)
        return floatArrayOf(a.toFloat(), b.toFloat(), tx.toFloat(), ty.toFloat())
    }

    /** [points]: hangi şablon noktası → kaynaktaki (x, y). Göz ikisi şart; diğerleri varsa kullanılır. */
    fun toChip(points: Map<Point, Pair<Float, Float>>): FloatArray? {
        if (Point.EYE_L !in points || Point.EYE_R !in points) return null
        val keys = points.keys.sortedBy { it.ordinal }
        val src = FloatArray(keys.size * 2)
        val dst = FloatArray(keys.size * 2)
        keys.forEachIndexed { i, k ->
            src[2 * i] = points.getValue(k).first
            src[2 * i + 1] = points.getValue(k).second
            dst[2 * i] = k.x
            dst[2 * i + 1] = k.y
        }
        val t = similarity(src, dst)
        return if (t[0].isFinite() && scale(t) > 1e-4f) t else null
    }

    /** Dönüşümün ölçeği (çip pikseli / kaynak pikseli). */
    fun scale(t: FloatArray): Float = sqrt(t[0] * t[0] + t[1] * t[1])

    /** Dönüşümü uygular. */
    fun apply(t: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        (t[0] * x - t[1] * y + t[2]) to (t[1] * x + t[0] * y + t[3])

    /** Ters dönüşüm (çip → kaynak). */
    fun invert(t: FloatArray): FloatArray {
        val d = t[0] * t[0] + t[1] * t[1]
        val a = t[0] / d
        val b = -t[1] / d
        // x = a·x' − b·y' + tx'  (tersin de benzerlik olduğu)
        val tx = -(a * t[2] - b * t[3])
        val ty = -(b * t[2] + a * t[3])
        return floatArrayOf(a, b, tx, ty)
    }

    // ------------------------------------------------------------------ imza karşılaştırma

    fun distance(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) {
            val d = a[i] - b[i]
            s += d * d
        }
        return sqrt(s)
    }
}

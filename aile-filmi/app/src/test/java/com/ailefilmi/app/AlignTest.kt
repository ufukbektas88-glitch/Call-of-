package com.ailefilmi.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class AlignTest {
    @Test
    fun similarityRecoversKnownTransform() {
        val ang = 0.4
        val sc = 1.7f
        val a = (sc * cos(ang)).toFloat()
        val b = (sc * sin(ang)).toFloat()
        val src = floatArrayOf(10f, 20f, 50f, 22f, 30f, 60f, 15f, 80f, 48f, 79f)
        val dst = FloatArray(src.size)
        for (i in 0 until 5) {
            dst[2 * i] = a * src[2 * i] - b * src[2 * i + 1] + 7f
            dst[2 * i + 1] = b * src[2 * i] + a * src[2 * i + 1] - 3f
        }
        val t = Align.similarity(src, dst)
        assertEquals(a, t[0], 1e-4f)
        assertEquals(b, t[1], 1e-4f)
        assertEquals(7f, t[2], 1e-3f)
        assertEquals(-3f, t[3], 1e-3f)
        assertEquals(sc, Align.scale(t), 1e-4f)
        val inv = Align.invert(t)
        val (x, y) = Align.apply(inv, dst[4], dst[5])
        assertEquals(30f, x, 1e-3f)
        assertEquals(60f, y, 1e-3f)
    }

    @Test
    fun eyesMapToTemplatePositions() {
        val t = Align.toChip(mapOf(Align.Point.EYE_L to (100f to 100f), Align.Point.EYE_R to (160f to 100f)))!!
        val (lx, ly) = Align.apply(t, 100f, 100f)
        assertEquals(Align.Point.EYE_L.x, lx, 1e-3f)
        assertEquals(Align.Point.EYE_L.y, ly, 1e-3f)
        // gözler çipte yatay, yüz ortada
        assertEquals(Align.CHIP / 2f, (Align.Point.EYE_L.x + Align.Point.EYE_R.x) / 2, 1.5f)
    }

    @Test
    fun needsBothEyes() {
        assertNull(Align.toChip(mapOf(Align.Point.EYE_L to (1f to 1f), Align.Point.NOSE_BASE to (2f to 5f))))
        assertNotNull(
            Align.toChip(
                mapOf(
                    Align.Point.EYE_L to (10f to 10f), Align.Point.EYE_R to (30f to 10f), Align.Point.NOSE_BASE to (20f to 25f),
                    Align.Point.MOUTH_L to (12f to 33f), Align.Point.MOUTH_R to (28f to 33f),
                ),
            ),
        )
    }
}

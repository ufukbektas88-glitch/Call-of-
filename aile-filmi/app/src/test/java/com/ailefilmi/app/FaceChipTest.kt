package com.ailefilmi.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FaceChipTest {
    /** Kaynakta işaretli göz/ağız noktaları, çipte şablon konumlarına düşmeli (döndürme, kırpma ve küçültme dahil). */
    @Test
    fun chipPutsLandmarksOnTemplate() {
        for ((size, eyeDist, angle) in listOf(Triple(800, 60f, 0.0), Triple(3000, 420f, 0.35), Triple(1200, 150f, -0.6))) {
            val src = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(src)
            c.drawColor(Color.BLACK)
            val p = Paint().apply { isAntiAlias = true }
            val cx = size * 0.45f
            val cy = size * 0.55f
            val cos = kotlin.math.cos(angle).toFloat()
            val sin = kotlin.math.sin(angle).toFloat()
            fun at(dx: Float, dy: Float) = (cx + dx * cos - dy * sin) to (cy + dx * sin + dy * cos)
            val half = eyeDist / 2
            val pts = mapOf(
                Align.Point.EYE_L to at(-half, 0f), Align.Point.EYE_R to at(half, 0f),
                Align.Point.NOSE_BASE to at(0f, eyeDist * 0.78f),
                Align.Point.MOUTH_L to at(-half * 0.89f, eyeDist * 1.06f), Align.Point.MOUTH_R to at(half * 0.89f, eyeDist * 1.06f),
            )
            p.color = Color.RED
            val r = eyeDist * 0.08f
            c.drawCircle(pts.getValue(Align.Point.EYE_L).first, pts.getValue(Align.Point.EYE_L).second, r, p)
            p.color = Color.GREEN
            c.drawCircle(pts.getValue(Align.Point.EYE_R).first, pts.getValue(Align.Point.EYE_R).second, r, p)
            val t = Align.toChip(pts)!!
            val chip = FaceNet.chip(src, t)
            assertEquals(Align.CHIP, chip.width)
            fun centroid(pred: (Int) -> Boolean): Pair<Float, Float> {
                var sx = 0f; var sy = 0f; var n = 0
                for (y in 0 until chip.height) for (x in 0 until chip.width) if (pred(chip.getPixel(x, y))) { sx += x; sy += y; n++ }
                assertTrue("işaret bulunamadı", n > 0)
                return sx / n + 0.5f to sy / n + 0.5f
            }
            val red = centroid { Color.red(it) > 120 && Color.green(it) < 80 }
            val green = centroid { Color.green(it) > 120 && Color.red(it) < 80 }
            assertEquals("sol göz x ($size)", Align.Point.EYE_L.x, red.first, 2.5f)
            assertEquals("sol göz y ($size)", Align.Point.EYE_L.y, red.second, 2.5f)
            assertEquals("sağ göz x ($size)", Align.Point.EYE_R.x, green.first, 2.5f)
            assertEquals("sağ göz y ($size)", Align.Point.EYE_R.y, green.second, 2.5f)
        }
    }

    @Test
    fun peopleStoreRoundTrip() {
        val list = listOf(
            People.KnownPerson(1, "Elif", 1_463_000_000_000L, true, listOf(FloatArray(128) { it * 0.01f })),
            People.KnownPerson(2, "", -1, false, emptyList(), hidden = true),
        )
        val back = PeopleStore.parse(PeopleStore.serialize(list))
        assertEquals(2, back.size)
        assertEquals("Elif", back[0].name)
        assertEquals(1_463_000_000_000L, back[0].birthMs)
        assertEquals(1.27f, back[0].vectors[0][127], 1e-5f)
        assertTrue(back[1].hidden)
    }
}

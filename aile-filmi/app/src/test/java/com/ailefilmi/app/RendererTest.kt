package com.ailefilmi.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** Gerçek Canvas çizimiyle kare üretimini doğrular. Çıktılar gözle incelenmek üzere build/render-test'e yazılır. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class RendererTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val out = File("build/render-test").also { it.mkdirs() }
    private val w = 1280
    private val h = 720

    private fun solid(name: String, iw: Int, ih: Int, color: Int): Clip {
        val bmp = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawColor(color)
        val f = File(out, "src_$name.jpg")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return Clip("file://${f.absolutePath}", false, 0L)
    }

    private fun decode(f: File): Bitmap = BitmapFactory.decodeFile(f.absolutePath)

    private fun lum(c: Int) = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3

    @Test
    fun landscapePhotoFillsFrameAndCaptionDarkensBottom() {
        val r = Renderer(ctx, w, h, File(out, "t1"))
        val f = r.photo(solid("land", 2400, 1600, Color.WHITE), 0, "14 Temmuz 2019")
        assertNotNull(f)
        val b = decode(f!!)
        assertEquals(w, b.width); assertEquals(h, b.height)
        assertTrue("üst beyaz kalmalı", lum(b.getPixel(w / 2, 10)) > 240)
        assertTrue("alt, altyazı gradyanıyla koyulmalı", lum(b.getPixel(w - 20, h - 5)) < 200)
    }

    @Test
    fun portraitPhotoGetsBlurredBackdropAndSharpForeground() {
        val r = Renderer(ctx, w, h, File(out, "t2"))
        val b = decode(r.photo(solid("port", 1200, 1800, Color.WHITE), 1, null)!!)
        val edge = lum(b.getPixel(8, h / 2))
        val mid = lum(b.getPixel(w / 2, h / 2))
        assertTrue("ortada fotoğraf (beyaz)", mid > 240)
        assertTrue("kenarda koyulaştırılmış bulanık arka plan (ne siyah ne beyaz): $edge", edge in 120..235)
    }

    @Test
    fun cardsAreRenderedAtFilmSize() {
        val r = Renderer(ctx, w, h, File(out, "t3"))
        val bg = solid("bg", 2000, 1300, Color.rgb(200, 120, 60)).copy(score = 50.0)
        for (f in listOf(
            r.chapterCard("c1", "Aile ve sevdiklerimiz", "42 anı", bg),
            r.chapterCard("c2", "Mart – Haziran 2019", "8 anı", null),
            r.coverCard("kapak", "Ailemizin Hikâyesi", "2012 – 2024", bg),
            r.plainCard("son", "Devam edecek…", "Ailemizin Hikâyesi"),
        )) {
            val b = decode(f)
            assertEquals(w, b.width); assertEquals(h, b.height)
        }
    }

    /** İsteğe bağlı: AF_SAMPLES klasöründeki gerçek fotoğraflarla görsel inceleme çıktıları. */
    @Test
    fun renderRealSamplesIfProvided() {
        val dir = System.getenv("AF_SAMPLES")?.let(::File)?.takeIf { it.isDirectory } ?: return
        val r = Renderer(ctx, 1920, 1080, File(out, "real"))
        val files = dir.listFiles { f -> f.extension.lowercase() in setOf("jpg", "jpeg", "png") }!!.sortedBy { it.name }
        var best: Clip? = null
        files.forEachIndexed { i, f ->
            val c = Clip("file://${f.absolutePath}", false, 1_500_000_000_000L + i * 86_400_000L * 40, faceX = 0.5f, faceY = 0.35f, score = 50.0 + i)
            best = c
            r.photo(c, i, if (i % 2 == 0) Chapters.dateLabel(c.timeMs) else null)
        }
        r.chapterCard("bolum", "Tatil ve deniz", "${files.size} anı", best)
        r.coverCard("kapak", "Ailemizin Hikâyesi", "2017 – 2024", best)
        r.plainCard("son", "Devam edecek…", "Ailemizin Hikâyesi")
    }
}

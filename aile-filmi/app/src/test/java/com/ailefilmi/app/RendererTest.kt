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
    fun landscapePhotoFillsFrameWithoutBakedText() {
        val r = Renderer(ctx, w, h, File(out, "t1"))
        val f = r.photo(solid("land", 2400, 1600, Color.WHITE), 0)
        assertNotNull(f)
        assertTrue(f!!.fullBleed)
        val b = decode(f.file)
        assertEquals(w, b.width); assertEquals(h, b.height)
        assertTrue("üst beyaz kalmalı", lum(b.getPixel(w / 2, 10)) > 240)
        assertTrue("alt da beyaz kalmalı (yazı artık ayrı katman)", lum(b.getPixel(w - 20, h - 5)) > 240)
    }

    @Test
    fun portraitPhotoGetsBlurredBackdropAndFocusInsideFittedArea() {
        val r = Renderer(ctx, w, h, File(out, "t2"))
        val clip = solid("port", 1200, 1800, Color.WHITE).copy(faces = 1, faceX = 0.5f, faceY = 0.3f)
        val f = r.photo(clip, 1)!!
        assertTrue(!f.fullBleed)
        val b = decode(f.file)
        val edge = lum(b.getPixel(8, h / 2))
        val mid = lum(b.getPixel(w / 2, h / 2))
        assertTrue("ortada fotoğraf (beyaz)", mid > 240)
        assertTrue("kenarda koyulaştırılmış bulanık arka plan (ne siyah ne beyaz): $edge", edge in 120..235)
        assertEquals(0.5f, f.focusX, 0.01f)
        assertTrue("yüz kare içinde üstte: ${f.focusY}", f.focusY in 0.25f..0.4f)
    }

    @Test
    fun backgroundsAndTextLayersRender() {
        val r = Renderer(ctx, w, h, File(out, "t3"))
        val bg = solid("bg", 2000, 1300, Color.rgb(200, 120, 60)).copy(score = 50.0)
        for (f in listOf(r.chapterBackground("c1", bg), r.chapterBackground("c2", null), r.introBackground(bg), r.outroBackground())) {
            val b = decode(f)
            assertEquals(w, b.width); assertEquals(h, b.height)
        }
        val cap = r.captionLayer("14 Temmuz 2019")
        assertEquals(w, cap.bmp.width)
        assertEquals((0.22f * h).toInt(), cap.bmp.height)
        assertTrue("üstü saydam", Color.alpha(cap.bmp.getPixel(w / 2, 1)) < 10)
        val title = r.titleLayer("2019", "42 anı", yearCard = true)
        var opaque = 0
        for (y in 0 until title.bmp.height step 4) for (x in 0 until title.bmp.width step 4) if (Color.alpha(title.bmp.getPixel(x, y)) > 200) opaque++
        assertTrue("yıl rakamı çizilmiş olmalı: $opaque", opaque > 200)
        // basit mod için kareye işleme
        val baked = decode(r.bake(r.chapterBackground("c3", bg), listOf(r.titleLayer("Tatil ve deniz", "12 anı", false)), "baked.jpg"))
        assertEquals(w, baked.width)
    }

    /** Gözle inceleme için örnek kareler + katmanlar (build/render-test/preview). */
    @Test
    fun previewCompositions() {
        val r = Renderer(ctx, w, h, File(out, "preview"))
        val bg = solid("pbg", 2000, 1300, Color.rgb(90, 140, 190)).copy(score = 50.0)
        r.bake(r.chapterBackground("y", bg), listOf(r.titleLayer("2019", "42 anı", true)), "yil-karti.jpg")
        r.bake(r.chapterBackground("b", bg), listOf(r.titleLayer("Kasım 2025 – Ocak 2026", "19 anı", false)), "bolum-karti.jpg")
        r.bake(r.introBackground(bg), listOf(r.coverTitleLayer("Ailemizin Hikâyesi", "2012 – 2026")), "acilis.jpg")
        r.bake(r.outroBackground(), listOf(r.outroLayer("Devam edecek…", "Ailemizin Hikâyesi"), r.creditsLayer("128 FOTOĞRAF · 16 VİDEO · 2012 – 2026")), "kapanis.jpg")
        val p = r.photo(bg, 9)!!
        r.bake(p.file, listOf(r.captionLayer("14 Temmuz 2019")), "altyazi.jpg")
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
            val fr = r.photo(c, i)!!
            if (i % 2 == 0) r.bake(fr.file, listOf(r.captionLayer(Chapters.dateLabel(c.timeMs))), "f_${i}_yazili.jpg")
        }
        r.bake(r.chapterBackground("bolum", best), listOf(r.titleLayer("Tatil ve deniz", "${files.size} anı", false)), "k_bolum_yazili.jpg")
        r.bake(r.chapterBackground("yil", best), listOf(r.titleLayer("2019", "${files.size} anı", true)), "k_yil_yazili.jpg")
        r.bake(r.introBackground(best), listOf(r.coverTitleLayer("Ailemizin Hikâyesi", "2017 – 2024")), "k_intro_yazili.jpg")
        // Katmanlar ayrıca PNG olarak (WebGL önizlemesi için)
        val real = File(out, "real")
        fun png(l: TextLayer, name: String) = FileOutputStream(File(real, name)).use { l.bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        png(r.coverTitleLayer("Ailemizin Hikâyesi", "2017 – 2024"), "L_intro.png")
        png(r.titleLayer("2019", "${files.size} anı", true), "L_yil.png")
        png(r.titleLayer("Tatil ve deniz", "${files.size} anı", false), "L_bolum.png")
        png(r.captionLayer("14 Temmuz 2019"), "L_tarih.png")
        png(r.outroLayer("Devam edecek…", "Ailemizin Hikâyesi"), "L_son.png")
        png(r.creditsLayer("6 FOTOĞRAF · 2017 – 2024"), "L_kunye.png")
        r.outroBackground()
    }

    /** Dikey (Reels) ve kare biçimlerde yazılar kareye sığmalı ve orantılı olmalı. */
    @Test
    fun portraitAndSquareFormats() {
        for (f in listOf(VideoFormat.PORTRAIT, VideoFormat.SQUARE)) {
            val (fw, fh) = f.size(720)
            assertEquals(720, minOf(fw, fh))
            val r = Renderer(ctx, fw, fh, File(out, "fmt_${f.name}"))
            val land = solid("fl_${f.name}", 2000, 1300, Color.rgb(200, 120, 80)).copy(faceX = 0.7f, faceY = 0.4f, faces = 1)
            val port = solid("fp_${f.name}", 1200, 1600, Color.rgb(80, 160, 120))
            val a = r.photo(land, 1)!!
            val b = r.photo(port, 2)!!
            val ba = decode(a.file)
            assertEquals(fw, ba.width)
            assertEquals(fh, ba.height)
            // 3:4 dikey fotoğraf dikey filmde tam kareyi doldurur
            if (f == VideoFormat.PORTRAIT) assertTrue(b.fullBleed)
            val title = r.titleLayer("Kasım 2025 – Ocak 2026", "19 anı", false)
            assertTrue(title.bmp.width == fw)
            r.bake(r.chapterBackground("y", land), listOf(r.titleLayer("2019", "42 anı", true)), "yil.jpg")
            r.bake(r.introBackground(land), listOf(r.coverTitleLayer("Elif'in Hikâyesi", "2016 – 2026")), "acilis.jpg")
            r.bake(a.file, listOf(r.captionLayer("14 Temmuz 2019")), "altyazi.jpg")
            r.bake(r.outroBackground(), listOf(r.outroLayer("Devam edecek…", "Elif'in Hikâyesi"), r.creditsLayer("128 FOTOĞRAF · 16 VİDEO")), "kapanis.jpg")
            val cover = r.cover("Elif'in Hikâyesi", "2016 – 2026", land)
            assertEquals(fw, cover.width)
        }
    }

    /** Her yazı stili tüm kartları çizebilmeli. */
    @Test
    fun everyTitleStyleRenders() {
        for (st in TitleStyle.values()) {
            val r = Renderer(ctx, 1280, 720, File(out, "ts_${st.name}"), st)
            val land = solid("ts_${st.name}", 1600, 1000, Color.rgb(120, 140, 200))
            r.bake(r.chapterBackground("y", land), listOf(r.titleLayer("Yaz tatilleri", "Deniz · 42 anı", false)), "bolum.jpg")
            r.bake(r.introBackground(land), listOf(r.coverTitleLayer("Ailemizin Hikâyesi", "2012 – 2026")), "acilis.jpg")
            r.bake(r.outroBackground(), listOf(r.outroLayer("Devam edecek…", "Ailemiz")), "kapanis.jpg")
            assertEquals(1280, r.cover("Ailemizin Hikâyesi", "2012 – 2026", land).width)
        }
    }
}

package com.ailefilmi.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Random

/**
 * Ana ekran örnek verilerle açılır ve çizilir (çökme denetimi). UI_PREVIEW_DIR ortam değişkeni
 * verilirse ekran görüntüsü PNG olarak oraya yazılır (tasarım incelemesi için).
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiPreviewTest {
    private val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rnd = Random(7)
    private val dir = File(ctx.cacheDir, "onizleme").also { it.mkdirs() }

    /** Sahne: gökyüzü, güneş, zemin, birkaç "insan" silueti. */
    private fun scene(name: String, hue: Int, people: Int): File {
        val w = 800
        val h = 600
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val hsv = floatArrayOf(hue.toFloat(), 0.45f, 0.95f)
        val sky = Color.HSVToColor(hsv)
        hsv[0] = (hue + 40f) % 360; hsv[2] = 0.55f
        val ground = Color.HSVToColor(hsv)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.65f, sky, Color.rgb(255, 236, 210), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h * 0.65f, p)
        p.shader = RadialGradient(w * 0.75f, h * 0.25f, 90f, Color.rgb(255, 250, 220), Color.argb(0, 255, 240, 200), Shader.TileMode.CLAMP)
        c.drawCircle(w * 0.75f, h * 0.25f, 90f, p)
        p.shader = null
        p.color = ground
        c.drawRect(0f, h * 0.65f, w.toFloat(), h.toFloat(), p)
        repeat(people) { i ->
            val x = w * (0.2f + 0.6f * i / maxOf(1, people - 1).toFloat()) + rnd.nextInt(30)
            val s = 0.7f + rnd.nextFloat() * 0.5f
            p.color = Color.rgb(60 + rnd.nextInt(120), 40 + rnd.nextInt(80), 90 + rnd.nextInt(120))
            c.drawRoundRect(x - 45 * s, h * 0.5f, x + 45 * s, h * 0.5f + 210 * s, 40f, 40f, p)
            p.color = Color.rgb(240, 200, 170)
            c.drawCircle(x, h * 0.5f - 40 * s, 42 * s, p)
            p.color = Color.rgb(70, 45, 30)
            c.drawArc(x - 44 * s, h * 0.5f - 86 * s, x + 44 * s, h * 0.5f - 10 * s, 180f, 180f, true, p)
        }
        val f = File(dir, "$name.jpg")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        b.recycle()
        return f
    }

    private fun face(name: String, hue: Int): File {
        val b = Bitmap.createBitmap(220, 220, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawColor(Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.35f, 0.9f)))
        p.color = Color.rgb(240, 200, 170); c.drawCircle(110f, 120f, 70f, p)
        p.color = Color.rgb(60 + hue % 60, 40, 25); c.drawArc(36f, 38f, 184f, 150f, 180f, 180f, true, p)
        p.color = Color.rgb(40, 30, 30); c.drawCircle(86f, 118f, 7f, p); c.drawCircle(134f, 118f, 7f, p)
        p.color = Color.rgb(200, 90, 90); c.drawArc(90f, 135f, 130f, 165f, 0f, 180f, false, p.apply { style = Paint.Style.STROKE; strokeWidth = 5f })
        val f = File(dir, "$name.jpg")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return f
    }

    private fun clip(f: File, t: Long, score: Double) = Clip("file://${f.absolutePath}", false, t, score = score, faces = 2)

    private fun person(id: Int, name: String, n: Int, selected: Boolean, birth: Long = -1): People.Person {
        val faces = (0 until n).map { People.FaceRef(Face(0.3f, 0.3f, 0.2f, 0.2f, 0.5f, 0.9f, 100f, FloatArray(128) { rnd.nextFloat() }), it, 1_600_000_000_000L + it * 86_400_000L * 30, it) }
        return People.Person(id, name, birth, selected, listOf(People.Cluster(id, FloatArray(128), faces)), known = name.isNotEmpty())
    }

    private fun setup() {
        val photos = (0 until 12).map { i -> clip(scene("s$i", (i * 37) % 360, 1 + i % 4), 1_500_000_000_000L + i * 86_400_000L * 120, 10.0 - i) }
        val people = listOf(
            person(1, "Elif", 840, true, 1_420_000_000_000L), person(2, "Zeynep", 610, true, 1_520_000_000_000L),
            person(3, "Anne", 1200, true), person(4, "Baba", 930, true), person(1_000_005, "", 120, false),
            person(1_000_006, "", 64, false), person(1_000_007, "", 30, false),
        )
        JobState.people = people
        JobState.faceThumbs = people.mapIndexed { i, p -> p.id to face("y$i", i * 50) }.toMap()
        val tpls = listOf(
            FilmTemplate("aile_donem", TplGroup.GENEL, "Ailemizin hikâyesi", "Tüm yıllar, dönem dönem bölümlerle", 240, 18, photos[0]),
            FilmTemplate("p1_hikaye", TplGroup.KISI, "Elif'in hikâyesi", "Doğumdan bugüne, yaş yaş", 180, 12, photos[1]),
            FilmTemplate("p1_dogumgunu", TplGroup.KISI, "Elif'in doğum günleri", "Her yaş günü bir bölüm", 96, 4, photos[2]),
            FilmTemplate("bayramlar", TplGroup.OZEL, "Bayramlarımız", "Ramazan ve Kurban bayramları", 74, 3, photos[3]),
            FilmTemplate("yaz", TplGroup.MEVSIM, "Yaz tatilleri", "Deniz, havuz, güneş", 150, 9, photos[4]),
            FilmTemplate("yil2023", TplGroup.YIL, "2023 özeti", "Yılın en güzel anları", 120, 8, photos[5]),
            FilmTemplate("v_aile", TplGroup.VIDEO, "Video kolajı", "100 videodan 5-6 sn kesitler", 0, 100, photos[6]),
        )
        JobState.templates = tpls
        val chapters = listOf(
            Chapter("2021 · İlk adımlar", photos.take(4), Mood.HUZURLU, true),
            Chapter("2022 · Büyüyoruz", photos.drop(4).take(4), Mood.NESELI, true),
            Chapter("2023 · Tatiller", photos.drop(8), Mood.NOSTALJIK, true),
        )
        val stats = Stats(
            found = 14_820, unreadable = 3, blurry = 412, duplicates = 1_930, junk = 220, selectedPhotos = 182, selectedVideos = 14,
            byCategory = mapOf(Category.values()[0] to 90, Category.values()[1] to 60), eligible = 3_410, strangers = 2_600, faces = 21_000, people = 7,
            scannedYears = sortedMapOf(2019 to 1800, 2020 to 2400, 2021 to 3100, 2022 to 2900, 2023 to 2200, 2024 to 1900, 2025 to 420),
            familyYears = sortedMapOf(2019 to 300, 2020 to 610, 2021 to 820, 2022 to 700, 2023 to 520, 2024 to 400, 2025 to 60),
            chosenYears = sortedMapOf(2019 to 18, 2020 to 30, 2021 to 40, 2022 to 36, 2023 to 30, 2024 to 26, 2025 to 2),
            yearCounts = sortedMapOf(2019 to 300, 2020 to 610, 2021 to 820, 2022 to 700, 2023 to 520, 2024 to 400, 2025 to 60),
        )
        val prod = Production(tpls[1], "Elif'in Hikâyesi", chapters)
        val s = Settings(template = "p1_hikaye")
        SettingsStore.save(ctx, s)
        JobState.plan = Plan(s, chapters, stats, 12 * 60_000L + 34_000L, prod)
        JobState.phase = JobState.Phase.READY
        JobState.message = ""
        // örnek arşiv raporu: 2016-2017 telefonda yok (bulutta), 2018'in çoğu kapalı klasörde
        val tz = java.util.TimeZone.getDefault()
        fun at(y: Int) = java.util.Calendar.getInstance(tz).apply { clear(); set(y, 5, 1) }.timeInMillis
        JobState.diagnosis = Diagnosis(tz).apply {
            for ((y, n) in mapOf(2015 to 900, 2016 to 2, 2017 to 0, 2018 to 600, 2019 to 1800, 2020 to 2400)) {
                if (n > 0) add(at(y), Diagnosis.Stage.FOUND, n)
            }
            add(at(2018), Diagnosis.Stage.FOLDER, 450)
            add(at(2019), Diagnosis.Stage.FAMILY, 300)
            pending = 1240
        }
    }

    private fun idle(rounds: Int = 6) {
        repeat(rounds) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(120)
        }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(800))
    }

    /** Görünümü tam yüksekliğiyle çizer. */
    private fun snapshot(v: View, width: Int, name: String) {
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        idle(2)
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val b = Bitmap.createBitmap(width, v.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Ui.BG)
        v.draw(c)
        assertTrue(v.measuredHeight > 100)
        val out = System.getenv("UI_PREVIEW_DIR") ?: return
        File(out).mkdirs()
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun mainScreenRendersWithPlan() {
        setup()
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        val root = act.window.decorView.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as FrameLayout
        val scroll = root.getChildAt(0) as ScrollView
        val content = scroll.getChildAt(0)
        val bar = root.getChildAt(1)
        idle()
        val w = act.resources.displayMetrics.widthPixels
        snapshot(content, w, "ana-ekran.png")
        snapshot(bar, w, "alt-cubuk.png")
    }

    @Test
    fun emptyScreenRenders() {
        JobState.people = emptyList(); JobState.templates = emptyList(); JobState.plan = null; JobState.phase = JobState.Phase.IDLE
        JobState.diagnosis = null
        val act = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        val root = act.window.decorView.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as FrameLayout
        snapshot((root.getChildAt(0) as ScrollView).getChildAt(0), act.resources.displayMetrics.widthPixels, "bos-ekran.png")
    }
}
